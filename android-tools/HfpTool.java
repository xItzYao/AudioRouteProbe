import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 用 adb shell 的權限（BLUETOOTH_PRIVILEGED）設定某副藍牙耳機的「通話（HFP）」連線政策，
 * 等於舊版 Android 藍牙設定頁裡的「電話通話」開關。
 *
 * 執行：adb shell CLASSPATH=/data/local/tmp/hfptool.dex app_process / HfpTool <status|off|on> <耳機名稱關鍵字>
 */
public class HfpTool {
    static final int POLICY_FORBIDDEN = 0;
    static final int POLICY_ALLOWED = 100;

    /** 讓藍牙服務把呼叫者當成 com.android.shell（uid 2000），權限檢查才會通過 */
    static final class ShellContext extends ContextWrapper {
        ShellContext(Context base) { super(base); }
        @Override public String getPackageName() { return "com.android.shell"; }
        @Override public String getOpPackageName() { return "com.android.shell"; }
        @Override public AttributionSource getAttributionSource() {
            return new AttributionSource.Builder(android.os.Process.myUid())
                    .setPackageName("com.android.shell").build();
        }
        @Override public Context getApplicationContext() { return this; }
    }

    static Context systemContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Constructor<?> ctor = at.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object thread = ctor.newInstance();
        Field current = at.getDeclaredField("sCurrentActivityThread");
        current.setAccessible(true);
        current.set(null, thread);
        // 一般 App 啟動時才會做：讓 Bluetooth 等 mainline 模組拿到系統服務（否則 getAdapter() 是 null）
        Method init = at.getDeclaredMethod("initializeMainlineModules");
        init.setAccessible(true);
        init.invoke(null);
        Method getSystemContext = at.getDeclaredMethod("getSystemContext");
        return (Context) getSystemContext.invoke(thread);
    }

    public static void main(String[] args) throws Exception {
        final String cmd = args.length > 0 ? args[0] : "status";
        final String match = args.length > 1 ? args[1] : "";

        Looper.prepareMainLooper();
        final Context ctx = new ShellContext(systemContext());
        if (cmd.equals("daemon")) {
            Daemon.run(ctx, match);
            return;
        }
        if (match.isEmpty()) {
            System.out.println("用法：HfpTool <status|off|on> <耳機名稱關鍵字>　或　HfpTool daemon [耳機名稱關鍵字]");
            System.exit(1);
        }
        Constructor<BluetoothManager> bmCtor = BluetoothManager.class.getDeclaredConstructor(Context.class);
        bmCtor.setAccessible(true);
        BluetoothManager bm = bmCtor.newInstance(ctx);
        final BluetoothAdapter adapter = bm.getAdapter();

        BluetoothDevice found = null;
        for (BluetoothDevice d : adapter.getBondedDevices()) {
            String name = d.getName();
            if (name != null && name.contains(match)) { found = d; break; }
        }
        if (found == null) {
            System.out.println("找不到名稱含「" + match + "」的已配對裝置");
            System.exit(2);
        }
        final BluetoothDevice device = found;
        System.out.println("裝置：" + device.getName());

        final Handler timeout = new Handler(Looper.getMainLooper());
        timeout.postDelayed(() -> {
            System.out.println("等不到藍牙服務回應（10 秒）");
            System.exit(3);
        }, 10000);

        boolean ok = adapter.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                try {
                    run(proxy, device, cmd, "通話 HFP");
                    adapter.closeProfileProxy(profile, proxy);
                    System.exit(0);
                } catch (Throwable t) {
                    Throwable c = t.getCause() != null ? t.getCause() : t;
                    System.out.println("失敗：" + c);
                    System.exit(4);
                }
            }
            @Override public void onServiceDisconnected(int profile) {}
        }, BluetoothProfile.HEADSET);
        if (!ok) {
            System.out.println("getProfileProxy 失敗");
            System.exit(5);
        }
        Looper.loop();
    }

    static void run(BluetoothProfile proxy, BluetoothDevice device, String cmd, String label) throws Exception {
        Method get = proxy.getClass().getMethod("getConnectionPolicy", BluetoothDevice.class);
        Method set = proxy.getClass().getMethod("setConnectionPolicy", BluetoothDevice.class, int.class);
        System.out.println(label + " 目前：" + describe((Integer) get.invoke(proxy, device))
                + "，連線狀態 " + proxy.getConnectionState(device));
        if (cmd.equals("off") || cmd.equals("on")) {
            int policy = cmd.equals("off") ? POLICY_FORBIDDEN : POLICY_ALLOWED;
            boolean r = (Boolean) set.invoke(proxy, device, policy);
            System.out.println(label + " 設成 " + describe(policy) + " → " + (r ? "成功" : "失敗"));
            Thread.sleep(1500);
            System.out.println(label + " 現在：" + describe((Integer) get.invoke(proxy, device))
                    + "，連線狀態 " + proxy.getConnectionState(device));
        }
    }

    static String describe(int policy) {
        switch (policy) {
            case POLICY_FORBIDDEN: return "禁止";
            case POLICY_ALLOWED: return "允許";
            case -1: return "未知";
            default: return String.valueOf(policy);
        }
    }
}
