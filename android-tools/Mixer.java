import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.audiopolicy.AudioMix;
import android.media.audiopolicy.AudioMixingRule;
import android.media.audiopolicy.AudioPolicy;
import android.os.Looper;

import java.lang.reflect.Constructor;
import java.util.Locale;

/**
 * 混音轉送：把其他 App 的聲音攔下來，自己混音後用一條「媒體」播放指定送到耳機的 A2DP。
 * 分兩路攔：通話語音（Discord）和媒體（YT Music 等），各自有倍率，再乘上整體音量。
 *
 * 搭配耳機 HFP 關閉：Discord 用手機麥克風、不會切 HFP。
 * 以 adb shell 身分執行；行程結束時系統自動撤銷攔截，聲音恢復原狀。
 */
final class Mixer {
    static final int RATE = 48000;
    static final int FRAME = 480; // 10 ms
    static final int RULE_MATCH_ATTRIBUTE_USAGE = 1;
    static final int RULE_MATCH_UID = 4;
    static final int ROUTE_FLAG_LOOP_BACK = 2;
    static final int SHELL_UID = 2000;

    static final int[] VOICE_USAGES = {
            AudioAttributes.USAGE_VOICE_COMMUNICATION,
            AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
    };
    static final int[] MEDIA_USAGES = {
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_UNKNOWN,
    };

    // 由控制端設定
    volatile float master = 1.0f;
    volatile float voiceGain = 2.0f;
    volatile float musicGainInCall = 0.6f;

    // 給控制端看的狀態
    volatile int voicePeak, mediaPeak;
    volatile String route = "—";
    volatile boolean inCall;

    private final AudioManager am;
    private final Context ctx;
    /** 耳機名稱關鍵字；空白＝任何 A2DP 輸出 */
    volatile String match;
    /** 耳機藍牙位址（Daemon 開啟時設定）；比名稱可靠 */
    volatile String address = "";
    private AudioPolicy policy;
    private Thread worker;
    private volatile boolean running;

    Mixer(Context ctx, String match) throws Exception {
        this.ctx = ctx;
        this.match = match;
        Constructor<AudioManager> c = AudioManager.class.getDeclaredConstructor(Context.class);
        c.setAccessible(true);
        am = c.newInstance(ctx);
    }

    boolean isRunning() { return running; }

    int mode() { return am.getMode(); }

    /** 開始攔截與轉送；失敗回傳原因 */
    synchronized String start() throws Exception {
        if (running) return null;
        AudioDeviceInfo a2dp = findA2dp();
        if (a2dp == null) return "找不到藍牙耳機的 A2DP 輸出（耳機沒連上？）";

        AudioFormat fmt = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build();
        AudioMix voiceMix = loopback(VOICE_USAGES, true, fmt);
        AudioMix mediaMix = loopback(MEDIA_USAGES, false, fmt);
        AudioPolicy p = new AudioPolicy.Builder(ctx)
                .addMix(voiceMix)
                .addMix(mediaMix)
                .setLooper(Looper.getMainLooper())
                .build();
        int status = (Integer) am.getClass().getMethod("registerAudioPolicy", AudioPolicy.class).invoke(am, p);
        if (status != 0) return "註冊攔截失敗（" + status + "）";
        policy = p;

        AudioRecord voiceRec = p.createAudioRecordSink(voiceMix);
        AudioRecord mediaRec = p.createAudioRecordSink(mediaMix);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(fmt)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(Math.max(FRAME * 4 * 8,
                        AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 2))
                .build();
        track.setPreferredDevice(a2dp);
        voiceRec.startRecording();
        mediaRec.startRecording();
        track.play();

        running = true;
        worker = new Thread(() -> loop(voiceRec, mediaRec, track), "mixer");
        worker.start();
        Daemon.log("轉送開始 → " + a2dp.getProductName() + "（A2DP）");
        return null;
    }

    synchronized void stop() {
        if (!running) return;
        running = false;
        try { worker.join(2000); } catch (InterruptedException ignored) { }
        try {
            am.getClass().getMethod("unregisterAudioPolicy", AudioPolicy.class).invoke(am, policy);
        } catch (Exception e) {
            Daemon.log("撤銷攔截失敗：" + e);
        }
        policy = null;
        voicePeak = mediaPeak = 0;
        route = "—";
        Daemon.log("轉送停止");
    }

