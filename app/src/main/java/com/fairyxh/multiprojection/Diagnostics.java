package com.fairyxh.multiprojection;

import android.content.Context;
import android.os.IBinder;
import android.os.SystemClock;
import android.os.UserHandle;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

import io.github.libxposed.api.XposedInterface;

/**
 * 阶段 5：只读诊断 Hook。
 *
 * <p>仅在 system_server（packageName=android）进程生效。Hook {@code MediaProjectionManagerService}
 * 关键方法的入口/出口，仅记录有限频率的日志，<b>不修改任何系统行为</b>（ExceptionMode.PROTECTIVE）。</p>
 *
 * <p>脱敏约定：不打印 Binder Token，只打印 uid/packageName 等非敏感信息。</p>
 */
public final class Diagnostics {
    private static final String SERVER_CLASS = "com.android.server.media.projection.MediaProjectionManagerService";
    private static final String PROJECTION_INNER = "com.android.server.media.projection.MediaProjectionManagerService$MediaProjection";
    private static final int MAX_ATTEMPTS = 6;
    private static final long RETRY_MS = 1500L;
    private static volatile boolean installed;
    private static final AtomicLong EVENT_ID = new AtomicLong();
    private static final AtomicLong LAST_NOISY_LOG_MS = new AtomicLong();
    private static volatile XposedInterface sApi;
    private static volatile ClassLoader sClassLoader;

    private Diagnostics() {}

    /** 由 Bootstrap 调用；后台线程安装，避免阻塞进程启动。 */
    public static void install(final XposedInterface api, final Context context) {
        if (api == null || context == null) return;
        if (installed) return;
        installed = true;
        sApi = api;
        final String pkg = context.getPackageName();
        if (!"android".equals(pkg)) {
            logI("skip server diag in process " + pkg);
            return;
        }
        startInstallThread(api);
    }

    /** system_server 专用安装入口（由 Bootstrap.startForSystemServer 调用，无 Context）。 */
    public static void installForSystemServer(final XposedInterface api, final ClassLoader classLoader) {
        if (api == null) return;
        if (installed) return;
        installed = true;
        sApi = api;
        sClassLoader = classLoader;
        logI("installForSystemServer called, spawning install thread");
        startInstallThread(api);
    }

