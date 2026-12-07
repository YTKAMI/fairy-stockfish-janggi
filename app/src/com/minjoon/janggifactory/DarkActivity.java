package com.minjoon.janggifactory;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.Random;

/**
 * 화면을 켠 채 까맣게 — 화면이 꺼지면 시스템이 CPU 를 제한하므로, 앱을 앞에 둔 채 OLED 를 거의 끈 상태로 유지.
 * 글자는 아주 어둡게, 30초마다 위치를 옮김 (화면 잔상 방지). 화면을 두 번 누르면 돌아감.
 */
public class DarkActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();
    private TextView t;
    private FrameLayout root;
    private long lastTap = 0;
    private int tick = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 0.0f;           // 가장 어둡게
        if (android.os.Build.VERSION.SDK_INT >= 28)
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(lp);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        t = new TextView(this);
        t.setTextColor(0xFF3A3A3A);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        root.addView(t, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        root.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - lastTap < 500) finish();
            lastTap = now;
        });
        setContentView(root);
        hideBars();
    }

    private void hideBars() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    private final Runnable upd = new Runnable() {
        @Override public void run() {
            long total = FactoryService.prefs(DarkActivity.this).getLong("total", 0);
            double sec = Math.max(1, (System.currentTimeMillis() - FactoryService.startMs) / 1000.0);
            String sp = FactoryService.npsShort();
            t.setText(String.format("%,d 국면%s\n%s\n%s\n\n화면을 두 번 누르면 돌아가기", total,
                    FactoryService.running ? String.format(", %.1f 국면/초", FactoryService.sessionPos / sec) : ", 멈춤",
                    sp, FactoryService.status));
            if (tick++ % 30 == 0) {               // 30초마다 위치 이동
                int w = Math.max(1, root.getWidth() - t.getWidth()), hh = Math.max(1, root.getHeight() - t.getHeight());
                t.setTranslationX(rnd.nextInt(w));
                t.setTranslationY(rnd.nextInt(hh));
            }
            if (!FactoryService.running && tick > 5) t.setTextColor(0xFF6A3A3A);
            h.postDelayed(this, 1000);
        }
    };

    @Override protected void onResume() { super.onResume(); hideBars(); h.post(upd); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(upd); }
}
