package com.audiorouteprobe.mixer;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 跑步混音：控制 Pixel 上用 adb 啟動的背景程式（android-tools/Daemon.java）。
 * 開關轉送、調整整體音量、朋友聲音、通話時的音樂音量。
 */
public class MainActivity extends Activity {
    private final Link link = new Link();
    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> poller;

    private TextView state, detail;
    private Switch runSwitch;
    private ProgressBar voiceMeter, musicMeter;
    private Slider master, voice, music;
    private boolean updatingSwitch;
    private long switchBusyUntil;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        col.setPadding(pad, pad, pad, pad);

        TextView title = text("跑步混音", 26, true);
        col.addView(title);
        col.addView(text("通話和音樂都從耳機的高音質（A2DP）出來，你的聲音用手機麥克風。", 14, false));

        state = text("連線中…", 22, true);
        state.setPadding(0, dp(20), 0, dp(4));
        col.addView(state);
        detail = text("", 14, false);
        col.addView(detail);

        runSwitch = new Switch(this);
        runSwitch.setText("跑步模式");
        runSwitch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        runSwitch.setPadding(0, dp(16), 0, dp(16));
        runSwitch.setOnCheckedChangeListener((b, on) -> {
            if (updatingSwitch) return;
            runSwitch.setEnabled(false);
            switchBusyUntil = SystemClock.elapsedRealtime() + 4000;
            send(on ? "on" : "off");
        });
        col.addView(runSwitch);

        col.addView(section("即時音量"));
        col.addView(text("朋友聲音", 14, false));
        voiceMeter = meter();
        col.addView(voiceMeter);
        col.addView(text("音樂", 14, false));
        musicMeter = meter();
        col.addView(musicMeter);

        col.addView(section("混音"));
        master = new Slider("整體音量", "master", 150);
        voice = new Slider("朋友聲音", "voice", 400);
        music = new Slider("音樂（通話時）", "music", 150);
        col.addView(master.view);
        col.addView(voice.view);
        col.addView(music.view);

        TextView help = text("手機重開機後背景程式會停止：手機接電腦、執行 android-tools\\start.ps1 再打開這個 App。"
                + "關掉跑步模式會恢復耳機的通話功能。", 13, false);
        help.setPadding(0, dp(24), 0, 0);
        help.setAlpha(0.7f);
        col.addView(help);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(col);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        poller = io.scheduleWithFixedDelay(this::poll, 0, 700, TimeUnit.MILLISECONDS);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (poller != null) poller.cancel(false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
        link.close();
    }

    // MARK: 背景程式

    private void send(String cmd) {
        io.execute(() -> {
            String r = link.send(cmd);
            if (r != null && r.startsWith("err")) {
                runOnUiThread(() -> detail.setText("⚠ " + r.substring(3).trim()));
            }
            poll();
        });
    }

    private void poll() {
        String r = link.send("status");
        Map<String, String> s = Link.parse(r);
        runOnUiThread(() -> show(s));
    }

    private void show(Map<String, String> s) {
        if (s == null) {
            state.setText("⚠ 背景程式沒在跑");
            state.setTextColor(Color.rgb(0xC6, 0x28, 0x28));
            detail.setText("手機接電腦、執行 android-tools\\start.ps1 啟動它。");
            runSwitch.setEnabled(false);
            return;
        }
        boolean running = "1".equals(s.get("running"));
        boolean inCall = "1".equals(s.get("incall"));
        state.setText(running ? "● 轉送中" : "○ 已關閉");
        state.setTextColor(running ? Color.rgb(0x1F, 0x8F, 0x5F) : Color.GRAY);

        String hfp = s.get("hfp");
        String hfpText = "off".equals(hfp) ? "關（你的聲音用手機麥克風）" : "on".equals(hfp) ? "開（一般模式）" : "?";
        String routeText = running ? "｜輸出：" + s.get("route") : "";
        detail.setText("耳機通話功能：" + hfpText + "\n" + (inCall ? "通話中" : "沒有通話") + routeText);

        if (SystemClock.elapsedRealtime() > switchBusyUntil || runSwitch.isChecked() == running) {
            updatingSwitch = true;
            runSwitch.setChecked(running);
            updatingSwitch = false;
            runSwitch.setEnabled(true);
        }
        voiceMeter.setProgress(parseInt(s.get("vpeak")));
        musicMeter.setProgress(parseInt(s.get("mpeak")));
        master.show(s.get("master"));
        voice.show(s.get("voice"));
        music.show(s.get("music"));
    }

    // MARK: 介面元件

    /** 一個百分比滑桿，對應背景程式的一個倍率（100% = 1.0） */
    private final class Slider {
        final LinearLayout view;
        final TextView label;
        final SeekBar bar;
        final String name, key;
        long touchedAt;

        Slider(String name, String key, int maxPercent) {
            this.name = name;
            this.key = key;
            view = new LinearLayout(MainActivity.this);
            view.setOrientation(LinearLayout.VERTICAL);
            view.setPadding(0, dp(8), 0, dp(8));
            label = text(name, 16, false);
            bar = new SeekBar(MainActivity.this);
            bar.setMax(maxPercent);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                    label.setText(name + "　" + p + "%");
                    if (fromUser) {
                        touchedAt = SystemClock.elapsedRealtime();
                        send(String.format(Locale.US, "set %s %.2f", key, p / 100f));
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar b) { touchedAt = SystemClock.elapsedRealtime(); }
                @Override public void onStopTrackingTouch(SeekBar b) { touchedAt = SystemClock.elapsedRealtime(); }
            });
            view.addView(label);
            view.addView(bar);
        }

        /** 背景程式回報的值；剛拉過就先不蓋掉，免得滑桿跳回去 */
        void show(String v) {
            if (v == null || SystemClock.elapsedRealtime() - touchedAt < 2000) return;
            try {
                int p = Math.round(Float.parseFloat(v) * 100);
                if (bar.getProgress() != p) bar.setProgress(p);
                label.setText(name + "　" + p + "%");
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView section(String s) {
        TextView t = text(s, 15, true);
        t.setPadding(0, dp(20), 0, dp(4));
        t.setAlpha(0.7f);
        return t;
    }

    private ProgressBar meter() {
        ProgressBar p = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        p.setMax(100);
        p.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(16)));
        p.setPadding(0, 0, 0, dp(8));
        return p;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }
}
