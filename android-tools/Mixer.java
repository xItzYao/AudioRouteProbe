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

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Constructor;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 混音轉送：把其他 App 的聲音攔下來，自己混音後用一條「媒體」播放指定送到耳機的 A2DP。
 *
 * 分兩路攔：通話語音（Discord）和媒體（YT Music 等），各自有音量倍率；
 * 通話中手機音量鍵控制的是「通話音量」，這裡拿它當整體音量，所以音量鍵照樣能調。
 *
 * 搭配 HfpTool off：耳機沒有通話功能 → Discord 用手機麥克風、不會切 HFP。
 * 以 adb shell 身分執行；程式結束時系統自動撤銷攔截，聲音恢復原狀。
 *
 * 倍率設定檔 /data/local/tmp/mix.conf（每秒重讀，改了立刻生效）：
 *   voice=2.0   通話語音倍率
 *   music=0.6   通話中的音樂倍率（沒有通話時音樂一律 1.0）
 */
final class Mixer {
    static final int RATE = 48000;
    static final int FRAME = 480; // 10 ms
    static final int RULE_MATCH_ATTRIBUTE_USAGE = 1;
    static final int RULE_MATCH_UID = 4;
    static final int ROUTE_FLAG_LOOP_BACK = 2;
    static final int SHELL_UID = 2000;
    static final String CONF = "/data/local/tmp/mix.conf";

    static final int[] VOICE_USAGES = {
            AudioAttributes.USAGE_VOICE_COMMUNICATION,
            AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
    };
    static final int[] MEDIA_USAGES = {
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_UNKNOWN,
    };

    static float voiceGain = 2.0f;
    static float musicGainInCall = 0.6f;

    static void run(Context ctx, String match) throws Exception {
        Constructor<AudioManager> c = AudioManager.class.getDeclaredConstructor(Context.class);
        c.setAccessible(true);
        AudioManager am = c.newInstance(ctx);

        AudioDeviceInfo a2dp = findA2dp(am, match);
        if (a2dp == null) {
            log("找不到「" + match + "」的 A2DP 輸出（耳機沒連上？）");
            System.exit(2);
        }
        log("耳機 A2DP：" + a2dp.getProductName());

        AudioFormat fmt = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build();
        AudioMix voiceMix = loopback(VOICE_USAGES, true, fmt);
        AudioMix mediaMix = loopback(MEDIA_USAGES, false, fmt);
        AudioPolicy policy = new AudioPolicy.Builder(ctx)
                .addMix(voiceMix)
                .addMix(mediaMix)
                .setLooper(Looper.getMainLooper())
                .build();

        int status = (Integer) am.getClass().getMethod("registerAudioPolicy", AudioPolicy.class).invoke(am, policy);
        if (status != 0) {
            log("註冊攔截失敗（" + status + "）");
            System.exit(3);
        }
        log("攔截已啟動（通話、媒體分開）");

        AudioRecord voiceRec = policy.createAudioRecordSink(voiceMix);
        AudioRecord mediaRec = policy.createAudioRecordSink(mediaMix);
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
        log("轉送中 → " + a2dp.getProductName() + "（A2DP）");

        short[] voice = new short[FRAME * 2];
        short[] media = new short[FRAME * 2];
        short[] out = new short[FRAME * 2];
        long lastReport = 0, lastConf = 0;
        int voicePeak = 0, mediaPeak = 0;
        float master = 1f;
        String lastRoute = "";

        while (true) {
            int nv = voiceRec.read(voice, 0, voice.length);
            int nm = mediaRec.read(media, 0, media.length);
            if (nv < 0 || nm < 0) {
                log("讀取失敗（通話 " + nv + "，媒體 " + nm + "），結束");
                break;
            }
            int n = Math.max(nv, nm);
            for (int i = nv; i < n; i++) voice[i] = 0;
            for (int i = nm; i < n; i++) media[i] = 0;

            long now = System.currentTimeMillis();
            boolean inCall = am.getMode() == AudioManager.MODE_IN_COMMUNICATION
                    || am.getMode() == AudioManager.MODE_IN_CALL;
            if (now - lastConf >= 1000) {
                readConf();
                master = inCall ? callVolume(am) : 1f;
                lastConf = now;
            }
            float gv = voiceGain * master;
            float gm = (inCall ? musicGainInCall : 1f) * master;

            for (int i = 0; i < n; i++) {
                voicePeak = Math.max(voicePeak, Math.abs((int) voice[i]));
                mediaPeak = Math.max(mediaPeak, Math.abs((int) media[i]));
                out[i] = softClip(voice[i] * gv + media[i] * gm);
            }
            track.write(out, 0, n);

            if (now - lastReport >= 5000) {
                AudioDeviceInfo routed = track.getRoutedDevice();
                String route = routed == null ? "?" : typeName(routed.getType());
                if (!route.equals(lastRoute)) {
                    log("轉送的聲音實際走：" + route);
                    if (routed != null && routed.getType() != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                        AudioDeviceInfo again = findA2dp(am, match);
                        if (again != null) track.setPreferredDevice(again);
                    }
                    lastRoute = route;
                }
                log(String.format(Locale.US, "  通話 %d%%｜音樂 %d%%｜%s｜整體音量 %d%%｜倍率 通話×%.1f 音樂×%.1f",
                        voicePeak * 100 / 32767, mediaPeak * 100 / 32767,
                        inCall ? "通話中" : "沒有通話", Math.round(master * 100),
                        voiceGain, inCall ? musicGainInCall : 1f));
                voicePeak = 0;
                mediaPeak = 0;
                lastReport = now;
            }
        }
        System.exit(4);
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

    /** 通話音量（通話中音量鍵調的就是它）換成 0～1 的倍率：最大 0 dB，每格平均分配 30 dB */
    static float callVolume(AudioManager am) {
        int max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL);
        int min = am.getStreamMinVolume(AudioManager.STREAM_VOICE_CALL);
        int cur = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL);
        if (max <= min) return 1f;
        float x = (cur - min) / (float) (max - min);
        return (float) Math.pow(10, -30 * (1 - x) / 20);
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

    static void readConf() {
        File f = new File(CONF);
        if (!f.exists()) return;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] kv = line.trim().split("=");
                if (kv.length != 2) continue;
                float v = Float.parseFloat(kv[1].trim());
                if (v < 0 || v > 8) continue;
                if (kv[0].trim().equals("voice")) voiceGain = v;
                if (kv[0].trim().equals("music")) musicGainInCall = v;
            }
        } catch (Exception ignored) {
        }
    }

    static AudioDeviceInfo findA2dp(AudioManager am, String match) {
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    && String.valueOf(d.getProductName()).contains(match)) return d;
        }
        return null;
    }

    static void log(String s) {
        System.out.println(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " " + s);
        System.out.flush();
    }

    static String typeName(int t) {
        switch (t) {
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return "藍牙A2DP";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return "藍牙HFP";
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: return "手機聽筒";
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "手機喇叭";
            case AudioDeviceInfo.TYPE_REMOTE_SUBMIX: return "攔截通道";
            default: return "裝置" + t;
        }
    }
}
