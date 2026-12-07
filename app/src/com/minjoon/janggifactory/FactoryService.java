package com.minjoon.janggifactory;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** 자가대국 생성기(libgen.so)를 띄워 두고, 만들어진 파일을 다운로드/장기데이터 로 옮기는 서비스. */
public class FactoryService extends Service {
    public static final String ACTION_START = "start";
    public static final String ACTION_STOP = "stop";
    public static final String ACTION_KILL = "kill";
    static final String FOLDER = "Download/장기데이터/";
    static final String CH = "factory";
    static final int NID = 1;

    // ---- 화면이 읽어 가는 상태 (간단히 static) ----
    static volatile boolean running = false;
    static volatile boolean stopping = false;
    static volatile int games = 0, choWins = 0, hanWins = 0, files = 0, workersReady = 0;
    static volatile long sessionPos = 0, startMs = 0;
    static volatile String status = "대기 중";
    static final double[] workerNps = new double[64];   // 워커별 최근 탐색 속도 (노드/초)
    static volatile int nodesSetting = 0;
    /** "347만 노드/초 (워커 8개, 각 32만~51만)" */
    static String npsShort() {
        double sum = 0, mn = Double.MAX_VALUE, mx = 0;
        int k = 0;
        synchronized (workerNps) {
            for (double v : workerNps) if (v > 0) { sum += v; mn = Math.min(mn, v); mx = Math.max(mx, v); k++; }
        }
        if (k == 0) return "";
        return String.format("%,.0f만 노드/초 (워커 %d개, 각 %,.0f만~%,.0f만)", sum / 1e4, k, mn / 1e4, mx / 1e4);
    }

    static String npsText() {
        double sum = 0, mn = Double.MAX_VALUE, mx = 0;
        int k = 0;
        synchronized (workerNps) {
            for (double v : workerNps) if (v > 0) { sum += v; mn = Math.min(mn, v); mx = Math.max(mx, v); k++; }
        }
        if (k == 0) return "";
        return String.format("엔진 속도: 합계 %,.0f만 노드/초 · 워커당 %,.0f만~%,.0f만 (%d개)", sum / 1e4, mn / 1e4, mx / 1e4, k);
    }
    static final List<String> log = new ArrayList<>();

    private Process proc;
    private OutputStream procIn;
    private PowerManager.WakeLock wake;
    private Thread reader;
    private long goal;

