import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 背景程式（adb shell 身分）：等「跑步混音」App 從 127.0.0.1:47123 下指令。
 *
 *   status              → ok running=0|1 hfp=on|off|? incall=0|1 route=… vpeak=… mpeak=… master=… voice=… music=…
 *   on                  → 關掉耳機通話（HFP）並開始轉送
 *   off                 → 停止轉送並打開耳機通話
 *   set master|voice|music <數字>
 *
 * 只接受該 App（和 shell 自己，方便用 adb 測試）的連線：從 /proc/net/tcp 查連線的 uid。
 */
final class Daemon {
    static final int PORT = 47123;
    static final String APP_PKG = "com.audiorouteprobe.mixer";
    static final String CONF = "/data/local/tmp/mix.conf";
    static final int POLICY_FORBIDDEN = 0;
    static final int POLICY_ALLOWED = 100;

    static Mixer mixer;
    static volatile BluetoothProfile headset;
    static BluetoothDevice device;
    static int appUid = -1;

    static void run(Context ctx, String match) throws Exception {
        mixer = new Mixer(ctx, match);
        loadConf();
        connectHeadsetProfile(ctx, match);

        Thread server = new Thread(Daemon::serve, "server");
        server.setDaemon(true);
        server.start();
        log("背景程式啟動（" + mixer.gainsText() + "），等待 App 連線 127.0.0.1:" + PORT);
        Looper.loop();
    }

    // MARK: 藍牙通話（HFP）

