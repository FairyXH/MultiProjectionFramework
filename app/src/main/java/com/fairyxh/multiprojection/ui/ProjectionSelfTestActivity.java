package com.fairyxh.multiprojection.ui;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.AtomicFile;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** A normal third-party MediaProjection client bundled with the module APK. */
public final class ProjectionSelfTestActivity extends Activity {
    public static final String ACTION_RUN = "com.fairyxh.multiprojection.action.RUN_SELF_TEST";
    public static final String EXTRA_CASE = "case";
    public static final String EXTRA_HOLD_MS = "holdMs";
    public static final String CASE_FULL = "full";
    public static final String CASE_CHOICE = "choice";
    public static final String CASE_FIXED_CHOICE = "fixed_choice";
    private static final int REQUEST_CAPTURE = 41;
    private String currentCase;
    private long requestTime;
    private long holdMs;
    private TextView status;

    @Override
    protected void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        Log.i("MPFw-SelfTest", "activity created package=" + getPackageName());
        getWindow().setStatusBarColor(iOSStyle.BG);
        getWindow().setNavigationBarColor(iOSStyle.BG);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(iOSStyle.BG);
        layout.addView(iOSStyle.sectionTitle(this, "录屏自测"));
        LinearLayout card = iOSStyle.card(this);
        TextView intro = iOSStyle.cellDetail(this,
                "测试系统授权、画面获取和停止回调。报告保存在本应用文件目录。");
        intro.setPadding(0, iOSStyle.dp(this, 12), 0, iOSStyle.dp(this, 12));
        iOSStyle.addCell(card, intro, true);
        layout.addView(card);
        layout.addView(iOSStyle.sectionTitle(this, "测试场景"));
        status = new TextView(this);
        addButton(layout, "整屏请求", CASE_FULL);
        addButton(layout, "用户选择范围", CASE_CHOICE);
        addButton(layout, "固定整屏请求下选择单应用", CASE_FIXED_CHOICE);
        TextView hold = iOSStyle.button(this, "整屏持续录制 15 秒", false);
        hold.setOnClickListener(v -> runCase(CASE_FULL, 15000));
        addButtonView(layout, hold);
        TextView refresh = iOSStyle.button(this, "刷新报告", false);
        refresh.setOnClickListener(v -> showReport());
        addButtonView(layout, refresh);
        layout.addView(iOSStyle.sectionTitle(this, "最近报告"));
        LinearLayout reportCard = iOSStyle.card(this);
        status.setTextColor(iOSStyle.TEXT_SECONDARY);
        status.setTextSize(12);
        status.setTextIsSelectable(true);
        status.setPadding(0, iOSStyle.dp(this, 10), 0, iOSStyle.dp(this, 10));
        iOSStyle.addCell(reportCard, status, true);
        layout.addView(reportCard);
        scroll.addView(layout);
        setContentView(scroll);
        showReport();
        runIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        runIntent(intent);
    }

    private void runIntent(Intent intent) {
        String requested = intent.getStringExtra(EXTRA_CASE);
        if (ACTION_RUN.equals(intent.getAction()) && requested != null)
            status.post(() -> runCase(requested, intent.getLongExtra(EXTRA_HOLD_MS, 0)));
    }

    private void addButton(LinearLayout parent, String label, String caseName) {
        TextView button = iOSStyle.button(this, label, true);
        button.setOnClickListener(v -> runCase(caseName));
        addButtonView(parent, button);
    }

    private void addButtonView(LinearLayout parent, TextView button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, iOSStyle.dp(this, 48));
        params.setMargins(iOSStyle.dp(this, 16), 0, iOSStyle.dp(this, 16), iOSStyle.dp(this, 10));
        parent.addView(button, params);
    }

    private void runCase(String caseName) {
        runCase(caseName, 0);
    }

    private void runCase(String caseName, long requestedHoldMs) {
        if (!CASE_FULL.equals(caseName) && !CASE_CHOICE.equals(caseName)
                && !CASE_FIXED_CHOICE.equals(caseName)) return;
        currentCase = caseName;
        holdMs = Math.min(30000, Math.max(0, requestedHoldMs));
        Log.i("MPFw-SelfTest", "request case=" + caseName + " package=" + getPackageName());
        requestTime = SystemClock.elapsedRealtime();
        MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        Intent request;
        if (Build.VERSION.SDK_INT >= 34 && CASE_CHOICE.equals(caseName)) {
            request = manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice());
        } else if (Build.VERSION.SDK_INT >= 34) {
            request = manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay());
        } else {
            request = manager.createScreenCaptureIntent();
        }
        status.setText("等待系统授权：" + caseName);
        startActivityForResult(request, REQUEST_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CAPTURE) return;
        Log.i("MPFw-SelfTest", "consent result case=" + currentCase + " code=" + resultCode
                + " hasData=" + (data != null));
        String caseName = currentCase;
        if (resultCode != RESULT_OK || data == null) {
            JSONObject row = base(caseName);
            put(row, "result", "consent_cancelled");
            put(row, "verdict", "cancelled");
            Report.append(this, row);
            showReport();
            return;
        }
        try {
            DisplayMetrics metrics = getResources().getDisplayMetrics();
            Intent service = new Intent(this, CaptureService.class);
            service.putExtra(EXTRA_CASE, caseName);
            service.putExtra("resultCode", resultCode);
            service.putExtra("resultData", data);
            service.putExtra("requestElapsedMs", SystemClock.elapsedRealtime() - requestTime);
            service.putExtra(EXTRA_HOLD_MS, holdMs);
            service.putExtra("width", metrics.widthPixels);
            service.putExtra("height", metrics.heightPixels);
            service.putExtra("density", metrics.densityDpi);
            Log.i("MPFw-SelfTest", "starting capture service " + service.getComponent());
            Log.i("MPFw-SelfTest", "capture service resolved="
                    + getPackageManager().resolveService(service, 0));
            android.content.ComponentName started = startForegroundService(service);
            Log.i("MPFw-SelfTest", "capture service requested=" + started);
            if (started == null) throw new IllegalStateException("startForegroundService returned null");
            status.setText("授权成功，正在等待画面：" + caseName);
        } catch (Throwable t) {
            Log.e("MPFw-SelfTest", "capture service request failed", t);
            JSONObject row = base(caseName);
            put(row, "result", "service_start_failed");
            put(row, "verdict", "blocked");
            put(row, "error", t.toString());
            Report.append(this, row);
            showReport();
        }
    }

    private void showReport() {
        String report = Report.read(this);
        status.setText("汇总：" + Report.summaryPath(this) + "\n" + Report.readSummary(this)
                + "\n\n明细：" + Report.path(this) + "\n" + report);
    }

    private static JSONObject base(String caseName) {
        JSONObject row = new JSONObject();
        put(row, "case", caseName);
        put(row, "timeMs", System.currentTimeMillis());
        put(row, "sdk", Build.VERSION.SDK_INT);
        put(row, "buildVersion", com.fairyxh.multiprojection.BuildConfig.VERSION_NAME);
        return row;
    }

    private static void put(JSONObject row, String key, Object value) {
        try { row.put(key, value); } catch (Exception ignored) { }
    }

    public static final class CaptureService extends Service {
        private static final String CHANNEL = "mpfw-self-test";
        private final AtomicBoolean finished = new AtomicBoolean();
        private MediaProjection projection;
        private VirtualDisplay display;
        private ImageReader reader;
        private HandlerThread worker;
        private Handler handler;
        private JSONObject report;
        private long started;
        private int frames;
        private long holdMs;
        private boolean visibleFrame;

        @Override
        public IBinder onBind(Intent intent) { return null; }

        @Override
        public void onCreate() {
            super.onCreate();
            Log.i("MPFw-SelfTest", "capture service created");
        }

        @Override
        public int onStartCommand(Intent intent, int flags, int startId) {
            if (intent == null || report != null) return START_NOT_STICKY;
            Log.i("MPFw-SelfTest", "capture service start package=" + getPackageName());
            report = base(intent.getStringExtra(EXTRA_CASE));
            put(report, "requestElapsedMs", intent.getLongExtra("requestElapsedMs", -1));
            holdMs = intent.getLongExtra(EXTRA_HOLD_MS, 0);
            put(report, "holdMs", holdMs);
            started = SystemClock.elapsedRealtime();
            try {
                NotificationManager notifications = getSystemService(NotificationManager.class);
                notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                        "Projection self test", NotificationManager.IMPORTANCE_LOW));
                Notification notification = new Notification.Builder(this, CHANNEL)
                        .setSmallIcon(android.R.drawable.ic_menu_camera)
                        .setContentTitle("MediaProjection 自测").build();
                startForeground(42, notification);
                MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
                Intent resultData = Build.VERSION.SDK_INT >= 33
                        ? intent.getParcelableExtra("resultData", Intent.class)
                        : intent.getParcelableExtra("resultData");
                projection = manager.getMediaProjection(intent.getIntExtra("resultCode", 0), resultData);
                put(report, "projectionAcquired", projection != null);
                projection.registerCallback(new MediaProjection.Callback() {
                    @Override public void onStop() {
                        put(report, "callbackStop", true);
                        finish("stopped");
                    }
                }, new Handler(getMainLooper()));
                int width = Math.max(1, intent.getIntExtra("width", 1080));
                int height = Math.max(1, intent.getIntExtra("height", 2400));
                worker = new HandlerThread("MPFw-CaptureTest");
                worker.start();
                handler = new Handler(worker.getLooper());
                reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
                reader.setOnImageAvailableListener(this::onImage, handler);
                display = projection.createVirtualDisplay("MPFw-self-test", width, height,
                        intent.getIntExtra("density", 440),
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
                put(report, "virtualDisplayId", display.getDisplay().getDisplayId());
                put(report, "virtualDisplayCreated", true);
                handler.postDelayed(() -> finish(visibleFrame ? "frame_received" : "frame_timeout"),
                        holdMs > 0 ? holdMs : 10000);
            } catch (Throwable t) {
                put(report, "error", t.getClass().getName() + ": " + t.getMessage());
                finish("exception");
            }
            return START_NOT_STICKY;
        }

        private void onImage(ImageReader source) {
            Image image = null;
            try {
                image = source.acquireLatestImage();
                if (image == null || finished.get()) return;
                frames++;
                Image.Plane plane = image.getPlanes()[0];
                java.nio.ByteBuffer buffer = plane.getBuffer();
                int pixelStride = plane.getPixelStride();
                int rowStride = plane.getRowStride();
                int nonBlack = 0;
                int samples = 0;
                for (int y = 0; y < image.getHeight(); y += Math.max(1, image.getHeight() / 20)) {
                    for (int x = 0; x < image.getWidth(); x += Math.max(1, image.getWidth() / 20)) {
                        int offset = y * rowStride + x * pixelStride;
                        if (offset + 2 >= buffer.limit()) continue;
                        int rgb = (buffer.get(offset) & 255) + (buffer.get(offset + 1) & 255)
                                + (buffer.get(offset + 2) & 255);
                        if (rgb > 24) nonBlack++;
                        samples++;
                    }
                }
                put(report, "frames", frames);
                put(report, "nonBlackSamples", nonBlack);
                put(report, "totalSamples", samples);
                put(report, "frameElapsedMs", SystemClock.elapsedRealtime() - started);
                if (nonBlack > 0) {
                    visibleFrame = true;
                    if (holdMs == 0) handler.post(() -> finish("frame_received"));
                }
            } catch (Throwable t) {
                put(report, "frameError", t.toString());
                handler.post(() -> finish("frame_exception"));
            } finally {
                if (image != null) image.close();
            }
        }

        private void finish(String result) {
            if (!finished.compareAndSet(false, true)) return;
            put(report, "result", result);
            put(report, "verdict", "frame_received".equals(result) ? "capture_pass"
                    : "stopped".equals(result) ? "stopped" : "capture_fail");
            put(report, "scopeVerified", false);
            put(report, "durationMs", SystemClock.elapsedRealtime() - started);
            try {
                if (display != null) display.release();
                if (reader != null) reader.close();
                if (projection != null && !report.optBoolean("callbackStop")) projection.stop();
                if (worker != null) worker.quitSafely();
            } catch (Throwable t) {
                put(report, "cleanupError", t.toString());
            }
            new Handler(getMainLooper()).postDelayed(() -> {
                Report.append(this, report);
                Log.i("MPFw-SelfTest", report.toString());
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }, 250);
        }
    }

    private static final class Report {
        private static File path(Context context) {
            return new File(context.getExternalFilesDir(null), "projection-self-test.json");
        }

        private static File summaryPath(Context context) {
            return new File(context.getExternalFilesDir(null), "projection-self-test-summary.json");
        }

        private static synchronized void append(Context context, JSONObject row) {
            put(row, "package", context.getPackageName());
            JSONArray array;
            try { array = new JSONArray(read(context)); }
            catch (Throwable ignored) { array = new JSONArray(); }
            array.put(row);
            try {
                write(path(context), array.toString(2));
                JSONObject summary = new JSONObject();
                put(summary, "package", context.getPackageName());
                put(summary, "generatedAtMs", System.currentTimeMillis());
                put(summary, "total", array.length());
                int passed = 0, failed = 0, blocked = 0, cancelled = 0, scopeVerified = 0;
                JSONObject latestByCase = new JSONObject();
                for (int i = 0; i < array.length(); i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) continue;
                    String verdict = item.optString("verdict");
                    if ("capture_pass".equals(verdict)) passed++;
                    else if ("capture_fail".equals(verdict)) failed++;
                    else if ("blocked".equals(verdict)) blocked++;
                    else if ("cancelled".equals(verdict)) cancelled++;
                    if (item.optBoolean("scopeVerified")) scopeVerified++;
                    put(latestByCase, item.optString("case", "unknown"), item);
                }
                put(summary, "capturePass", passed);
                put(summary, "captureFail", failed);
                put(summary, "blocked", blocked);
                put(summary, "cancelled", cancelled);
                put(summary, "scopeVerified", scopeVerified);
                put(summary, "latestByCase", latestByCase);
                write(summaryPath(context), summary.toString(2));
            } catch (Throwable t) { Log.e("MPFw-SelfTest", "report write failed", t); }
        }

        private static void write(File file, String data) throws Exception {
            AtomicFile atomic = new AtomicFile(file);
            FileOutputStream out = atomic.startWrite();
            try {
                out.write(data.getBytes(StandardCharsets.UTF_8));
                atomic.finishWrite(out);
            } catch (Exception t) {
                atomic.failWrite(out);
                throw t;
            }
        }

        private static String readSummary(Context context) {
            return readFile(summaryPath(context));
        }

        private static String read(Context context) {
            return readFile(path(context));
        }

        private static String readFile(File file) {
            if (!file.isFile()) return "[]";
            try (FileInputStream in = new FileInputStream(file)) {
                byte[] data = new byte[(int) file.length()];
                int offset = 0;
                while (offset < data.length) {
                    int n = in.read(data, offset, data.length - offset);
                    if (n < 0) break;
                    offset += n;
                }
                return new String(data, 0, offset, StandardCharsets.UTF_8);
            } catch (Throwable t) { return "[]"; }
        }
    }
}