    private static void startInstallThread(final XposedInterface api) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                logI("diag thread started");
                tryInstall(api, MAX_ATTEMPTS);
            }
        }, "MPFw-Diag");
        t.setDaemon(true);
        t.start();
    }

    private static void tryInstall(final XposedInterface api, int attemptsRemaining) {
        try {
            Class<?> cls = findServerClass();
            if (cls == null) {
                logW("class not found: " + SERVER_CLASS + " (attempts left=" + attemptsRemaining + ")");
                if (attemptsRemaining > 1) {
                    try {
                        Thread.sleep(RETRY_MS);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    tryInstall(api, attemptsRemaining - 1);
                }
                return;
            }
            logI("found class " + SERVER_CLASS + ", installing hooks");
            installHooks(api, cls);
            logI("server diagnostics installed");
        } catch (Throwable t) {
            logE("install failed", t);
        }
    }

    private static Class<?> findServerClass() {
        // 优先使用 system_server 的 boot classloader（SystemServerStartingParam.getClassLoader()），
        // 它才能加载 MediaProjectionManagerService 等服务端内部类；否则退回默认加载器。
        try {
            if (sClassLoader != null) {
                return Class.forName(SERVER_CLASS, false, sClassLoader);
            }
        } catch (Throwable t) {
            logW("load via system classloader failed: " + t);
        }
        try {
            return Class.forName(SERVER_CLASS);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void installHooks(XposedInterface api, Class<?> cls) throws Throwable {
        ClassLoader cl = cls.getClassLoader();
        Class<?> mpClass = Class.forName(PROJECTION_INNER, false, cl);
        Class<?> crsClass = Class.forName("android.view.ContentRecordingSession", false, cl);

        hookEntryExit(api, cls.getDeclaredMethod("startProjectionLocked", mpClass),
                "startProjectionLocked", "proj");
        hookEntryExit(api, cls.getDeclaredMethod("stopProjectionLocked", mpClass),
                "stopProjectionLocked", "proj");
        hookEntryExit(api, cls.getDeclaredMethod("isCurrentProjection", IBinder.class),
                "isCurrentProjection", null);
        hookEntryExit(api, cls.getDeclaredMethod("setContentRecordingSession", crsClass),
                "setContentRecordingSession", "session");
        hookEntryExit(api, cls.getDeclaredMethod("getProjectionInternal", int.class, String.class),
                "getProjectionInternal", "uid,pkg");
        hookEntryExit(api, cls.getDeclaredMethod("createProjectionInternal",
                        int.class, String.class, int.class, boolean.class, UserHandle.class),
                "createProjectionInternal", "uid,pkg,type");
        hookEntryExit(api, cls.getDeclaredMethod("handleForegroundServicesChanged",
                        int.class, int.class, int.class),
                "handleForegroundServicesChanged", "pid,uid,types");
        hookEntryExit(api, mpClass.getDeclaredMethod("start", Class.forName(
                        "android.media.projection.IMediaProjectionCallback", false, cl)),
                "projection.start", null);
        hookEntryExit(api, mpClass.getDeclaredMethod("stop"), "projection.stop", null);
        try {
            hookEntryExit(api, mpClass.getDeclaredMethod("notifyVirtualDisplayCreated", int.class),
                    "projection.virtualDisplay", "displayId");
        } catch (NoSuchMethodException e) {
            logW("optional projection.virtualDisplay hook unavailable: " + e);
        }
    }

    /**
     * 包装入口/出口日志。interceptor 直接使用 lambda（与模板 ModuleEntry 同款模式，避免显式
     * 引用可能不存在的内部类型）。使用 Object 数组反射读取参数。
     */
    private static void hookEntryExit(final XposedInterface api, final Method method,
                                      final String name, final String argDesc) {
        try {
            method.setAccessible(true);
            api.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object thiz = chain.getThisObject();
                        Object[] args = null;
                        try {
                            args = chain.getArgs() == null ? null : chain.getArgs().toArray();
                        } catch (Throwable ignored) {
                        }
                        boolean noisy = "isCurrentProjection".equals(name)
                                || "handleForegroundServicesChanged".equals(name);
                        boolean sampled = !noisy || shouldLogNoisy();
                        long id = EVENT_ID.incrementAndGet();
                        long started = SystemClock.elapsedRealtimeNanos();
                        String detail = describe(thiz, args, argDesc);
                        if (sampled) logI("event=" + id + " phase=enter op=" + name + " " + detail);
                        Object result;
                        try {
                            result = chain.proceed();
                        } catch (Throwable t) {
                            logW("event=" + id + " phase=error op=" + name + " " + detail
                                    + " exception=" + t.getClass().getName() + " message=" + t.getMessage());
                            throw t;
                        }
                        if (sampled) logI("event=" + id + " phase=exit op=" + name
                                + " elapsedUs=" + (SystemClock.elapsedRealtimeNanos() - started) / 1000L
                                + " result=" + resultInfo(result)
                                + " state=" + projectionState(thiz, args));
                        return result;
                    });
        } catch (Throwable t) {
            logW("hook " + name + " failed: " + t.getMessage());
        }
    }

    private static boolean shouldLogNoisy() {
        long now = SystemClock.elapsedRealtime();
        long previous = LAST_NOISY_LOG_MS.get();
        return now - previous >= 5000L && LAST_NOISY_LOG_MS.compareAndSet(previous, now);
    }

    private static String resultInfo(Object result) {
        if (result == null) return "void";
        if (result instanceof Boolean || result instanceof Number) return String.valueOf(result);
        return result.getClass().getSimpleName();
    }

    private static String projectionState(Object thiz, Object[] args) {
        Object projection = thiz != null && thiz.getClass().getName().endsWith("$MediaProjection")
                ? thiz : args != null && args.length > 0
                && args[0] != null && args[0].getClass().getName().endsWith("$MediaProjection")
                ? args[0] : null;
        if (projection == null) return "none";
        return projectionInfo(projection) + " tokenLive=" + (field(projection, "mToken") != null)
                + " vdId=" + field(projection, "mVirtualDisplayId")
                + " session=" + sessionInfo(field(projection, "mSession"));
    }

    private static Object field(Object object, String name) {
        if (object == null) return null;
        for (Class<?> c = object.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(object);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    // ---- LSPosed log() API 为主，android.util.Log 兜底（system_server 中 util.Log 可能不可见） ----

    private static void logI(String msg) {
        try {
            XposedInterface api = sApi;
            if (api != null) api.log(Log.INFO, TemplateConfig.LOG_TAG, "[Diag] " + msg);
        } catch (Throwable ignored) {
        }
        Log.i(TemplateConfig.LOG_TAG, "[Diag] " + msg);
    }

    private static void logW(String msg) {
        try {
            XposedInterface api = sApi;
            if (api != null) api.log(Log.WARN, TemplateConfig.LOG_TAG, "[Diag] " + msg);
        } catch (Throwable ignored) {
        }
        Log.w(TemplateConfig.LOG_TAG, "[Diag] " + msg);
    }

    private static void logE(String msg, Throwable t) {
        try {
            XposedInterface api = sApi;
            if (api != null) api.log(Log.ERROR, TemplateConfig.LOG_TAG, "[Diag] " + msg + (t != null ? " #" + t : ""));
        } catch (Throwable ignored) {
        }
        Log.e(TemplateConfig.LOG_TAG, "[Diag] " + msg, t);
    }

    private static String describe(Object thiz, Object[] args, String argDesc) {
        if (argDesc == null || args == null) return "";
        StringBuilder sb = new StringBuilder();
        String[] keys = argDesc.split(",");
        for (int i = 0; i < keys.length && i < args.length; i++) {
            if (i > 0) sb.append(' ');
            Object a = args[i];
            String key = keys[i];
            if ("proj".equals(key)) sb.append(projectionInfo(a));
            else if ("session".equals(key)) sb.append(sessionInfo(a));
            else if ("uid".equals(key)) sb.append("uid=").append(a);
            else if ("pkg".equals(key)) sb.append("pkg=").append(a);
            else if ("type".equals(key)) sb.append("type=").append(a);
            else if ("pid".equals(key)) sb.append("pid=").append(a);
            else if ("types".equals(key)) sb.append("types=").append(a);
            else if ("displayId".equals(key)) sb.append("displayId=").append(a);
        }
        if (thiz != null && thiz.getClass().getName().endsWith("$MediaProjection")) {
            sb.append(' ').append(projectionInfo(thiz));
        }
        if (thiz != null) {
            sb.append(" svc=").append(thiz.getClass().getSimpleName());
        }
        return sb.toString();
    }

    /** 从 MediaProjection 实例反射读取脱敏信息（uid/packageName）。 */
    private static String projectionInfo(Object proj) {
        if (proj == null) return "proj=null";
        try {
            return "proj(id=" + Integer.toHexString(System.identityHashCode(proj))
                    + " uid=" + field(proj, "uid") + " pkg=" + field(proj, "packageName") + ")";
        } catch (Throwable t) {
            return "proj=(" + proj.getClass().getSimpleName() + ")";
        }
    }

    /** 从 ContentRecordingSession 反射读取录制目标摘要。 */
    private static String sessionInfo(Object session) {
        if (session == null) return "session=null";
        try {
            Method getContent = session.getClass().getMethod("getContentToRecord");
            Method getTarget = session.getClass().getMethod("getTargetUid");
            return "session(content=" + getContent.invoke(session) + " targetUid=" + getTarget.invoke(session) + ")";
        } catch (Throwable t) {
            return "session=(" + session.getClass().getSimpleName() + ")";
        }
    }
}
