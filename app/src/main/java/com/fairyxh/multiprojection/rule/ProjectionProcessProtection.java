package com.fairyxh.multiprojection.rule;

import android.app.AppOpsManager;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;

/** Protects authorized rule apps only while their projection is active. */
public final class ProjectionProcessProtection {
    private static final String TAG = "MPFw-ProcessProtect";
    private static final int PROJECT_MEDIA_OP = 46;
    private static final int PROTECTED_ADJ = -900;
    private static final long REFRESH_MS = 5000L;
    private static volatile Set<Integer> protectedUids = Collections.emptySet();
    private static volatile Set<String> protectedPackages = Collections.emptySet();
    private static final Map<Object, Capture> activeProjections = new WeakHashMap<>();
    private static final Map<Integer, RequestedAdj> adjustedPids = new HashMap<>();
    private static volatile Set<Integer> activeUids = Collections.emptySet();
    private static volatile Set<String> activePackages = Collections.emptySet();
    private static volatile long lastRefresh;
    private static volatile boolean installed;
    private static volatile Context systemContext;
    private static volatile XposedInterface hookApi;
    private static volatile Class<?> processListClass;

    private static final class Capture {
        final String pkg;
        final int uid;

        Capture(String pkg, int uid) {
            this.pkg = pkg;
            this.uid = uid;
        }
    }

    private static final class RequestedAdj {
        final int uid;
        final int adj;

        RequestedAdj(int uid, int adj) {
            this.uid = uid;
            this.adj = adj;
        }
    }

    private ProjectionProcessProtection() {}

    public static synchronized void install(XposedInterface api, ClassLoader cl, Context context) {
        if (installed || api == null) return;
        hookApi = api;
        systemContext = context;
        try {
            Class<?> ams = Class.forName("com.android.server.am.ActivityManagerService", false, cl);
            Class<?> processList = Class.forName("com.android.server.am.ProcessList", false, cl);
            processListClass = processList;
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

    public static void onProjectionCreated(Object projection, String pkg, int uid) {
        if (projection == null || pkg == null || uid < 0) return;
        Context context = systemContext;
        if (context != null) refresh(context);
        if (!protectedPackages.contains(pkg) || !protectedUids.contains(uid)) return;
        synchronized (activeProjections) {
            activeProjections.put(projection, new Capture(pkg, uid));
            rebuildActiveSets();
        }
        log(Log.INFO, "projection protection started: pkg=" + pkg + " uid=" + uid);
    }

    public static void onProjectionStopped(Object projection) {
        Capture removed;
        Set<Integer> noLongerActive = new HashSet<>();
        synchronized (activeProjections) {
            Set<Integer> before = activeUids;
            removed = activeProjections.remove(projection);
            if (removed == null) return;
            rebuildActiveSets();
            noLongerActive.addAll(before);
            noLongerActive.removeAll(activeUids);
        }
        restoreAdj(noLongerActive);
        log(Log.INFO, "projection protection stopped: pkg=" + removed.pkg + " uid=" + removed.uid);
    }

    private static void rebuildActiveSets() {
        Set<Integer> uids = new HashSet<>();
        Set<String> packages = new HashSet<>();
        for (Capture capture : activeProjections.values()) {
            uids.add(capture.uid);
            packages.add(capture.pkg);
        }
        activeUids = Collections.unmodifiableSet(uids);
        activePackages = Collections.unmodifiableSet(packages);
    }

    private static boolean isProtected(String pkg, int userId) {
        if (pkg == null || !protectedPackages.contains(pkg) || !activePackages.contains(pkg)) return false;
        if (userId < 0) return true;
        for (int uid : protectedUids) {
            if (uid / 100000 == userId && activeUids.contains(uid)) return true;
        }
        return false;
    }

    private static void protectLmkdCommand(ByteBuffer buf) {
        if (activeUids.isEmpty() || buf.position() < 16) return;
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
        if (pid > 0 && protectedUids.contains(uid) && activeUids.contains(uid)
                && buf.getInt(adjOffset) > PROTECTED_ADJ) {
            synchronized (adjustedPids) {
                adjustedPids.put(pid, new RequestedAdj(uid, buf.getInt(adjOffset)));
            }
            buf.putInt(adjOffset, PROTECTED_ADJ);
        }
    }

    private static void restoreAdj(Set<Integer> uids) {
        if (uids.isEmpty()) return;
        Map<Integer, RequestedAdj> restore = new HashMap<>();
        synchronized (adjustedPids) {
            adjustedPids.entrySet().removeIf(entry -> {
                if (!uids.contains(entry.getValue().uid)) return false;
                restore.put(entry.getKey(), entry.getValue());
                return true;
            });
        }
        for (Map.Entry<Integer, RequestedAdj> entry : restore.entrySet()) {
            int pid = entry.getKey();
            RequestedAdj requested = entry.getValue();
            try {
                if (android.system.Os.stat("/proc/" + pid).st_uid != requested.uid) continue;
                Class<?> processList = processListClass;
                if (processList == null) continue;
                Method setOomAdj = processList.getDeclaredMethod("setOomAdj", int.class, int.class, int.class);
                setOomAdj.setAccessible(true);
                setOomAdj.invoke(null, pid, requested.uid, requested.adj);
            } catch (Throwable t) {
                log(Log.WARN, "restore oom adj failed: pid=" + pid + " #" + t);
            }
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
