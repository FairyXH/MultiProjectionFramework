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
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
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
    public static final String CASE_FULL = "full";
    public static final String CASE_CHOICE = "choice";
    public static final String CASE_FIXED_CHOICE = "fixed_choice";
    private static final int REQUEST_CAPTURE = 41;
    private String currentCase;
    private long requestTime;
    private TextView status;

    @Override
    protected void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        Log.i("MPFw-SelfTest", "activity created package=" + getPackageName());
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(32, 32, 32, 32);
        status = new TextView(this);
        layout.addView(status);
        addButton(layout, "整屏请求", CASE_FULL);
        addButton(layout, "用户选择范围", CASE_CHOICE);
        addButton(layout, "固定整屏请求下选择单应用", CASE_FIXED_CHOICE);
        Button refresh = new Button(this);
        refresh.setText("查看报告");
        refresh.setOnClickListener(v -> showReport());
        layout.addView(refresh);
        setContentView(layout);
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
            status.post(() -> runCase(requested));
    }

    private void addButton(LinearLayout parent, String label, String caseName) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(v -> runCase(caseName));
        parent.addView(button);
    }

    private void runCase(String caseName) {
        if (!CASE_FULL.equals(caseName) && !CASE_CHOICE.equals(caseName)
                && !CASE_FIXED_CHOICE.equals(caseName)) return;
        currentCase = caseName;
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
        status.setText("报告：" + Report.path(this) + "\n\n" + report);
    }

    private static JSONObject base(String caseName) {
        JSONObject row = new JSONObject();
        put(row, "case", caseName);
        put(row, "timeMs", System.currentTimeMillis());
        put(row, "sdk", Build.VERSION.SDK_INT);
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
                handler.postDelayed(() -> finish("frame_timeout"), 10000);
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
                if (nonBlack > 0) handler.post(() -> finish("frame_received"));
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

        private static synchronized void append(Context context, JSONObject row) {
            put(row, "package", context.getPackageName());
            JSONArray array;
            try { array = new JSONArray(read(context)); }
            catch (Throwable ignored) { array = new JSONArray(); }
            array.put(row);
            try (FileOutputStream out = new FileOutputStream(path(context))) {
                out.write(array.toString(2).getBytes(StandardCharsets.UTF_8));
            } catch (Throwable t) { Log.e("MPFw-SelfTest", "report write failed", t); }
        }

        private static String read(Context context) {
            File file = path(context);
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
