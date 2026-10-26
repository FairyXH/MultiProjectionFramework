package com.fairyxh.multiprojection.rule;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

/** 后台单应用录制策略，前端经 su 写入，system_server 实时读取。 */
public final class CaptureSettings {
    public static final int RAISE_TASK = 0;
    public static final int CANCEL_CAPTURE = 1;
    public static final int DEFAULT_AUTO_RETURN_DELAY_MS = 1500;
    private static final String PATH = "/data/system/mpfw/settings.json";
    private static final String PREFS = "capture_settings";

    private CaptureSettings() {}

    public static int readForSystem() {
        try {
            File file = new File(PATH);
            if (!file.isFile() || file.length() > 4096) return RAISE_TASK;
            return normalize(new JSONObject(new String(Files.readAllBytes(file.toPath()),
                    StandardCharsets.UTF_8)).optInt("backgroundMode", RAISE_TASK));
        } catch (Throwable ignored) {
            return RAISE_TASK;
        }
    }

    public static boolean readAutoReturnForSystem() {
        try {
            File file = new File(PATH);
            if (!file.isFile() || file.length() > 4096) return false;
            return new JSONObject(new String(Files.readAllBytes(file.toPath()),
                    StandardCharsets.UTF_8)).optBoolean("autoReturnDefault", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int readAutoReturnDelayForSystem() {
        try {
            File file = new File(PATH);
            if (!file.isFile() || file.length() > 4096) return DEFAULT_AUTO_RETURN_DELAY_MS;
            return normalizeDelay(new JSONObject(new String(Files.readAllBytes(file.toPath()),
                    StandardCharsets.UTF_8)).optInt("autoReturnDelayMs", DEFAULT_AUTO_RETURN_DELAY_MS));
        } catch (Throwable ignored) {
            return DEFAULT_AUTO_RETURN_DELAY_MS;
        }
    }

    public static int readForApp(Context context) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "cat " + PATH).start();
            if (process.waitFor(3, TimeUnit.SECONDS) && process.exitValue() == 0) {
                byte[] bytes = process.getInputStream().readAllBytes();
                return normalize(new JSONObject(new String(bytes, StandardCharsets.UTF_8))
                        .optInt("backgroundMode", RAISE_TASK));
            }
        } catch (Throwable ignored) {
        } finally {
            if (process != null) process.destroy();
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt("backgroundMode", RAISE_TASK);
    }

    public static boolean readAutoReturnForApp(Context context) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "cat " + PATH).start();
            if (process.waitFor(3, TimeUnit.SECONDS) && process.exitValue() == 0) {
                byte[] bytes = process.getInputStream().readAllBytes();
                return new JSONObject(new String(bytes, StandardCharsets.UTF_8))
                        .optBoolean("autoReturnDefault", false);
            }
        } catch (Throwable ignored) {
        } finally {
            if (process != null) process.destroy();
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean("autoReturnDefault", false);
    }

    public static int readAutoReturnDelayForApp(Context context) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "cat " + PATH).start();
            if (process.waitFor(3, TimeUnit.SECONDS) && process.exitValue() == 0) {
                byte[] bytes = process.getInputStream().readAllBytes();
                return normalizeDelay(new JSONObject(new String(bytes, StandardCharsets.UTF_8))
                        .optInt("autoReturnDelayMs", DEFAULT_AUTO_RETURN_DELAY_MS));
            }
        } catch (Throwable ignored) {
        } finally {
            if (process != null) process.destroy();
        }
        return normalizeDelay(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt("autoReturnDelayMs", DEFAULT_AUTO_RETURN_DELAY_MS));
    }

    public static boolean save(Context context, int requestedMode) {
        return saveSettings(context, normalize(requestedMode), readAutoReturnForApp(context),
                readAutoReturnDelayForApp(context));
    }

    public static boolean saveAutoReturnDefault(Context context, boolean enabled) {
        return saveSettings(context, readForApp(context), enabled,
                readAutoReturnDelayForApp(context));
    }

    public static boolean saveAutoReturnDelayDefault(Context context, int delayMs) {
        if (delayMs < 0) return false;
        return saveSettings(context, readForApp(context), readAutoReturnForApp(context), delayMs);
    }

    private static boolean saveSettings(Context context, int mode, boolean autoReturnDefault,
            int delayMs) {
        Process process = null;
        try {
            String json = "{\"backgroundMode\":" + mode
                    + ",\"autoReturnDefault\":" + autoReturnDefault
                    + ",\"autoReturnDelayMs\":" + normalizeDelay(delayMs) + "}";
            String command = "mkdir -p /data/system/mpfw && chmod 755 /data/system/mpfw && "
                    + "printf '%s' '" + json + "' > " + PATH + ".tmp && "
                    + "chmod 644 " + PATH + ".tmp && mv " + PATH + ".tmp " + PATH;
            process = new ProcessBuilder("su", "-c", command).start();
            if (!process.waitFor(5, TimeUnit.SECONDS) || process.exitValue() != 0) return false;
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putInt("backgroundMode", mode)
                    .putBoolean("autoReturnDefault", autoReturnDefault)
                    .putInt("autoReturnDelayMs", normalizeDelay(delayMs)).apply();
            return true;
        } catch (Throwable t) {
            Log.w("MPFw-Settings", "save failed", t);
            return false;
        } finally {
            if (process != null) process.destroy();
        }
    }

    private static int normalize(int mode) {
        return mode == CANCEL_CAPTURE ? CANCEL_CAPTURE : RAISE_TASK;
    }

    private static int normalizeDelay(int delayMs) {
        return delayMs < 0 ? DEFAULT_AUTO_RETURN_DELAY_MS : delayMs;
    }
}
