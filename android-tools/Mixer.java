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
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 混音轉送：把其他 App 的聲音（Discord 通話語音、YT Music 等媒體）攔下來，
 * 再用本程式自己的一條「媒體」播放指定送到耳機的 A2DP。
 *
 * 搭配 HfpTool off：耳機沒有通話功能 → Discord 用手機麥克風、不會切 HFP；
 * Android 通話中會把聲音都送到手機，這裡把它們轉回 A2DP。
 *
 * 以 adb shell 身分執行（需要 MODIFY_AUDIO_ROUTING、CAPTURE_AUDIO_OUTPUT、
 * CAPTURE_VOICE_COMMUNICATION_OUTPUT）。程式結束時系統會自動撤銷攔截，聲音恢復原狀。
 */
final class Mixer {
    static final int RATE = 48000;
    static final int RULE_MATCH_ATTRIBUTE_USAGE = 1;
    static final int RULE_MATCH_UID = 4;
    static final int ROUTE_FLAG_LOOP_BACK = 2;
    static final int SHELL_UID = 2000;

    static final int[] USAGES = {
            AudioAttributes.USAGE_VOICE_COMMUNICATION,
            AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_UNKNOWN,
    };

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

        // 攔截規則：上面那些用途的聲音都攔，但不攔自己（shell uid）播的，否則會自己攔自己
        AudioMixingRule.Builder rb = new AudioMixingRule.Builder();
        for (int u : USAGES) {
            rb.addRule(new AudioAttributes.Builder().setUsage(u).build(), RULE_MATCH_ATTRIBUTE_USAGE);
        }
        rb.excludeMixRule(RULE_MATCH_UID, SHELL_UID);
        rb.voiceCommunicationCaptureAllowed(true);

        AudioFormat fmt = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build();
        AudioMix mix = new AudioMix.Builder(rb.build())
                .setFormat(fmt)
                .setRouteFlags(ROUTE_FLAG_LOOP_BACK)
                .build();
        AudioPolicy policy = new AudioPolicy.Builder(ctx)
                .addMix(mix)
                .setLooper(Looper.getMainLooper())
                .build();

        int status = (Integer) am.getClass().getMethod("registerAudioPolicy", AudioPolicy.class).invoke(am, policy);
        if (status != 0) {
            log("註冊攔截失敗（" + status + "）");
            System.exit(3);
        }
        log("攔截已啟動");

        AudioRecord rec = policy.createAudioRecordSink(mix);
        int frame = 480; // 10 ms
        int bytes = frame * 4;
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                .setAudioFormat(fmt)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(Math.max(bytes * 8,
                        AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 2))
                .build();
        track.setPreferredDevice(a2dp);

        rec.startRecording();
        track.play();
        log("轉送中：其他 App 的聲音 → 本程式 → " + a2dp.getProductName() + "（A2DP）");

        short[] buf = new short[frame * 2];
        long lastReport = 0;
        int peak = 0;
        long frames = 0;
        String lastRoute = "";
        while (true) {
            int n = rec.read(buf, 0, buf.length);
            if (n < 0) {
                log("讀取失敗 " + n + "，結束");
                break;
            }
            for (int i = 0; i < n; i++) peak = Math.max(peak, Math.abs((int) buf[i]));
            frames += n / 2;
            track.write(buf, 0, n);

            long now = System.currentTimeMillis();
            if (now - lastReport >= 5000) {
                AudioDeviceInfo routed = track.getRoutedDevice();
                String route = routed == null ? "?" : typeName(routed.getType());
                if (!route.equals(lastRoute)) {
                    log("轉送的聲音實際走：" + route);
                    if (routed != null && routed.getType() != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                        // 系統把我們改走別的裝置：再要求一次 A2DP（耳機可能重連過，重新找）
                        AudioDeviceInfo again = findA2dp(am, match);
                        if (again != null) track.setPreferredDevice(again);
                    }
                    lastRoute = route;
                }
                log(String.format(Locale.US, "  最近 5 秒：音量峰值 %d%%，模式 %s",
                        peak * 100 / 32767, modeName(am.getMode())));
                peak = 0;
                lastReport = now;
            }
        }
        System.exit(4);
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

    static String modeName(int m) {
        switch (m) {
            case AudioManager.MODE_NORMAL: return "一般";
            case AudioManager.MODE_IN_CALL: return "電話通話";
            case AudioManager.MODE_IN_COMMUNICATION: return "網路通話";
            default: return String.valueOf(m);
        }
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
