package com.fairyxh.multiprojection.rule;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/** Periodically remirrors a still target task to produce a new virtual-display frame. */
public final class TaskFrameHeartbeat {
    private static final String TAG = "MPFw-FrameHeartbeat";
    private static final long INTERVAL_MS = 1200L;
    private static final Map<Integer, Object> RECORDERS = new ConcurrentHashMap<>();
    private static final Map<Object, Runnable> ACTIVE = new ConcurrentHashMap<>();
    private static final Map<Object, Integer> ACTIVE_DISPLAY_IDS = new ConcurrentHashMap<>();
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static volatile XposedInterface sApi;

    private TaskFrameHeartbeat() {}

    public static void install(XposedInterface api, ClassLoader cl) {
        sApi = api;
        try {
            Class<?> recorderClass = Class.forName("com.android.server.wm.ContentRecorder", false, cl);
            Method start = recorderClass.getDeclaredMethod("startRecordingIfNeeded");
            start.setAccessible(true);
            api.hook(start).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            Object recorder = chain.getThisObject();
                            Object id = displayIdOf(recorder);
                            if (id instanceof Integer && field(recorder, "mRecordedSurface") != null) {
                                RECORDERS.put((Integer) id, recorder);
                            }
                        } catch (Throwable t) {
                            log("recorder registration failed: " + t);
                        }
                        return result;
                    });
            log("ContentRecorder hook installed");
            try {
                Method stop = recorderClass.getDeclaredMethod("stopRecording");
                stop.setAccessible(true);
                api.hook(stop).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object id = displayIdOf(chain.getThisObject());
                            Object result = chain.proceed();
                            if (id instanceof Integer) RECORDERS.remove((Integer) id);
                            return result;
                        });
            } catch (Throwable t) {
                log("ContentRecorder cleanup hook unavailable: " + t);
            }
        } catch (Throwable t) {
            log("ContentRecorder hook unavailable: " + t);
        }
    }

    static void start(Object projection, int displayId) {
        if (projection == null || displayId < 0) return;
        Runnable pulse = new Runnable() {
            private int attempts;
            private boolean logged;

            @Override public void run() {
                if (ACTIVE.get(projection) != this) return;
                Object recorder = RECORDERS.get(displayId);
                Object surface = recorder == null ? null : field(recorder, "mRecordedSurface");
                if (surface == null) {
                    if (++attempts <= 10) HANDLER.postDelayed(this, INTERVAL_MS);
                    else stop(projection);
                    return;
                }
                try {
                    Object display = field(recorder, "mDisplayContent");
                    Object wm = field(display, "mWmService");
                    Object globalLock = field(wm, "mGlobalLock");
                    if (globalLock == null) throw new IllegalStateException("WindowManager lock unavailable");
                    Method pause = recorder.getClass().getDeclaredMethod("pauseRecording");
                    Method resume = recorder.getClass().getDeclaredMethod("startRecordingIfNeeded");
                    pause.setAccessible(true);
                    resume.setAccessible(true);
                    synchronized (globalLock) {
                        if (field(recorder, "mRecordedSurface") == null) {
                            throw new IllegalStateException("recorded surface disappeared");
                        }
                        pause.invoke(recorder);
                        resume.invoke(recorder);
                        if (field(recorder, "mRecordedSurface") == null) {
                            throw new IllegalStateException("task mirror did not restart");
                        }
                    }
                    attempts = 0;
                    if (!logged) {
                        log("task mirror refresh active: displayId=" + displayId);
                        logged = true;
                    }
                    HANDLER.postDelayed(this, INTERVAL_MS);
                } catch (Throwable t) {
                    log("frame heartbeat stopped: displayId=" + displayId + " error=" + t);
                    stop(projection);
                }
            }
        };
        Runnable previous = ACTIVE.put(projection, pulse);
        ACTIVE_DISPLAY_IDS.put(projection, displayId);
        if (previous != null) HANDLER.removeCallbacks(previous);
        HANDLER.postDelayed(pulse, INTERVAL_MS);
        log("frame heartbeat started: displayId=" + displayId);
    }

    static void stop(Object projection) {
        Runnable pulse = ACTIVE.remove(projection);
        if (pulse != null) HANDLER.removeCallbacks(pulse);
        Integer displayId = ACTIVE_DISPLAY_IDS.remove(projection);
        if (displayId != null) RECORDERS.remove(displayId);
    }

    private static Object field(Object object, String name) {
        if (object == null) return null;
        for (Class<?> c = object.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(object);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static Object displayIdOf(Object recorder) {
        return field(field(recorder, "mDisplayContent"), "mDisplayId");
    }

    private static void log(String message) {
        try {
            if (sApi != null) sApi.log(Log.INFO, TAG, message);
        } catch (Throwable ignored) {
        }
        Log.i("MPFw", "[FrameHeartbeat] " + message);
    }
}