    static void connectHeadsetProfile(Context ctx, String match) throws Exception {
        Constructor<BluetoothManager> bmCtor = BluetoothManager.class.getDeclaredConstructor(Context.class);
        bmCtor.setAccessible(true);
        BluetoothAdapter adapter = bmCtor.newInstance(ctx).getAdapter();
        for (BluetoothDevice d : adapter.getBondedDevices()) {
            String name = d.getName();
            if (name != null && name.contains(match)) { device = d; break; }
        }
        if (device == null) {
            log("找不到已配對的「" + match + "」：只能轉送，不能切換耳機通話");
            return;
        }
        adapter.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                headset = proxy;
                // 上次背景程式若在轉送中被結束，耳機通話會停在關閉：恢復成一般狀態
                if ("off".equals(hfpState())) {
                    setHfp(true);
                    log("啟動時發現耳機通話是關的，已恢復");
                }
            }
            @Override public void onServiceDisconnected(int profile) { headset = null; }
        }, BluetoothProfile.HEADSET);
    }

    static String hfpState() {
        if (headset == null || device == null) return "?";
        try {
            Method get = headset.getClass().getMethod("getConnectionPolicy", BluetoothDevice.class);
            int p = (Integer) get.invoke(headset, device);
            return p == POLICY_FORBIDDEN ? "off" : "on";
        } catch (Exception e) {
            return "?";
        }
    }

    static boolean setHfp(boolean allowed) {
        if (headset == null || device == null) return false;
        try {
            Method set = headset.getClass().getMethod("setConnectionPolicy", BluetoothDevice.class, int.class);
            boolean r = (Boolean) set.invoke(headset, device, allowed ? POLICY_ALLOWED : POLICY_FORBIDDEN);
            log("耳機通話（HFP）" + (allowed ? "打開" : "關閉") + " → " + (r ? "成功" : "失敗"));
            return r;
        } catch (Exception e) {
            log("切換耳機通話失敗：" + e);
            return false;
        }
    }

    // MARK: 指令

    static synchronized String handle(String line) {
        String[] p = line.trim().split("\\s+");
        try {
            switch (p[0]) {
                case "status":
                    return String.format(Locale.US,
                            "ok running=%d hfp=%s incall=%d route=%s vpeak=%d mpeak=%d %s",
                            mixer.isRunning() ? 1 : 0, hfpState(), mixer.inCall ? 1 : 0, mixer.route,
                            mixer.voicePeak, mixer.mediaPeak, mixer.gainsText());
                case "on": {
                    if (mixer.isRunning()) return "ok";
                    setHfp(false);
                    Thread.sleep(800); // 等耳機通話斷開，A2DP 留著
                    String err = mixer.start();
                    if (err != null) {
                        setHfp(true);
                        return "err " + err;
                    }
                    return "ok";
                }
                case "off":
                    mixer.stop();
                    setHfp(true);
                    return "ok";
                case "set": {
                    float v = Float.parseFloat(p[2]);
                    if (v < 0 || v > 4) return "err 超出範圍";
                    switch (p[1]) {
                        case "master": mixer.master = v; break;
                        case "voice": mixer.voiceGain = v; break;
                        case "music": mixer.musicGainInCall = v; break;
                        default: return "err 不認得 " + p[1];
                    }
                    saveConf();
                    return "ok";
                }
                default:
                    return "err 不認得的指令";
            }
        } catch (Exception e) {
            log("指令「" + line + "」失敗：" + e);
            return "err " + e.getMessage();
        }
    }

    // MARK: 連線

    static void serve() {
        try (ServerSocket ss = new ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1"))) {
            while (true) {
                Socket s = ss.accept();
                new Thread(() -> client(s), "client").start();
            }
        } catch (Exception e) {
            log("連線埠開不起來：" + e + "（是不是已經有一個背景程式在跑？）");
            System.exit(5);
        }
    }

    static void client(Socket s) {
        try (Socket sock = s) {
            int uid = uidOf(sock.getPort());
            if (uid != 2000 && uid != appUid()) {
                log("拒絕 uid " + uid + " 的連線");
                return;
            }
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = sock.getOutputStream();
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isEmpty()) continue;
                out.write((handle(line) + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (Exception ignored) {
        }
    }

    /** 從 /proc/net/tcp(6) 找本機埠號 clientPort、連到 PORT 的那條連線屬於哪個 uid */
    static int uidOf(int clientPort) {
        String local = String.format(Locale.US, ":%04X", clientPort);
        String remote = String.format(Locale.US, ":%04X", PORT);
        for (String f : new String[]{"/proc/net/tcp", "/proc/net/tcp6"}) {
            try (BufferedReader r = new BufferedReader(new FileReader(f))) {
                String line;
                r.readLine();
                while ((line = r.readLine()) != null) {
                    String[] c = line.trim().split("\\s+");
                    if (c.length > 7 && c[1].endsWith(local) && c[2].endsWith(remote)) {
                        return Integer.parseInt(c[7]);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return -1;
    }

    static int appUid() {
        if (appUid > 0) return appUid;
        try {
            Process p = new ProcessBuilder("cmd", "package", "list", "packages", "-U", APP_PKG).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) {
                // package:com.audiorouteprobe.mixer uid:10xxx
                if (line.startsWith("package:" + APP_PKG + " ")) {
                    appUid = Integer.parseInt(line.substring(line.indexOf("uid:") + 4).trim().split("[,\\s]")[0]);
                }
            }
            p.waitFor();
        } catch (Exception e) {
            log("查 App 的 uid 失敗：" + e);
        }
        return appUid;
    }

    // MARK: 設定檔

    static void loadConf() {
        File f = new File(CONF);
        if (!f.exists()) return;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] kv = line.trim().split("=");
                if (kv.length != 2) continue;
                float v = Float.parseFloat(kv[1].trim());
                if (v < 0 || v > 4) continue;
                switch (kv[0].trim()) {
                    case "master": mixer.master = v; break;
                    case "voice": mixer.voiceGain = v; break;
                    case "music": mixer.musicGainInCall = v; break;
                }
            }
        } catch (Exception ignored) {
        }
    }

    static void saveConf() {
        try (FileWriter w = new FileWriter(CONF)) {
            w.write(String.format(Locale.US, "master=%.2f\nvoice=%.2f\nmusic=%.2f\n",
                    mixer.master, mixer.voiceGain, mixer.musicGainInCall));
        } catch (Exception e) {
            log("存設定失敗：" + e);
        }
    }

    static void log(String s) {
        System.out.println(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " " + s);
        System.out.flush();
    }
}
