package com.fairyxh.multiprojection.rule;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;

/** Keeps WMS recording sessions scoped to their virtual displays. */
public final class MultiDisplayRecordingHook {
    private static final String TAG = "MPFw-MultiDisplay";
    private static final Map<Integer, Recording> RECORDINGS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Integer> CLEARING_DISPLAY = new ThreadLocal<>();
    private static volatile XposedInterface sApi;
    private static Method sValidSession;
    private static Method sGetDisplayId;
    private static Method sGetDisplayContent;
    private static Method sSetSession;
    private static Method sUpdateRecording;
    private static Method sPauseRecording;

    private MultiDisplayRecordingHook() {}

    public static boolean install(XposedInterface api, ClassLoader cl) {
        sApi = api;
        try {
            Class<?> controller = Class.forName("com.android.server.wm.ContentRecordingController", false, cl);
            Class<?> recorder = Class.forName("com.android.server.wm.ContentRecorder", false, cl);
            Class<?> wm = Class.forName("com.android.server.wm.WindowManagerService", false, cl);
            Class<?> root = Class.forName("com.android.server.wm.RootWindowContainer", false, cl);
            Class<?> display = Class.forName("com.android.server.wm.DisplayContent", false, cl);
            Class<?> session = Class.forName("android.view.ContentRecordingSession", false, cl);
            sValidSession = accessible(session.getDeclaredMethod("isValid", session));
            sGetDisplayId = accessible(session.getDeclaredMethod("getVirtualDisplayId"));
            sGetDisplayContent = accessible(root.getDeclaredMethod("getDisplayContentOrCreate", int.class));
            sSetSession = accessible(display.getDeclaredMethod("setContentRecordingSession", session));
            sUpdateRecording = accessible(display.getDeclaredMethod("updateRecording"));
            sPauseRecording = accessible(display.getDeclaredMethod("pauseRecording"));
            Method set = accessible(controller.getDeclaredMethod("setContentRecordingSessionLocked", session, wm));
            Method clear = accessible(recorder.getDeclaredMethod("clearContentRecordingSession"));
            Method stop = accessible(recorder.getDeclaredMethod("stopMediaProjection"));

            api.hook(set).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(MultiDisplayRecordingHook::setRecordingSession);
            api.hook(clear).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(MultiDisplayRecordingHook::clearRecordingSession);
            api.hook(stop).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(MultiDisplayRecordingHook::stopOwningProjection);
            log(Log.INFO, "per-display recording hooks installed");
            return true;
        } catch (Throwable t) {
            log(Log.WARN, "per-display recording hooks unavailable: " + t);
            return false;
        }
    }

    private static Object setRecordingSession(XposedInterface.Chain chain) throws Throwable {
        if (!MultiSessionHook.isOperational()) return chain.proceed();
        Object[] args = chain.getArgs() == null ? null : chain.getArgs().toArray();
        if (args == null || args.length < 2) return chain.proceed();
        Object session = args[0];
        Object wm = args[1];
        Object controller = chain.getThisObject();
        if (wm == null || controller == null) return chain.proceed();
        if (session != null && !Boolean.TRUE.equals(sValidSession.invoke(null, session))) {
            return chain.proceed();
        }
        int displayId = session == null ? -1 : (Integer) sGetDisplayId.invoke(session);
        if (session != null && displayId < 0) return chain.proceed();
        Object lock = field(wm, "mGlobalLock");
        if (lock == null) return chain.proceed();
        synchronized (lock) {
            if (session == null) {
                Integer clearingId = CLEARING_DISPLAY.get();
                if (clearingId == null) {
                    Object current = field(controller, "mSession");
                    if (current != null) clearingId = (Integer) sGetDisplayId.invoke(current);
                }
                if (clearingId != null) clearDisplay(controller, clearingId,
                        CLEARING_DISPLAY.get() == null);
                return null;
            }
            try {
                Object root = field(wm, "mRoot");
                Object display = root == null ? null : sGetDisplayContent.invoke(root, displayId);
                if (display == null) {
                    log(Log.WARN, "recording display missing: displayId=" + displayId);
                    return null;
                }
                Recording previous = RECORDINGS.get(displayId);
                if (previous != null && previous.session != session) {
                    sPauseRecording.invoke(display);
                    sSetSession.invoke(display, new Object[] {null});
                }
                sSetSession.invoke(display, session);
                sUpdateRecording.invoke(display);
                RECORDINGS.put(displayId, new Recording(session, display));
                setCurrent(controller, session, display);
                return null;
            } catch (Throwable t) {
                log(Log.WARN, "recording session update failed: displayId=" + displayId
                        + " error=" + t);
                return null;
            }
        }
    }

    private static Object clearRecordingSession(XposedInterface.Chain chain) throws Throwable {
        Integer displayId = displayIdOf(chain.getThisObject());
        Integer previous = CLEARING_DISPLAY.get();
        if (displayId != null) CLEARING_DISPLAY.set(displayId);
        try {
            return chain.proceed();
        } finally {
            if (previous == null) CLEARING_DISPLAY.remove();
            else CLEARING_DISPLAY.set(previous);
        }
    }

    private static Object stopOwningProjection(XposedInterface.Chain chain) throws Throwable {
        if (!MultiSessionHook.isOperational()) return chain.proceed();
        Integer displayId = displayIdOf(chain.getThisObject());
        if (displayId == null) return chain.proceed();
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper != null && new Handler(mainLooper).post(() -> {
            if (!MultiSessionHook.stopProjectionForDisplay(displayId)) {
                log(Log.WARN, "recording owner missing: displayId=" + displayId);
            }
        })) {
            return null;
        }
        log(Log.WARN, "could not schedule recording owner stop: displayId=" + displayId);
        return null;
    }

    private static void clearDisplay(Object controller, int displayId, boolean pause) {
        Recording removed = RECORDINGS.remove(displayId);
        if (removed == null) return;
        if (pause) {
            try {
                sPauseRecording.invoke(removed.display);
                sSetSession.invoke(removed.display, new Object[] {null});
            } catch (Throwable t) {
                log(Log.WARN, "recording display cleanup failed: displayId=" + displayId
                        + " error=" + t);
            }
        }
        if (field(controller, "mSession") == removed.session) {
            Recording replacement = null;
            for (Recording candidate : RECORDINGS.values()) {
                replacement = candidate;
                break;
            }
            setCurrent(controller, replacement == null ? null : replacement.session,
                    replacement == null ? null : replacement.display);
        }
    }

    private static void setCurrent(Object controller, Object session, Object display) {
        setField(controller, "mSession", session);
        setField(controller, "mDisplayContent", display);
    }

    private static Integer displayIdOf(Object recorder) {
        Object id = field(field(recorder, "mDisplayContent"), "mDisplayId");
        return id instanceof Integer ? (Integer) id : null;
    }

    private static Method accessible(Method method) {
        method.setAccessible(true);
        return method;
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

    private static void setField(Object object, String name, Object value) {
        if (object == null) return;
        for (Class<?> c = object.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(object, value);
                return;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                log(Log.WARN, "controller field unavailable: " + name + " error=" + t);
                return;
            }
        }
    }

    private static void log(int level, String message) {
        try {
            if (sApi != null) sApi.log(level, TAG, message);
        } catch (Throwable ignored) {
        }
        Log.println(level, "MPFw", "[MultiDisplay] " + message);
    }

    private static final class Recording {
        final Object session;
        final Object display;

        Recording(Object session, Object display) {
            this.session = session;
            this.display = display;
        }
    }
}