    static void addLog(String s) {
        synchronized (log) {
            log.add(s);
            while (log.size() > 60) log.remove(0);
        }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("factory", MODE_PRIVATE); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(a)) { requestStop(); return START_NOT_STICKY; }
        if (ACTION_KILL.equals(a)) { killNow(); return START_NOT_STICKY; }
        if (ACTION_START.equals(a) && !running) {
            startForegroundNow("시작하는 중…");
            int workers = intent.getIntExtra("workers", 4);
            int nodes = intent.getIntExtra("nodes", 20000);
            goal = intent.getLongExtra("goal", 0);
            launch(workers, nodes);
        }
        return START_NOT_STICKY;
    }

    private void startForegroundNow(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, "데이터 만들기", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Notification n = buildNote(text);
        if (Build.VERSION.SDK_INT >= 34) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NID, n);
    }

    private Notification buildNote(String text) {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stop = new Intent(this, FactoryService.class).setAction(ACTION_STOP);
        PendingIntent ps = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("장기 데이터 공장")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "멈추기", ps).build())
                .build();
    }

    private void updateNote(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(NID, buildNote(text));
    }

    private File outDir() {
        File d = new File(getFilesDir(), "out");
        d.mkdirs();
        return d;
    }

    private File nnue() throws Exception {
        File f = new File(getFilesDir(), "janggi.nnue");
        long want = -1;
        try (InputStream in = getAssets().open("janggi.nnue")) {
            if (f.exists() && f.length() > 1_000_000) return f;
            File tmp = new File(getFilesDir(), "janggi.nnue.tmp");
            try (OutputStream o = new FileOutputStream(tmp)) {
                byte[] b = new byte[1 << 16];
                int n;
                while ((n = in.read(b)) > 0) o.write(b, 0, n);
            }
            if (!tmp.renameTo(f)) throw new Exception("NNUE 복사 실패");
        }
        return f;
    }

    private void launch(int workers, int nodes) {
        running = true;
        stopping = false;
        games = choWins = hanWins = files = workersReady = 0;
        sessionPos = 0;
        startMs = System.currentTimeMillis();
        status = "엔진 준비 중…";
        synchronized (log) { log.clear(); }
        synchronized (workerNps) { java.util.Arrays.fill(workerNps, 0); }
        nodesSetting = nodes;
        PowerManager pm = getSystemService(PowerManager.class);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "janggi:factory");
        wake.acquire();
        new Thread(() -> {
            try {
                moveLeftovers();
                String lib = getApplicationInfo().nativeLibraryDir;
                int seed = (int) ((System.currentTimeMillis() / 1000) % 100000);
                boolean dot = cpuHasDotprod();
                String fsk = lib + (dot ? "/libfskdot.so" : "/libfsk.so");
                addLog("엔진: " + (dot ? "신형 CPU용 (dotprod 가속)" : "기본 ARM용"));
                ProcessBuilder pb = new ProcessBuilder(lib + "/libgen.so", fsk, ""   /* 장기 신경망은 엔진에 내장 */,
                        outDir().getAbsolutePath(), String.valueOf(workers), String.valueOf(nodes), String.valueOf(seed), "5", "16",
                        new File(getFilesDir(), "opening_cache.bin").getAbsolutePath());
                pb.redirectErrorStream(true);
                proc = pb.start();
                procIn = proc.getOutputStream();
                addLog("시작: 워커 " + workers + "개 · 수마다 " + nodes + "국면");
                readLoop(proc.getInputStream(), workers);
                int code = proc.waitFor();
                if (code != 0 && !stopping) addLog("생성기가 끝났습니다 (코드 " + code + ")");
            } catch (Exception e) {
                addLog("오류: " + e.getMessage());
            } finally {
                moveLeftovers();
                finish();
            }
        }).start();
    }

    /** CPU 가 sdot(점곱) 명령을 지원하는지 — 모든 코어가 지원해야 함. */
    static boolean cpuHasDotprod() {
        try (BufferedReader r = new BufferedReader(new java.io.FileReader("/proc/cpuinfo"))) {
            String l;
            int feat = 0, dp = 0;
            while ((l = r.readLine()) != null) {
                if (l.startsWith("Features")) {
                    feat++;
                    if ((" " + l.split(":", 2)[1] + " ").contains(" asimddp ")) dp++;
                }
            }
            return feat > 0 && feat == dp;
        } catch (Exception e) {
            return false;
        }
    }

    private void readLoop(InputStream is, int workers) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        String l;
        long lastNote = 0;
        while ((l = br.readLine()) != null) {
            if (l.startsWith("R ")) {
                workersReady++;
                status = "만드는 중 (워커 " + workersReady + "/" + workers + ")";
            } else if (l.startsWith("G ")) {
                String[] t = l.split(" ");
                int n = Integer.parseInt(t[1]);
                games++;
                if ("1".equals(t[2])) choWins++; else hanWins++;
                sessionPos += n;
                long total = prefs(this).getLong("total", 0) + n;
                prefs(this).edit().putLong("total", total).apply();
                if (goal > 0 && total >= goal && !stopping) {
                    addLog("목표 " + goal + "국면 달성! 두던 판을 마치고 멈춥니다.");
                    requestStop();
                }
            } else if (l.startsWith("F ")) {
                String[] t = l.split(" ");
                File f = new File(t[1]);
                if (publish(f)) {
                    files++;
                    prefs(this).edit().putLong("files", prefs(this).getLong("files", 0) + 1).apply();
                }
            } else if (l.startsWith("N ")) {
                String[] t = l.split(" ");
                int w = Integer.parseInt(t[1]);
                long nd = Long.parseLong(t[2]), us = Long.parseLong(t[3]);
                if (w >= 0 && w < workerNps.length && us > 0) {
                    boolean first;
                    synchronized (workerNps) { first = workerNps[w] == 0; workerNps[w] = nd * 1e6 / us; }
                    if (first && w == 0) addLog("워커 0 첫 측정: " + String.format("%,.0f", nd * 1e6 / us) + " 노드/초");
                }
            } else if (l.startsWith("U ")) {
                if (l.startsWith("U nnue")) addLog("신경망 확인: " + l.substring(7) + " 사용 중");
                else { addLog("[중지] 엔진이 장기 신경망을 쓰지 않아 데이터 품질이 낮아집니다. 앱을 다시 설치해 주세요."); requestStop(); killNow(); }
            } else if (l.startsWith("C ")) {
                String n = l.substring(2).trim();
                if (!"0".equals(n)) addLog("초반 국면 캐시 " + String.format("%,d", Long.parseLong(n)) + "개 불러옴 (같은 노드 수)");
            } else if (l.startsWith("H ")) {
                String[] t = l.split(" ");
                addLog("초반 중복 국면 " + String.format("%,d", Long.parseLong(t[1])) + "번 탐색 생략 · 캐시 " + String.format("%,d", Long.parseLong(t[2])) + "개");
            } else if (l.startsWith("E ")) {
                addLog(l.substring(2));
            } else if (l.equals("D")) {
                break;
            }
            long now = System.currentTimeMillis();
            if (now - lastNote > 3000) {
                lastNote = now;
                updateNote((stopping ? "마무리 중 · " : "") + String.format("%,d", prefs(this).getLong("total", 0)) + "국면 · " + games + "판");
            }
        }
    }

    /** 내부 폴더의 파일을 다운로드/장기데이터 로 복사하고 지움. */
    private boolean publish(File f) {
        if (!f.exists()) return false;
        ContentResolver cr = getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = null;
        try {
            u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new Exception("다운로드 폴더에 만들 수 없음");
            try (OutputStream o = cr.openOutputStream(u); InputStream in = new FileInputStream(f)) {
                byte[] b = new byte[1 << 16];
                int n;
                while ((n = in.read(b)) > 0) o.write(b, 0, n);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(u, done, null, null);
            f.delete();
            return true;
        } catch (Exception e) {
            if (u != null) try { cr.delete(u, null, null); } catch (Exception ignored) { }
            addLog("저장 실패 (" + f.getName() + "): " + e.getMessage() + " — 다음에 다시 시도합니다");
            return false;
        }
    }

    private void moveLeftovers() {
        File[] fs = outDir().listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.getName().endsWith(".part")) { f.delete(); continue; }
            if (f.getName().endsWith(".npz") && publish(f)) files++;
        }
    }

    private void requestStop() {
        if (!running) { stopSelf(); return; }
        if (stopping) { killNow(); return; }
        stopping = true;
        status = "두던 판을 마치고 저장하는 중… (한 번 더 누르면 바로 멈춤)";
        try {
            if (procIn != null) { procIn.write('q'); procIn.flush(); procIn.close(); }
        } catch (Exception ignored) { }
        updateNote("마무리 중…");
    }

    private void killNow() {
        stopping = true;
        status = "바로 멈추는 중…";
        Process p = proc;
        if (p != null) p.destroyForcibly();
        // 자식 엔진 프로세스는 생성기가 죽으면 입력이 닫혀 스스로 종료됨
    }

    private synchronized void finish() {
        if (!running) return;
        running = false;
        stopping = false;
        status = "멈춤 · 이번에 " + String.format("%,d", sessionPos) + "국면, 파일 " + files + "개";
        addLog(status);
        if (wake != null && wake.isHeld()) wake.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        Process p = proc;
        if (running && p != null) p.destroyForcibly();
        if (wake != null && wake.isHeld()) wake.release();
        super.onDestroy();
    }
}
