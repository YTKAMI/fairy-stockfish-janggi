package com.minjoon.janggifactory;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import static com.minjoon.janggifactory.Palette.*;

public class MainActivity extends Activity {
    static final String[] NODE_NAMES = {"8천 (빠름)", "2만 (보통, 추천)", "6만 (좋음)", "20만 (아주 좋음, 느림)"};
    static final int[] NODES = {8000, 20000, 60000, 200000};
    static final String[] GOAL_NAMES = {"5만 국면", "10만 국면", "20만 국면", "50만 국면", "100만 국면", "제한 없음"};
    static final long[] GOALS = {50_000, 100_000, 200_000, 500_000, 1_000_000, 0};
    static final long LAP = 900_000;          // 목표가 없을 때: 점 하나 = 1만 국면, 한 바퀴 90만
    static final int MB_PER_WORKER = 170;

    private final Handler h = new Handler(Looper.getMainLooper());
    private BoardView board;
    private WinBar winBar;
    private TextView stateText, total, totalNote, choText, hanText, vSpeed, vEngine, vLeft, vBattery, memView, logView;
    private View stateDot;
    private Button startBtn;
    private Spinner wSp, nSp, gSp;
    private int cores, memOk;
    private long totalMb;
    private Typeface serif, serifBold;

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }
    private int px(float v) { return (int) dp(v); }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.25f);
        return t;
    }

    private LinearLayout.LayoutParams full(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(top);
        return lp;
    }

    private GradientDrawable shape(int fillColor, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fillColor);
        if (stroke != 0) g.setStroke(px(1), stroke);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(primary ? 17 : 15);
        b.setTypeface(primary ? serifBold : Typeface.DEFAULT);
        b.setTextColor(primary ? LACQUER : PEARL);
        b.setBackground(primary ? shape(PEARL, 0, 14) : shape(Color.TRANSPARENT, LINE, 14));
        b.setStateListAnimator(null);
        b.setPadding(px(12), px(primary ? 16 : 12), px(12), px(primary ? 16 : 12));
        return b;
    }

    /** 장 제목: 명조 굵게, 위에 판 줄 같은 가는 선 */
    private void section(LinearLayout root, String title) {
        View rule = new View(this);
        rule.setBackgroundColor(LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, px(1)));
        lp.topMargin = px(28);
        root.addView(rule, lp);
        TextView t = text(title, 18, PEARL);
        t.setTypeface(serifBold);
        root.addView(t, full(14));
    }

    /** 이름 — 값 한 줄 (이름은 왼쪽 고정 폭, 값은 이어서) */
    private TextView row(LinearLayout parent, String label) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        TextView k = text(label, 14, PEARL_DIM);
        r.addView(k, new LinearLayout.LayoutParams(px(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = text("", 15, PEARL);
        v.setFontFeatureSettings("tnum");
        r.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        parent.addView(r, full(8));
        return v;
    }

    private Spinner spinner(LinearLayout parent, String label, String[] items, int sel) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(text(label, 14, PEARL_DIM), new LinearLayout.LayoutParams(px(84), ViewGroup.LayoutParams.WRAP_CONTENT));
        Spinner s = new Spinner(this, Spinner.MODE_DROPDOWN);
        ArrayAdapter<String> a = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            @Override public View getView(int pos, View cv, ViewGroup p) {
                TextView v = (TextView) super.getView(pos, cv, p);
                v.setTextColor(isEnabled() ? PEARL : PEARL_DIM);
                v.setTextSize(16);
                return v;
            }
            boolean isEnabled() { return !FactoryService.running; }
        };
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        s.setSelection(Math.max(0, Math.min(items.length - 1, sel)));
        s.setBackground(shape(Color.TRANSPARENT, LINE, 10));
        s.setPadding(px(4), px(2), px(4), px(2));
        r.addView(s, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        parent.addView(r, full(10));
        return s;
    }

    /** 초 승 / 한 승 비율 막대 */
    static class WinBar extends View {
        int cho, han;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        WinBar(Context c) { super(c); }
        void set(int c, int h) { if (c != cho || h != han) { cho = c; han = h; invalidate(); } }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), hh = getHeight(), d = getResources().getDisplayMetrics().density, gap = 3 * d;
            int n = cho + han;
            float split = n == 0 ? w / 2 : Math.max(hh, Math.min(w - hh, w * cho / n));
            p.setColor(n == 0 ? LINE : CHO);
            cv.drawRoundRect(new RectF(0, 0, split - gap / 2, hh), hh / 2, hh / 2, p);
            p.setColor(n == 0 ? LINE : HAN);
            cv.drawRoundRect(new RectF(split + gap / 2, 0, w, hh), hh / 2, hh / 2, p);
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(LACQUER);
        getWindow().setNavigationBarColor(LACQUER);
        serif = Typeface.create("serif", Typeface.NORMAL);
        serifBold = Typeface.create("serif", Typeface.BOLD);
        cores = Runtime.getRuntime().availableProcessors();
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        getSystemService(ActivityManager.class).getMemoryInfo(mi);
        totalMb = mi.totalMem / (1024 * 1024);
        memOk = (int) Math.max(1, Math.min(cores, (totalMb / 2) / MB_PER_WORKER));
        SharedPreferences sp = FactoryService.prefs(this);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(LACQUER);
        sv.setFitsSystemWindows(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(20), px(20), px(20), px(32));
        sv.addView(root);

        // 머리: 제목 + 상태
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("장기 데이터 공장", 24, PEARL);
        title.setTypeface(serifBold);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        stateDot = new View(this);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(px(8), px(8));
        dl.rightMargin = px(6);
        head.addView(stateDot, dl);
        stateText = text("", 14, PEARL_DIM);
        head.addView(stateText);
        root.addView(head);
        root.addView(text("Fairy-Stockfish 자가대국으로 신경망 학습 데이터를 모읍니다.", 14, PEARL_DIM), full(4));

        // 판 (진행률)
        board = new BoardView(this);
        root.addView(board, full(20));

        total = text("0", 40, PEARL);
        total.setTypeface(serifBold);
        total.setFontFeatureSettings("tnum");
        root.addView(total, full(14));
        totalNote = text("", 14, PEARL_DIM);
        root.addView(totalNote, full(0));

        // 승패
        LinearLayout wl = new LinearLayout(this);
        wl.setOrientation(LinearLayout.HORIZONTAL);
        choText = text("", 14, CHO);
        hanText = text("", 14, HAN);
        hanText.setGravity(Gravity.END);
        wl.addView(choText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        wl.addView(hanText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(wl, full(18));
        winBar = new WinBar(this);
        LinearLayout.LayoutParams wbl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(6));
        wbl.topMargin = px(6);
        root.addView(winBar, wbl);

        // 지금 상황
        LinearLayout now = new LinearLayout(this);
        now.setOrientation(LinearLayout.VERTICAL);
        root.addView(now, full(12));
        vSpeed = row(now, "속도");
        vEngine = row(now, "엔진");
        vLeft = row(now, "남은 시간");
        vBattery = row(now, "배터리");

        startBtn = button("시작", true);
        root.addView(startBtn, full(24));
        startBtn.setOnClickListener(v -> onStartStop());
        Button dark = button("화면을 까맣게 하고 계속", false);
        root.addView(dark, full(10));
        dark.setOnClickListener(v -> startActivity(new Intent(this, DarkActivity.class)));
        TextView darkNote = text("화면을 끄면 휴대폰이 CPU를 크게 줄여요. 이 버튼은 화면을 켠 채 까맣게 만들어 속도를 유지해요. 두 번 누르면 돌아와요.", 13, PEARL_DIM);
        root.addView(darkNote, full(8));

        // 설정
        section(root, "설정");
        String[] wn = new String[cores];
        for (int i = 0; i < cores; i++)
            wn[i] = (i + 1) + "개" + (i + 1 > memOk ? " (메모리 부족 주의)" : i + 1 == memOk ? " (추천)" : i + 1 == Math.max(1, memOk / 2) ? " (발열 적음)" : "");
        wSp = spinner(root, "동시 대국", wn, sp.getInt("workers", memOk) - 1);
        memView = text("", 13, PEARL_DIM);
        LinearLayout.LayoutParams ml = full(4);
        ml.leftMargin = px(84);
        root.addView(memView, ml);
        nSp = spinner(root, "수마다 읽기", NODE_NAMES, sp.getInt("nodesIdx", 1));
        gSp = spinner(root, "목표", GOAL_NAMES, sp.getInt("goalIdx", 2));
        AdapterView.OnItemSelectedListener save = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> a, View v, int pos, long id) {
                FactoryService.prefs(MainActivity.this).edit()
                        .putInt("workers", wSp.getSelectedItemPosition() + 1)
                        .putInt("nodesIdx", nSp.getSelectedItemPosition())
                        .putInt("goalIdx", gSp.getSelectedItemPosition()).apply();
                refresh();
            }
            @Override public void onNothingSelected(AdapterView<?> a) { }
        };
        wSp.setOnItemSelectedListener(save);
        nSp.setOnItemSelectedListener(save);
        gSp.setOnItemSelectedListener(save);

        // 파일
        section(root, "파일");
        TextView where = text("내장 메모리 › Download › 장기데이터", 15, PEARL);
        root.addView(where, full(8));
        root.addView(text("휴대폰을 USB로 연결해 이 폴더의 .npz 파일을 PC의 장기엔진판\\nn\\data 폴더로 복사한 뒤 3_학습.bat을 실행하세요.", 13, PEARL_DIM), full(4));
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        Button bat = button("배터리 최적화 끄기", false);
        Button reset = button("카운터 0으로", false);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        hl.rightMargin = px(5);
        btns.addView(bat, hl);
        LinearLayout.LayoutParams hr = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        hr.leftMargin = px(5);
        btns.addView(reset, hr);
        root.addView(btns, full(14));
        bat.setOnClickListener(v -> askBattery());
        reset.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("모은 국면 카운터를 0으로 되돌릴까요? 저장된 파일은 그대로 남아요.")
                .setPositiveButton("0으로 되돌리기", (d, w) -> { FactoryService.prefs(this).edit().putLong("total", 0).putLong("files", 0).apply(); refresh(); })
                .setNegativeButton("취소", null).show());

        // 기록
        section(root, "기록");
        logView = text("", 13, PEARL_DIM);
        root.addView(logView, full(8));

        setContentView(sv);
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
    }

    private void askBattery() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm.isIgnoringBatteryOptimizations(getPackageName())) {
            new AlertDialog.Builder(this).setMessage("배터리 최적화가 이미 꺼져 있어요.").setPositiveButton("확인", null).show();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void onStartStop() {
        if (FactoryService.running) {
            startService(new Intent(this, FactoryService.class).setAction(FactoryService.ACTION_STOP));
            refresh();
            return;
        }
        long goal = GOALS[gSp.getSelectedItemPosition()];
        long have = FactoryService.prefs(this).getLong("total", 0);
        if (goal > 0 && have >= goal) {
            new AlertDialog.Builder(this).setMessage("목표 " + GOAL_NAMES[gSp.getSelectedItemPosition()] + "를 이미 채웠어요. 목표를 늘리거나 카운터를 0으로 되돌린 뒤 시작하세요.")
                    .setPositiveButton("확인", null).show();
            return;
        }
        Intent i = new Intent(this, FactoryService.class).setAction(FactoryService.ACTION_START)
                .putExtra("workers", wSp.getSelectedItemPosition() + 1)
                .putExtra("nodes", NODES[nSp.getSelectedItemPosition()])
                .putExtra("goal", goal);
        startForegroundService(i);
        h.postDelayed(this::refresh, 300);
    }

    private static String man(double v) {          // 3,470,000 → "347만"
        return v >= 1e4 ? String.format("%,.0f만", v / 1e4) : String.format("%,.0f", v);
    }

    private void refresh() {
        SharedPreferences sp = FactoryService.prefs(this);
        long t = sp.getLong("total", 0);
        long goal = GOALS[gSp.getSelectedItemPosition()];
        boolean run = FactoryService.running;

        // 판과 숫자
        if (goal > 0) {
            board.set((float) Math.min(1.0, t / (double) goal), run);
            totalNote.setText(t >= goal ? "국면을 모았어요. 목표를 채웠어요."
                    : String.format("국면을 모았어요. 목표 %s의 %.0f%%예요.", GOAL_NAMES[gSp.getSelectedItemPosition()], t * 100.0 / goal));
        } else {
            long lap = t / LAP;
            board.set((t % LAP) / (float) LAP, run);
            totalNote.setText("국면을 모았어요. 판의 점 하나가 1만 국면이에요" + (lap > 0 ? String.format(" (%d바퀴째).", lap + 1) : "."));
        }
        total.setText(String.format("%,d", t));

        // 상태
        String st = run ? (FactoryService.stopping ? "마무리하는 중" : "만드는 중") : "멈춤";
        stateText.setText(st);
        stateText.setTextColor(run ? PEARL : PEARL_DIM);
        stateDot.setBackground(shape(run ? PEARL : LINE, 0, 4));

        // 승패
        int cw = FactoryService.choWins, hw = FactoryService.hanWins;
        choText.setText(String.format("초 %,d승", cw));
        hanText.setText(String.format("한 %,d승", hw));
        winBar.set(cw, hw);

        // 지금 상황
        double sec = Math.max(1, (System.currentTimeMillis() - FactoryService.startMs) / 1000.0);
        double rate = FactoryService.sessionPos / sec;
        if (run || FactoryService.games > 0) {
            vSpeed.setText(String.format("%.1f 국면/초, 이번에 %,d국면 %,d판", run ? rate : 0, FactoryService.sessionPos, FactoryService.games));
            String nps = FactoryService.npsShort();
            vEngine.setText(nps.isEmpty() ? "측정하는 중" : nps);
        } else {
            vSpeed.setText("시작하면 여기에 나와요");
            vEngine.setText(FactoryService.cpuHasDotprod() ? "신형 CPU용 엔진 (dotprod 가속)" : "기본 ARM 엔진");
        }
        if (run && goal > 0 && rate > 0 && t < goal) {
            long left = (long) ((goal - t) / rate);
            vLeft.setText(left >= 3600 ? String.format("약 %d시간 %d분", left / 3600, left / 60 % 60) : String.format("약 %d분", Math.max(1, left / 60)));
        } else vLeft.setText(goal > 0 ? (t >= goal ? "목표를 채웠어요" : "—") : "목표 없음");

        Intent bi = null;
        try {
            IntentFilter bf = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            bi = Build.VERSION.SDK_INT >= 33 ? registerReceiver(null, bf, RECEIVER_NOT_EXPORTED) : registerReceiver(null, bf);
        } catch (Exception ignored) { }
        if (bi != null) {
            int temp = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
            int lv = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            boolean plug = bi.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            vBattery.setText(String.format("%d%%%s, %.1f°C%s", lv * 100 / Math.max(1, sc), plug ? " 충전 중" : "", temp / 10.0,
                    temp >= 450 ? "\n뜨거워요. 동시 대국을 줄이거나 시원한 곳에 두세요." : ""));
            vBattery.setTextColor(temp >= 450 ? WARN : PEARL);
        }

        // 버튼과 설정
        startBtn.setText(run ? (FactoryService.stopping ? "바로 멈추기" : "멈추기") : "시작");
        startBtn.setBackground(run ? shape(HAN, 0, 14) : shape(PEARL, 0, 14));
        startBtn.setTextColor(run ? Color.WHITE : LACQUER);
        int w = wSp.getSelectedItemPosition() + 1;
        memView.setText(String.format("메모리 약 %.1fGB 사용 (휴대폰 %.1fGB), CPU 코어 %d개", w * MB_PER_WORKER / 1024.0, totalMb / 1024.0, cores));
        memView.setTextColor(w > memOk ? WARN : PEARL_DIM);
        wSp.setEnabled(!run);
        nSp.setEnabled(!run);

        StringBuilder sb = new StringBuilder();
        synchronized (FactoryService.log) {
            for (int i = FactoryService.log.size() - 1, k = 0; i >= 0 && k < 12; i--, k++) sb.append(FactoryService.log.get(i)).append('\n');
        }
        logView.setText(sb.length() > 0 ? sb.toString().trim() : "아직 기록이 없어요. 시작하면 엔진 준비와 저장 소식이 여기에 쌓여요.");
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); h.postDelayed(this, 1000); }
    };

    @Override protected void onResume() { super.onResume(); h.post(tick); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(tick); }
}
