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
 *                         selected=<位址>|auto headset=<名稱，空白換成 _>
 *   on                  → 關掉耳機通話（HFP）並開始轉送
 *   off                 → 停止轉送並打開耳機通話
 *   devices             → ok<TAB>位址,1|0（是否連著）,名稱<TAB>…（已配對的音訊裝置）
 *   select <位址>|auto  → 選要混音的耳機（轉送中會先關再用新的耳機重開）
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

    /** 被我們關掉通話功能的耳機位址：背景程式意外結束後，下次啟動用它恢復 */
    static final String STATE = "/data/local/tmp/mix.state";

    static Mixer mixer;
    static BluetoothAdapter adapter;
    static volatile BluetoothProfile headset;
    static volatile BluetoothDevice device;
    static String match;
    /** App 選的耳機位址；空白＝自動（開啟跑步模式時連著的那一副） */
    static volatile String selected = "";
    static int appUid = -1;

    /** match 空白＝自動用目前連著的 A2DP 耳機 */
    static void run(Context ctx, String match) throws Exception {
        Daemon.match = match;
        mixer = new Mixer(ctx, match);
        loadConf();
        connectHeadsetProfile(ctx);

        Thread server = new Thread(Daemon::serve, "server");
        server.setDaemon(true);
        server.start();
        log("背景程式啟動（" + mixer.gainsText() + "），等待 App 連線 127.0.0.1:" + PORT);
        Looper.loop();
    }

    // MARK: 藍牙通話（HFP）

    static void connectHeadsetProfile(Context ctx) throws Exception {
        Constructor<BluetoothManager> bmCtor = BluetoothManager.class.getDeclaredConstructor(Context.class);
        bmCtor.setAccessible(true);
        adapter = bmCtor.newInstance(ctx).getAdapter();
        adapter.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                headset = proxy;
                restoreFromState();
            }
            @Override public void onServiceDisconnected(int profile) { headset = null; }
        }, BluetoothProfile.HEADSET);
    }

    /** 上次背景程式在轉送中被結束：把那副耳機的通話功能恢復 */
    static void restoreFromState() {
        File f = new File(STATE);
        if (!f.exists()) return;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String addr = r.readLine();
            if (addr != null && BluetoothAdapter.checkBluetoothAddress(addr.trim())) {
                device = adapter.getRemoteDevice(addr.trim());
                if ("off".equals(hfpState())) {
                    setHfp(true);
                    log("上次結束時耳機通話是關的，已恢復");
                }
            }
        } catch (Exception e) {
            log("恢復耳機通話失敗：" + e);
        }
        f.delete();
        device = null;
    }

    /** 要切換的耳機：App 選了就用它；否則照啟動時給的名稱；都沒有就用目前 A2DP 輸出的那一副 */
    static BluetoothDevice resolveDevice() {
        if (!selected.isEmpty()) {
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                if (d.getAddress().equalsIgnoreCase(selected)) return d;
            }
            return null;
        }
        String want = match;
        if (want == null || want.isEmpty()) {
            android.media.AudioDeviceInfo a2dp = mixer.findA2dp();
            if (a2dp == null) return null;
            want = String.valueOf(a2dp.getProductName());
        }
        for (BluetoothDevice d : adapter.getBondedDevices()) {
            String name = d.getName();
            if (name != null && (name.equals(want) || (!match.isEmpty() && name.contains(want)))) return d;
        }
        return null;
    }

    /** 已配對的音訊裝置（耳機、喇叭）：「位址,是否連著,名稱」 */
    static String listDevices() {
        StringBuilder b = new StringBuilder("ok");
        for (BluetoothDevice d : adapter.getBondedDevices()) {
            android.bluetooth.BluetoothClass c = d.getBluetoothClass();
            boolean audio = c != null && c.getMajorDeviceClass() == android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO;
            String name = d.getName() == null ? d.getAddress() : d.getName();
            boolean connected = mixer.findA2dp(d.getAddress(), name) != null;
            if (!audio && !connected) continue; // 手錶、鍵盤之類的不列
            b.append('\t').append(d.getAddress()).append(',').append(connected ? 1 : 0).append(',')
                    .append(name.replace('\t', ' ').replace('\n', ' '));
        }
        return b.toString();
    }

    static String nameOf(String address) {
        for (BluetoothDevice d : adapter.getBondedDevices()) {
            if (d.getAddress().equalsIgnoreCase(address)) return d.getName();
        }
        return null;
    }

    static void writeState(BluetoothDevice d) {
        try (FileWriter w = new FileWriter(STATE)) {
            w.write(d.getAddress() + "\n");
        } catch (Exception e) {
            log("存狀態失敗：" + e);
        }
    }

    static String hfpState() {
        if (device == null) return mixer.isRunning() ? "?" : "on"; // 還沒動過任何耳機
        if (headset == null) return "?";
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
                case "status": {
                    BluetoothDevice d = device;
                    String name = d != null ? d.getName() : null;
                    if (name == null && !selected.isEmpty()) name = nameOf(selected);
                    if (name == null) {
                        android.media.AudioDeviceInfo a2dp = mixer.findA2dp();
                        name = a2dp == null ? "" : String.valueOf(a2dp.getProductName());
                    }
                    return String.format(Locale.US,
                            "ok running=%d hfp=%s incall=%d route=%s vpeak=%d mpeak=%d %s selected=%s headset=%s",
                            mixer.isRunning() ? 1 : 0, hfpState(), mixer.inCall ? 1 : 0, mixer.route,
                            mixer.voicePeak, mixer.mediaPeak, mixer.gainsText(),
                            selected.isEmpty() ? "auto" : selected, name.replaceAll("\\s+", "_"));
                }
                case "on":
                    return turnOn();
                case "off":
                    turnOff();
                    return "ok";
                case "devices":
                    return listDevices();
                case "select": {
                    String want = p.length > 1 ? p[1] : "auto";
                    if (want.equals("auto")) want = "";
                    else if (nameOf(want) == null) return "err 這個裝置沒有配對";
                    boolean wasRunning = mixer.isRunning();
                    if (wasRunning) turnOff();
                    selected = want.toUpperCase(Locale.US);
                    saveConf();
                    log("選擇耳機：" + (selected.isEmpty() ? "自動" : nameOf(selected) + "（" + selected + "）"));
                    return wasRunning ? turnOn() : "ok";
                }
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

    static String turnOn() throws Exception {
        if (mixer.isRunning()) return "ok";
        if (headset == null) return "err 藍牙服務還沒準備好，稍後再試";
        BluetoothDevice d = resolveDevice();
        if (d == null) {
            return selected.isEmpty() ? "err 找不到正在連線的藍牙耳機（先連上耳機、放一下音樂）" : "err 選的耳機沒有配對";
        }
        String name = d.getName();
        if (mixer.findA2dp(d.getAddress(), name) == null) return "err 「" + name + "」沒有連上（先連上耳機）";
        device = d;
        mixer.address = d.getAddress();
        mixer.match = name;
        writeState(d);
        setHfp(false);
        Thread.sleep(800); // 等耳機通話斷開，A2DP 留著
        String err = mixer.start();
        if (err != null) {
            setHfp(true);
            new File(STATE).delete();
            return "err " + err;
        }
        return "ok";
    }

    static void turnOff() {
        mixer.stop();
        if (device != null) setHfp(true);
        new File(STATE).delete();
        // 自動模式下次重新找；不留上一副耳機的位址
        mixer.address = "";
        mixer.match = match;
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
                appUid = -1; // App 重新安裝過 uid 會變：重查一次
                if (uid != appUid()) {
                    log("拒絕 uid " + uid + " 的連線");
                    return;
                }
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
                if (kv.length == 2 && kv[0].trim().equals("device")) {
                    String a = kv[1].trim();
                    selected = BluetoothAdapter.checkBluetoothAddress(a) ? a : "";
                    continue;
                }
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
            w.write(String.format(Locale.US, "master=%.2f\nvoice=%.2f\nmusic=%.2f\ndevice=%s\n",
                    mixer.master, mixer.voiceGain, mixer.musicGainInCall, selected));
        } catch (Exception e) {
            log("存設定失敗：" + e);
        }
    }

    static void log(String s) {
        System.out.println(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " " + s);
        System.out.flush();
    }
}
