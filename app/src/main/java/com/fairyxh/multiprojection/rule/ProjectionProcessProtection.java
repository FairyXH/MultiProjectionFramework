package com.fairyxh.multiprojection.rule;

import android.app.AppOpsManager;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;

/** Protects rule-owned recording apps that currently hold PROJECT_MEDIA AppOps. */
public final class ProjectionProcessProtection {
    private static final String TAG = "MPFw-ProcessProtect";
    private static final int PROJECT_MEDIA_OP = 46;
    private static final int PROTECTED_ADJ = -900;
    private static final long REFRESH_MS = 5000L;
    private static volatile Set<Integer> protectedUids = Collections.emptySet();
    private static volatile Set<String> protectedPackages = Collections.emptySet();
    private static volatile long lastRefresh;
    private static volatile boolean installed;
    private static volatile Context systemContext;
    private static volatile XposedInterface hookApi;

    private ProjectionProcessProtection() {}

    public static synchronized void install(XposedInterface api, ClassLoader cl, Context context) {
        if (installed || api == null) return;
        hookApi = api;
        systemContext = context;
        try {
            Class<?> ams = Class.forName("com.android.server.am.ActivityManagerService", false, cl);
            Class<?> processList = Class.forName("com.android.server.am.ProcessList", false, cl);
            for (Method method : ams.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers()) || method.getReturnType() != Void.TYPE
                        || !("forceStopPackage".equals(method.getName())
                        || "forceStopPackageEvenWhenStopping".equals(method.getName()))) continue;
                Class<?>[] types = method.getParameterTypes();
                if (types.length < 2 || types[0] != String.class || types[1] != int.class) continue;
                method.setAccessible(true);
                api.hook(method)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object[] args = chain.getArgs().toArray();
                            String pkg = (String) args[0];
                            int userId = (Integer) args[1];
                            if (isProtected(pkg, userId)) {
                                log(Log.INFO, "blocked force-stop: pkg=" + pkg + " user=" + userId);
                                return null;
                            }
                            return chain.proceed();
                        });
            }
            Method writeLmkd = processList.getDeclaredMethod("writeLmkd", ByteBuffer.class, ByteBuffer.class);
            writeLmkd.setAccessible(true);
            api.hook(writeLmkd)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object[] args = chain.getArgs().toArray();
                        if (args.length > 0 && args[0] instanceof ByteBuffer) {
                            protectLmkdCommand((ByteBuffer) args[0]);
                        }
                        return chain.proceed();
                    });
            installed = true;
            Thread refreshThread = new Thread(() -> {
                while (true) {
                    Context current = systemContext;
                    if (current != null) refresh(current);
                    SystemClock.sleep(REFRESH_MS);
                }
            }, "MPFw-ProcessProtect");
            refreshThread.setDaemon(true);
            refreshThread.start();
            log(Log.INFO, "force-stop and lmkd hooks installed");
        } catch (Throwable t) {
            log(Log.ERROR, "hook install failed: " + t);
        }
    }

    public static void setContext(Context context) {
        if (context == null || systemContext != null) return;
        systemContext = context;
        refresh(context);
    }

    private static boolean isProtected(String pkg, int userId) {
        if (pkg == null || !protectedPackages.contains(pkg)) return false;
        if (userId < 0) return true;
        for (int uid : protectedUids) {
            if (uid / 100000 == userId) return true;
        }
        return false;
    }

    private static void protectLmkdCommand(ByteBuffer buf) {
        if (protectedUids.isEmpty() || buf.position() < 16) return;
        int command = buf.getInt(0);
        if (command == 1) {
            protectAdj(buf, 4, 8, 12);
        } else if (command == 11) {
            for (int offset = 4; offset + 16 <= buf.position(); offset += 16) {
                protectAdj(buf, offset, offset + 4, offset + 8);
            }
        }
    }

    private static void protectAdj(ByteBuffer buf, int pidOffset, int uidOffset, int adjOffset) {
        int pid = buf.getInt(pidOffset);
        int uid = buf.getInt(uidOffset);
        if (pid > 0 && protectedUids.contains(uid) && buf.getInt(adjOffset) > PROTECTED_ADJ) {
            buf.putInt(adjOffset, PROTECTED_ADJ);
        }
    }

    private static void refresh(Context context) {
        try {
            String json = RuleStore.readSystemRulesFile();
            List<RulesConfig.Rule> rules = RulesConfig.parse(json);
            Set<String> rulePackages = new HashSet<>();
            for (RulesConfig.Rule rule : rules) rulePackages.add(rule.appPkg);
            AppOpsManager appOps = context.getSystemService(AppOpsManager.class);
            Method getPackages = AppOpsManager.class.getMethod("getPackagesForOps", int[].class);
            Object result = getPackages.invoke(appOps, (Object) new int[]{PROJECT_MEDIA_OP});
            Set<Integer> uids = new HashSet<>();
            Set<String> packages = new HashSet<>();
            if (result instanceof List) {
                for (Object packageOps : (List<?>) result) {
                    String pkg = (String) packageOps.getClass().getMethod("getPackageName").invoke(packageOps);
                    if (!rulePackages.contains(pkg)) continue;
                    int uid = (Integer) packageOps.getClass().getMethod("getUid").invoke(packageOps);
                    Object entries = packageOps.getClass().getMethod("getOps").invoke(packageOps);
                    if (!(entries instanceof List)) continue;
                    for (Object entry : (List<?>) entries) {
                        int op = (Integer) entry.getClass().getMethod("getOp").invoke(entry);
                        int mode = (Integer) entry.getClass().getMethod("getMode").invoke(entry);
                        if (op == PROJECT_MEDIA_OP && mode == AppOpsManager.MODE_ALLOWED) {
                            uids.add(uid);
                            packages.add(pkg);
                            break;
                        }
                    }
                }
            }
            boolean changed = !packages.equals(protectedPackages);
            protectedUids = Collections.unmodifiableSet(uids);
            protectedPackages = Collections.unmodifiableSet(packages);
            if (lastRefresh == 0 || changed) {
                log(Log.INFO, "authorized rule packages protected: " + packages.size());
            }
            lastRefresh = SystemClock.uptimeMillis();
        } catch (Throwable t) {
            log(Log.WARN, "refresh failed: " + t);
        }
    }

    private static void log(int level, String message) {
        try {
            XposedInterface api = hookApi;
            if (api != null) api.log(level, TAG, message);
        } catch (Throwable ignored) { }
        Log.println(level, TAG, message);
    }
}