    private void loop(AudioRecord voiceRec, AudioRecord mediaRec, AudioTrack track) {
        short[] voice = new short[FRAME * 2];
        short[] media = new short[FRAME * 2];
        short[] out = new short[FRAME * 2];
        long lastCheck = 0, lastPeakReset = 0;
        int vp = 0, mp = 0;
        try {
            while (running) {
                int nv = voiceRec.read(voice, 0, voice.length);
                int nm = mediaRec.read(media, 0, media.length);
                if (nv < 0 || nm < 0) {
                    Daemon.log("讀取失敗（通話 " + nv + "，媒體 " + nm + "）");
                    break;
                }
                int n = Math.max(nv, nm);
                for (int i = nv; i < n; i++) voice[i] = 0;
                for (int i = nm; i < n; i++) media[i] = 0;

                long now = System.currentTimeMillis();
                if (now - lastCheck >= 1000) {
                    int m = am.getMode();
                    inCall = m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_IN_CALL;
                    AudioDeviceInfo routed = track.getRoutedDevice();
                    route = routed == null ? "?" : typeName(routed.getType());
                    if (routed != null && routed.getType() != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                        // 被系統改走別的裝置（耳機可能重連過）：重新找 A2DP 再要求一次
                        AudioDeviceInfo again = findA2dp();
                        if (again != null) track.setPreferredDevice(again);
                    }
                    lastCheck = now;
                }
                float gv = voiceGain * master;
                float gm = (inCall ? musicGainInCall : 1f) * master;
                for (int i = 0; i < n; i++) {
                    vp = Math.max(vp, Math.abs((int) voice[i]));
                    mp = Math.max(mp, Math.abs((int) media[i]));
                    out[i] = softClip(voice[i] * gv + media[i] * gm);
                }
                track.write(out, 0, n);

                if (now - lastPeakReset >= 500) {
                    voicePeak = vp * 100 / 32767;
                    mediaPeak = mp * 100 / 32767;
                    vp = mp = 0;
                    lastPeakReset = now;
                }
            }
        } finally {
            try { voiceRec.stop(); } catch (Exception ignored) { }
            try { mediaRec.stop(); } catch (Exception ignored) { }
            try { track.stop(); } catch (Exception ignored) { }
            voiceRec.release();
            mediaRec.release();
            track.release();
            running = false;
        }
    }

    static AudioMix loopback(int[] usages, boolean voice, AudioFormat fmt) {
        AudioMixingRule.Builder rb = new AudioMixingRule.Builder();
        for (int u : usages) {
            rb.addRule(new AudioAttributes.Builder().setUsage(u).build(), RULE_MATCH_ATTRIBUTE_USAGE);
        }
        // 不攔自己（shell uid）播的，否則會自己攔自己
        rb.excludeMixRule(RULE_MATCH_UID, SHELL_UID);
        if (voice) rb.voiceCommunicationCaptureAllowed(true);
        return new AudioMix.Builder(rb.build())
                .setFormat(fmt)
                .setRouteFlags(ROUTE_FLAG_LOOP_BACK)
                .build();
    }

    /** 超過 80% 以後慢慢壓，不會硬削波破音 */
    static short softClip(float x) {
        float s = x / 32768f;
        float a = Math.abs(s);
        if (a > 0.8f) {
            a = 0.8f + 0.2f * (float) Math.tanh((a - 0.8f) / 0.2f);
            s = Math.signum(s) * a;
        }
        return (short) Math.round(s * 32767f);
    }

    /** 這次要用的耳機（藍牙位址優先，名稱備用） */
    AudioDeviceInfo findA2dp() {
        return findA2dp(address, match);
    }

    /** 位址相符的 A2DP 輸出；沒有位址時比名稱（空白＝任何一個） */
    AudioDeviceInfo findA2dp(String addr, String name) {
        boolean hasAddr = addr != null && !addr.isEmpty();
        boolean hasName = name != null && !name.isEmpty();
        AudioDeviceInfo byName = null;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getType() != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) continue;
            if (hasAddr && addr.equalsIgnoreCase(d.getAddress())) return d;
            String product = String.valueOf(d.getProductName());
            if (byName == null && (!hasName || product.contains(name))) byName = d;
        }
        // 有位址卻對不到：只在也有名稱時才用名稱備用（系統有時會遮住位址）
        return hasAddr && !hasName ? null : byName;
    }

    static String typeName(int t) {
        switch (t) {
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return "A2DP";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return "HFP";
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: return "聽筒";
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "喇叭";
            default: return "裝置" + t;
        }
    }

    String gainsText() {
        return String.format(Locale.US, "master=%.2f voice=%.2f music=%.2f", master, voiceGain, musicGainInCall);
    }
}
