package com.fairyxh.multiprojection.rule;

import android.os.IBinder;
import android.os.UserHandle;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import io.github.libxposed.api.XposedInterface;

/**
 * 阶段 6b：自动授权 Hook（system_server 侧）。
 *
 * <p>核心机制（已反编译确认）：SystemUI 的 {@code MediaProjectionPermissionActivity.onCreate()}
 * 中，当 {@code MediaProjectionServiceHelper.hasProjectionPermission(uid, pkg)} 返回 true 时，
 * 直接走 {@code createOrReuseProjection + setResult(-1) + finish()} —— <b>完全不弹窗</b>。
 * 该 Binder 调用的服务端实现是 {@code MediaProjectionManagerService$BinderService
 * .hasProjectionPermission(uid, pkg)}，仅检查 CAPTURE_VIDEO_OUTPUT 权限 + AppOps(OP_PROJECT_MEDIA)。
 * 正常第三方 App 该权限必然为 false → 进入弹窗。Hook 它命中规则时返回 true，即可让规则内 App
 * 自动授权、跳过弹窗。</p>
 *
 * <p>单应用模式（可选）：在 {@code createProjectionInternal} 创建 projection 后，若规则为
 * 单应用，通过 ActivityTaskManager 查询目标包前台 task，取 task 的 WindowContainerToken（binder
 * 即 WindowContainer.RemoteToken），构造 {@code ContentRecordingSession.createTaskSession(token,
 * taskId)} 反射写入 projection 的 mSession 字段；App 建 VirtualDisplay 后系统自动
 * {@code notifyVirtualDisplayCreated} → 自动把该 session 推给 WMS → 只录制目标 task。</p>
 *
 * <p><b>行为边界</b>：本 Hook 只对“规则内 App”生效——规则命中才返回 true（免弹窗）、才补
 * AppOps 授权、才注入录制会话；规则外 App 完全走原生弹窗流程，不做任何自动授权/注入。
 * 规则由模块 App 配置页写入 App 私有目录，保存/启动时经 su(root) 同步到
 * /data/system/mpfw/rules.json（system_server 直读，实时生效，无需重启），
 * RuleStore 每次实时读取；副本缺失时回退 ContentProvider。</p>
 *
 * <p>安全设计：任何异常都 PROTECTIVE 放行原逻辑（返回原始结果 → 走正常弹窗/原生路径）。</p>
 */
public final class AutoGrantHook {
    private static final String TAG = "MPFw-AutoGrant";
    private static final String SERVER_CLASS = "com.android.server.media.projection.MediaProjectionManagerService";
    private static final String BINDER_SERVICE = "com.android.server.media.projection.MediaProjectionManagerService$BinderService";
    private static final String PROJECTION_INNER = "com.android.server.media.projection.MediaProjectionManagerService$MediaProjection";
    private static final int MAX_ATTEMPTS = 6;
    private static final long RETRY_MS = 1500L;
    private static volatile boolean installed;
    private static volatile XposedInterface sApi;
    private static volatile ClassLoader sClassLoader;
    private static volatile android.content.Context sContext;
    /** 已确认可用的 Context（首次成功解析后缓存，避免反复反射）。 */
    private static volatile android.content.Context sResolvedContext;
    /** 已注入 task 会话的投影（弱引用），consent 最终化时据此保留单应用范围。 */
    private static final java.util.Map<Object, Object> sInjectedTaskSessions =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Object>());
    /** 后台录制目标临时置前的投影与原前台任务。 */
    private static final java.util.Map<Object, ReturnTarget> sRaisedTasks =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, ReturnTarget>());
    private static final class ReturnTarget {
        final int captureTaskId;
        final int previousTaskId;
        final boolean previousIsHome;
        final boolean autoReturn;
        final int returnDelayMs;

        ReturnTarget(int captureTaskId, int previousTaskId, boolean previousIsHome,
                boolean autoReturn, int returnDelayMs) {
            this.captureTaskId = captureTaskId;
            this.previousTaskId = previousTaskId;
            this.previousIsHome = previousIsHome;
            this.autoReturn = autoReturn;
            this.returnDelayMs = returnDelayMs;
        }
    }
    /** 最近一次自动授权的投影（串行使用，consent 晚到回调时定位用）。 */
    private static volatile Object sLastAutoGrantProjection;

    private AutoGrantHook() {}

    /** system_server 专用安装入口（由 Bootstrap.startForSystemServer 调用）。 */
    public static void install(XposedInterface api, ClassLoader classLoader, android.content.Context context) {
        if (api == null) return;
        if (installed) return;
        installed = true;
        sApi = api;
        sClassLoader = classLoader;
        sContext = context;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                tryInstall(MAX_ATTEMPTS);
            }
        }, "MPFw-AutoGrant");
        t.setDaemon(true);
        t.start();
    }

    private static void tryInstall(int attemptsRemaining) {
        try {
            Class<?> cls = findServerClass();
            if (cls == null) {
                logW("class not found: " + SERVER_CLASS + " (attempts left=" + attemptsRemaining + ")");
                if (attemptsRemaining > 1) {
                    Thread.sleep(RETRY_MS);
                    tryInstall(attemptsRemaining - 1);
                }
                return;
            }
            installHooks(cls);
            logI("AutoGrantHook installed");
        } catch (Throwable t) {
            logE("install failed", t);
        }
    }

    private static Class<?> findServerClass() {
        try {
            if (sClassLoader != null) {
                return Class.forName(SERVER_CLASS, false, sClassLoader);
            }
        } catch (Throwable ignored) {
        }
        try {
            return Class.forName(SERVER_CLASS);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void installHooks(Class<?> serverCls) throws Throwable {
        ClassLoader cl = serverCls.getClassLoader();
        Class<?> binderService = Class.forName(BINDER_SERVICE, false, cl);
        Class<?> projection = Class.forName(PROJECTION_INNER, false, cl);
        Class<?> crs = Class.forName("android.view.ContentRecordingSession", false, cl);

    // 1. hasProjectionPermission(uid, pkg) -> true（命中规则时）=> 自动授权不弹窗
            final Method hasPerm = binderService.getDeclaredMethod("hasProjectionPermission", int.class, String.class);
            hasPerm.setAccessible(true);
            sApi.hook(hasPerm)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            Object[] args = chain.getArgs() == null ? null : chain.getArgs().toArray();
                            int uid = args != null && args.length > 0 && args[0] instanceof Integer
                                    ? (Integer) args[0] : -1;
                            String pkg = args != null && args.length > 1 ? String.valueOf(args[1]) : null;
                            android.content.Context ctx = resolveContext(chain);
                            RulesConfig.Rule rule = ctx == null ? null : RuleStore.findRule(ctx, pkg);
                            if (rule != null) {
                                // 目标丢失时仍走规则路径，由 createProjectionInternal 立即停投影；
                                // 回退原生授权窗可能让申请方改录自身或整屏。
                                logI("auto-grant hit: uid=" + uid + " pkg=" + pkg
                                        + " mode=" + modeName(rule.mode) + " ctx=" + (ctx != null));
                                return Boolean.TRUE;
                            }
                            logThrottled("hasProjectionPermission check: uid=" + uid + " pkg=" + pkg
                                    + " ctx=" + (ctx != null) + " rule=" + (rule != null));
                            return result;
                        } catch (Throwable t) {
                            logW("hasProjectionPermission handler failed: " + t);
                            return result;
                        }
                    });

            // 2. createProjectionInternal 返回后：规则命中则持久化授权 + 预置 ContentRecordingSession
            //    （整屏 createDisplaySession / 单应用 createTaskSession）
            final Method create = serverCls.getDeclaredMethod("createProjectionInternal",
                    int.class, String.class, int.class, boolean.class, UserHandle.class);
            create.setAccessible(true);
            sApi.hook(create)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            Object[] args = chain.getArgs() == null ? null : chain.getArgs().toArray();
                            int uid = args != null && args.length > 0 && args[0] instanceof Integer
                                    ? (Integer) args[0] : -1;
                            String pkg = args != null && args.length > 1 ? String.valueOf(args[1]) : null;
                            android.content.Context ctx = resolveContext(chain);
                            RulesConfig.Rule rule = ctx == null ? null : RuleStore.findRule(ctx, pkg);
                            if (result != null && rule != null) {
                                if (!isRuleReady(rule)) {
                    // 竞态保护：授权瞬间单应用目标任务已不存在 -> 立即停掉投影，
                                    // 禁止 mSession 为 null 时落成整屏录制，并明确提示用户。
                                    logW("single-app target lost after grant, stop projection to avoid "
                                            + "global leak: pkg=" + pkg);
                                    try {
                                        result.getClass().getDeclaredMethod("stop").invoke(result);
                                    } catch (Throwable t) {
                                        logW("stop projection fallback failed: " + t);
                                    }
                                    showToast(ctx, "单应用录制目标不可用，本次已取消自动授权，请重新发起");
                                    return result;
                                }
                            sLastAutoGrantProjection = result;
                                // 规则内 App 才补 AppOps 持久化（等效整屏弹窗授权语义），
                                // 保证 hasProjectionPermission 后续免弹窗直达。
                                boolean authorized = grantProjectMediaAppOp(chain, ctx, uid, pkg);
                                if (authorized) {
                                    ProjectionProcessProtection.onProjectionCreated(result, pkg, uid);
                                }
                                // 为命中规则投影预置 ContentRecordingSession：
                                // 整屏 -> createDisplaySession(0)；单应用 -> createTaskSession(targetPkg)
                                // 免弹窗分支创建的投影 mSession 为 null，VD 创建会失败 -> 规则内 App 重试
                                injectContentSession(result, projection, crs, rule);
                            }
                            return result;
                        } catch (Throwable t) {
                            logW("createProjectionInternal handler failed: " + t);
                            return result;
                        }
                    });

        // 3. getProjectionInternal：不再 hook、不再缓存兜底。
        //    【重要】此前诊断版加了"缓存兜底"，导致 SystemUI createOrReuseProjection
        //    在 consent_required=true 时 getProjection 复用到旧投影（已 start / 已建 VD），
        //    isValid() 失败 -> SecurityException -> 规则内 App 反复重试 -> 状态栏闪烁。
        //    恢复原生语义：getProjection 始终返回 null（无 waitingForConsent 投影）,
        //    每次都 createProjection 新建，等价于正常弹窗路径。

        // 4. MediaProjection.start/stop 轻量诊断：记录规则内 App 投影生命周期
        try {
            final Method mpStart = projection.getDeclaredMethod("start", Class.forName("android.media.projection.IMediaProjectionCallback", false, cl));
            mpStart.setAccessible(true);
            sApi.hook(mpStart)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result;
                        try {
                            result = chain.proceed();
                            logI("projection.start OK: pkg=" + pkgOfProjection(chain.getThisObject()));
                            try {
                                if (!prepareBackgroundTask(chain.getThisObject())) {
                                    chain.getThisObject().getClass().getDeclaredMethod("stop")
                                            .invoke(chain.getThisObject());
                                }
                            } catch (Throwable prepError) {
                                logW("prepare capture task failed: " + prepError);
                            }
                        } catch (Throwable t) {
                            logW("projection.start EX: pkg=" + pkgOfProjection(chain.getThisObject()) + " #" + t);
                            throw t;
                        }
                        return result;
                    });
        } catch (Throwable t) {
            logW("hook MediaProjection.start failed: " + t);
        }
        try {
            final Method mpStop = projection.getDeclaredMethod("stop");
            mpStop.setAccessible(true);
            sApi.hook(mpStop)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object thiz = chain.getThisObject();
                        try {
                            // 读 mVirtualDisplayId 与 mCountStarts，判断 stop 时投影状态
                            java.lang.reflect.Field vdF = thiz.getClass().getDeclaredField("mVirtualDisplayId");
                            vdF.setAccessible(true);
                            int vdId = (Integer) vdF.get(thiz);
                            java.lang.reflect.Field csF = thiz.getClass().getDeclaredField("mCountStarts");
                            csF.setAccessible(true);
                            int countStarts = (Integer) csF.get(thiz);
                            logI("projection.stop: pkg=" + pkgOfProjection(thiz)
                                    + " vdId=" + vdId + " countStarts=" + countStarts);
                        } catch (Throwable t) {
                            logI("projection.stop: pkg=" + pkgOfProjection(thiz) + " (state read fail: " + t + ")");
                        }
                        try {
                            return chain.proceed();
                        } finally {
                            TaskFrameHeartbeat.stop(thiz);
                            ProjectionProcessProtection.onProjectionStopped(thiz);
                            ReturnTarget returnTarget = sRaisedTasks.remove(thiz);
                            if (returnTarget != null && returnTarget.autoReturn) {
                                restoreOriginalTaskIfCaptureStillFront(returnTarget);
                            }
                        }
                    });
        } catch (Throwable t) {
            logW("hook MediaProjection.stop failed: " + t);
        }

        try {
            final Method virtualDisplayCreated = projection.getDeclaredMethod("notifyVirtualDisplayCreated", int.class);
            virtualDisplayCreated.setAccessible(true);
            sApi.hook(virtualDisplayCreated)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        Object thiz = chain.getThisObject();
                        Object session = sInjectedTaskSessions.get(thiz);
                        String pkg = pkgOfProjection(thiz);
                        android.content.Context ctx = sResolvedContext != null ? sResolvedContext : sContext;
                        RulesConfig.Rule rule = ctx == null ? null : RuleStore.findRule(ctx, pkg);
                        if (session != null && rule != null
                                && rule.mode != RulesConfig.MODE_FULL_SCREEN) {
                            if (rule.mode == RulesConfig.MODE_SINGLE_TARGET) {
                                Object[] args = chain.getArgs() == null ? null : chain.getArgs().toArray();
                                if (args != null && args.length > 0 && args[0] instanceof Integer) {
                                    TaskFrameHeartbeat.start(thiz, (Integer) args[0]);
                                }
                            }
                            String targetPkg = RulesConfig.effectiveTargetPkg(rule);
                            Object task = findTask(targetPkg, false);
                            Boolean visible = task == null ? null : taskVisible(task);
                            logI("capture task visibility: pkg=" + pkg + " target=" + targetPkg + " taskId="
                                    + (task == null ? -1 : taskId(task)) + " visible=" + visible);
                            if (!Boolean.TRUE.equals(visible) && !sRaisedTasks.containsKey(thiz)
                                    && !prepareBackgroundTask(thiz)) {
                                logW("cancelled unavailable capture task: pkg=" + pkg
                                        + " target=" + targetPkg);
                                thiz.getClass().getDeclaredMethod("stop").invoke(thiz);
                            }
                            ReturnTarget returnTarget = sRaisedTasks.get(thiz);
                            if (returnTarget != null && returnTarget.autoReturn) {
                                new android.os.Handler(android.os.Looper.getMainLooper())
                                        .postDelayed(() -> {
                                            if (sRaisedTasks.remove(thiz, returnTarget)) {
                                                restoreOriginalTaskIfCaptureStillFront(returnTarget);
                                            }
                                        }, returnTarget.returnDelayMs);
                            }
                        }
                        return result;
                    });
        } catch (Throwable t) {
            logW("hook notifyVirtualDisplayCreated failed: " + t);
        }

        // 5. 保留单应用 task 会话：ColorOS 的 setReviewedConsentSessionLocked 是 1 参版本
        //    （参数只有 ContentRecordingSession），免弹窗 consent 最终化会把会话改成整屏。
        //    拦截它和 setContentRecordingSession，把入参换回我们注入的 task 会话。
        Method reviewed1 = null;
        for (Method m : serverCls.getDeclaredMethods()) {
            if ("setReviewedConsentSessionLocked".equals(m.getName()) && m.getParameterCount() == 1
                    && "android.view.ContentRecordingSession".equals(m.getParameterTypes()[0].getName())) {
                reviewed1 = m;
                break;
            }
        }
        if (reviewed1 != null) {
            reviewed1.setAccessible(true);
            sApi.hook(reviewed1)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> interceptConsentSession(chain, "reviewed"));
            logI("consent-preserve hook installed (reviewed, 1-arg): " + reviewed1);
        }
        Method setCrs = null;
        for (Method m : serverCls.getDeclaredMethods()) {
            if ("setContentRecordingSession".equals(m.getName()) && m.getParameterCount() == 1
                    && "android.view.ContentRecordingSession".equals(m.getParameterTypes()[0].getName())) {
                setCrs = m;
                break;
            }
        }
        if (setCrs != null) {
            setCrs.setAccessible(true);
            sApi.hook(setCrs)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> interceptConsentSession(chain, "session"));
            logI("consent-preserve hook installed (setContentRecordingSession): " + setCrs);
        }
        Method dispatchSessionSet = null;
        for (Method m : serverCls.getDeclaredMethods()) {
            if ("dispatchSessionSet".equals(m.getName()) && m.getParameterCount() == 2) {
                dispatchSessionSet = m;
                break;
            }
        }
        if (dispatchSessionSet != null) {
            dispatchSessionSet.setAccessible(true);
            sApi.hook(dispatchSessionSet)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            Object[] args = chain.getArgs() == null ? null : chain.getArgs().toArray();
                            logI("dispatchSessionSet: info=" + (args == null || args.length < 1 ? "?" : args[0])
                                    + " session=" + describeSession(args == null || args.length < 2 ? null : args[1]));
                        } catch (Throwable ignored) { }
                        return chain.proceed();
                    });
            logI("dispatchSessionSet hook installed");
        }

        if (reviewed1 == null && setCrs == null) {
            logW("no consent session hook available; candidates logged above");
        }
    }

    /** system_server 上下文弹 Toast（回调可能运行在无 Looper 的 Binder 线程）。 */
    private static void showToast(android.content.Context ctx, String msg) {
        try {
            if (ctx != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                    try {
                        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show();
                    } catch (Throwable t) {
                        logW("showToast failed: " + t);
                    }
                });
            }
        } catch (Throwable t) {
            logW("showToast failed: " + t);
        }
    }

    /** 在原方法把会话交给 WMS 前替换入参；事后只改 mSession 无法切换已启动的镜像。 */
    private static Object interceptConsentSession(XposedInterface.Chain chain, String tag) throws Throwable {
        try {
            Object[] args = chain.getArgs() == null ? null : chain.getArgs().toArray();
            Object proj = currentConsentProjection(chain.getThisObject());
            if (proj == null) proj = sLastAutoGrantProjection;
            Object ours = proj == null ? null : sInjectedTaskSessions.get(proj);
            if (ours == null) {
                // 兜底：扫描已注入的投影中 waitingForConsent 的那一个
                synchronized (sInjectedTaskSessions) {
                    for (java.util.Map.Entry<Object, Object> e : sInjectedTaskSessions.entrySet()) {
                        Object s = fieldFromChain(e.getKey(), "mSession");
                        if (s != null) {
                            try {
                                Object w = s.getClass().getMethod("isWaitingForConsent").invoke(s);
                                if (Boolean.TRUE.equals(w)) { proj = e.getKey(); ours = e.getValue(); break; }
                            } catch (Throwable ignored) { }
                        }
                    }
                }
            }
            logI("consent intercept " + tag + ": proj=" + (proj == null ? "null" : pkgOfProjection(proj))
                    + " ours=" + (ours != null) + " incoming="
                    + describeSession(args == null || args.length == 0 ? null : args[0]));
            if (ours != null && args != null && args.length > 0 && args[0] != ours) {
                if (!prepareBackgroundTask(proj)) {
                    try { proj.getClass().getDeclaredMethod("stop").invoke(proj); }
                    catch (Throwable t) { logW("stop rejected capture failed: " + t); }
                    return "session".equals(tag) ? false : null;
                }
                Object incoming = args[0];
                if (incoming != null) {
                    int displayId = (Integer) incoming.getClass().getMethod("getVirtualDisplayId").invoke(incoming);
                    ours.getClass().getMethod("setVirtualDisplayId", int.class).invoke(ours, displayId);
                    ours.getClass().getMethod("setWaitingForConsent", boolean.class).invoke(ours, false);
                }
                args[0] = ours;
                logI("consent intercept " + tag + ": replacing session before WMS call: "
                        + describeSession(ours));
                Object result = chain.proceed(args);
                reassertTaskSession(proj, ours, tag);
                return result;
            }
            Object res = chain.proceed();
            if (ours != null) reassertTaskSession(proj, ours, tag);
            return res;
        } catch (Throwable t) {
            logW("consent intercept " + tag + " failed: " + t);
            throw t;
        }
    }

    /** 先把后台任务置前，再让 WMS 建立录制源；VD 创建回调已经太晚。 */
    private static boolean prepareBackgroundTask(Object projection) throws Throwable {
        if (projection == null || sRaisedTasks.containsKey(projection)) return true;
        android.content.Context ctx = sResolvedContext != null ? sResolvedContext : sContext;
        String pkg = pkgOfProjection(projection);
        RulesConfig.Rule rule = ctx == null ? null : RuleStore.findRule(ctx, pkg);
        if (rule == null || rule.mode == RulesConfig.MODE_FULL_SCREEN) return true;
        String targetPkg = RulesConfig.effectiveTargetPkg(rule);
        Object task = findTask(targetPkg, false);
        Boolean visible = task == null ? null : taskVisible(task);
        logI("prepare capture task: pkg=" + pkg + " target=" + targetPkg + " taskId="
                + (task == null ? -1 : taskId(task)) + " visible=" + visible);
        if (task == null) {
            showToast(ctx, "录制目标任务不存在，本次单应用截图已取消");
            return false;
        }
        if (Boolean.TRUE.equals(visible) || (visible == null
                && findTask(targetPkg, true) != null)) return true;
        if (CaptureSettings.readForSystem() == CaptureSettings.CANCEL_CAPTURE) {
            showToast(ctx, "目标应用在后台，本次单应用截图已取消");
            return false;
        }
        int id = taskId(task);
        boolean autoReturn = rule.autoReturn == RulesConfig.AUTO_RETURN_ON
                || (rule.autoReturn == RulesConfig.AUTO_RETURN_INHERIT
                && CaptureSettings.readAutoReturnForSystem());
        int returnDelayMs = rule.autoReturnDelayMs >= 0 ? rule.autoReturnDelayMs
                : CaptureSettings.readAutoReturnDelayForSystem();
        ReturnTarget returnTarget = findReturnTarget(targetPkg, id, autoReturn, returnDelayMs);
        if (id < 0 || !moveTaskToFront(id)) {
            showToast(ctx, "无法切回目标应用，本次单应用截图已取消");
            return false;
        }
        if (!waitForTaskVisible(targetPkg, id, 1200L)) {
            logW("task did not become visible before recording: pkg=" + pkg
                    + " target=" + targetPkg + " taskId=" + id);
            showToast(ctx, "目标应用未及时显示，本次单应用截图已取消");
            return false;
        }
        sRaisedTasks.put(projection, returnTarget);
        logI("raised task before recording session: pkg=" + pkg + " target=" + targetPkg
                + " taskId=" + id
                + " previousTaskId=" + returnTarget.previousTaskId);
        return true;
    }

    private static boolean waitForTaskVisible(String pkg, int expectedTaskId, long timeoutMs) {
        long deadline = android.os.SystemClock.uptimeMillis() + timeoutMs;
        do {
            Object task = findTask(pkg, false);
            if (task != null && taskIdUnchecked(task) == expectedTaskId
                    && Boolean.TRUE.equals(taskVisible(task))) {
                android.os.SystemClock.sleep(80L);
                return true;
            }
            android.os.SystemClock.sleep(40L);
        } while (android.os.SystemClock.uptimeMillis() < deadline);
        return false;
    }

    private static int taskIdUnchecked(Object task) {
        try { return taskId(task); } catch (Throwable ignored) { return -1; }
    }

    /** consent 最终化后强制写回 task 会话，防止 ColorOS 方法内部再覆盖成整屏。 */
    private static void reassertTaskSession(Object proj, Object ours, String tag) {
        if (proj == null || ours == null) return;
        try {
            Object cur = fieldFromChain(proj, "mSession");
            if (cur == ours) return;
            logW("reassert " + tag + ": session changed " + describeSession(cur) + " -> " + describeSession(ours));
            java.lang.reflect.Field f = null;
            for (Class<?> c = proj.getClass(); c != null; c = c.getSuperclass()) {
                try { f = c.getDeclaredField("mSession"); break; } catch (NoSuchFieldException ignored) { }
            }
            if (f == null) return;
            f.setAccessible(true);
            f.set(proj, ours);
            try {
                ours.getClass().getMethod("setWaitingForConsent", boolean.class).invoke(ours, false);
            } catch (Throwable ignored) { }
            logI("reassert " + tag + ": done, mSession=" + describeSession(fieldFromChain(proj, "mSession")));
        } catch (Throwable t) {
            logW("reassert " + tag + " failed: " + t);
        }
    }

    /** 描述 ContentRecordingSession：contentType/targetUid。 */
    private static String describeSession(Object s) {
        if (s == null) return "null";
        try {
            Object ct = s.getClass().getMethod("getContentType").invoke(s);
            Object tu = null;
            try { tu = s.getClass().getMethod("getTargetUid").invoke(s); } catch (Throwable ignored) { }
            return "ct=" + ct + " uid=" + tu;
        } catch (Throwable t) {
            return s.toString();
        }
    }


    /** 从 MediaProjectionManagerService 实例取当前 consent 投影（mProjectionGrant.getProjection()）。 */
    private static Object currentConsentProjection(Object svc) {
        if (svc == null) return null;
        try {
            Object grant = fieldFromChain(svc, "mProjectionGrant");
            if (grant == null) return null;
            try {
                Method m = grant.getClass().getMethod("getProjection");
                return m.invoke(grant);
            } catch (NoSuchMethodException ignored) {
            }
            return fieldFromChain(grant, "mProjection");
        } catch (Throwable t) {
            return null;
        }
    }


    /** 从 MediaProjection 实例（内部类）读 public 字段 packageName。 */
    private static String pkgOfProjection(Object projection) {
        if (projection == null) return "?";
        try {
            java.lang.reflect.Field f = projection.getClass().getField("packageName");
            Object v = f.get(projection);
            return v == null ? "?" : v.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * 从 hook 回调的 this 对象解析 system_server Context。
     *
     * <p>优先取 sResolvedContext 缓存；否则从 BinderService 实例反射取外层
     * MediaProjectionManagerService（构造入参 mContext，或 SystemService.getContext()）。
     * 若仍为 null，退回 sContext（Bootstrap 传入，system_server 中可能为 null）。</p>
     *
     * <p>参数用 Object 而非 XposedInterface.HookCallback（后者不是公开类型，编译不过）。</p>
     */
    private static android.content.Context resolveContext(Object chainObj) {
        android.content.Context cached = sResolvedContext;
        if (cached != null) return cached;
        android.content.Context resolved = null;
        try {
            Object thiz = chainObj == null ? null
                    : chainObj.getClass().getMethod("getThisObject").invoke(chainObj);
            if (thiz != null) {
                // BinderService 是 MediaProjectionManagerService 的非静态内部类，字段 this$0 指向外层实例
                for (Class<?> c = thiz.getClass(); c != null; c = c.getSuperclass()) {
                    try {
                        java.lang.reflect.Field outer = c.getDeclaredField("this$0");
                        outer.setAccessible(true);
                        Object svc = outer.get(thiz);
                        if (svc != null) {
                            resolved = contextFromService(svc);
                            if (resolved != null) break;
                        }
                    } catch (NoSuchFieldException ignored) {
                        // 继续向上找
                    }
                }
            }
        } catch (Throwable t) {
            logW("resolveContext failed: " + t);
        }
        if (resolved == null) resolved = sContext;
        if (resolved != null) {
            sResolvedContext = resolved;
            ProjectionProcessProtection.setContext(resolved);
        }
        return resolved;
    }

    /** 从 MediaProjectionManagerService 实例获取 Context：优先 mContext 字段，退回 getContext()。 */
    private static android.content.Context contextFromService(Object svc) throws Throwable {
        try {
            java.lang.reflect.Field f = svc.getClass().getDeclaredField("mContext");
            f.setAccessible(true);
            Object v = f.get(svc);
            if (v instanceof android.content.Context) return (android.content.Context) v;
        } catch (NoSuchFieldException ignored) {
        }
        try {
            Method m = svc.getClass().getMethod("getContext");
            Object v = m.invoke(svc);
            if (v instanceof android.content.Context) return (android.content.Context) v;
        } catch (NoSuchMethodException ignored) {
        }
        return null;
    }

    /** 为命中规则投影预置 ContentRecordingSession（免弹窗分支创建的投影 mSession=null，VD 创建会失败）。
     *  整屏 -> createDisplaySession(0)；单应用-自定义 -> createTaskSession(目标 task)；
     *  单应用-自身 -> 有自身 task 则录自身；无 task -> 直接停投影，绝不整屏。 */
    private static void injectContentSession(Object projection, Class<?> projectionCls, Class<?> crsCls,
                                             RulesConfig.Rule rule) throws Throwable {
        if (rule.mode == RulesConfig.MODE_FULL_SCREEN) {
            injectContentSession(projection, projectionCls, crsCls, (String) null);
            return;
        }
        String target = RulesConfig.effectiveTargetPkg(rule);
        if (target != null && !target.isEmpty() && findTask(target, false) != null) {
            injectContentSession(projection, projectionCls, crsCls, target);
        } else {
            // 单应用规则但任务丢失/不可解析：禁止整屏兜底，立即停掉投影
            logW("single-app rule but no task, stop projection to avoid global: target=" + target);
            try {
                projection.getClass().getDeclaredMethod("stop").invoke(projection);
            } catch (Throwable t) {
                logW("stop projection failed: " + t);
            }
        }
    }

    /** 按目标包名注入 ContentRecordingSession；targetPkg 为 null/空 时注入整屏 display session。 */
    private static void injectContentSession(Object projection, Class<?> projectionCls, Class<?> crsCls,
                                             String targetPkg) throws Throwable {
        Object session;
        if (targetPkg == null || targetPkg.isEmpty()) {
            // RECORD_CONTENT_DISPLAY(0) + TARGET_UID_FULL_SCREEN(-1)，displayToRecord=0（主屏）
            session = crsCls.getMethod("createDisplaySession", int.class).invoke(null, 0);
            if (session == null) {
                logW("createDisplaySession returned null");
                return;
            }
        } else {
            Object taskInfo = findTask(targetPkg, false);
            if (taskInfo == null) {
                logW("no task for target=" + targetPkg);
                return;
            }
            IBinder token = taskToken(taskInfo);
            int taskId = taskId(taskInfo);
            if (token == null) {
                logW("no token for target task pkg=" + targetPkg + " taskId=" + taskId);
                return;
            }
            session = crsCls.getMethod("createTaskSession", IBinder.class, int.class)
                    .invoke(null, token, taskId);
        }

        // projection.mSession = session（反射写字段）
        Field sessionField = projectionCls.getDeclaredField("mSession");
        sessionField.setAccessible(true);
        sessionField.set(projection, session);
        if (targetPkg != null && !targetPkg.isEmpty()) {
            sInjectedTaskSessions.put(projection, session);
        }

        // 【关键】把 session 设为 waitingForConsent=true，模拟"授权页等待用户同意"状态。
        // 免弹窗分支（hasProjectionPermission=true）SystemUI 会走 finish(1, proj) ->
        // setUserReviewGrantedConsentResult(1) -> mSession.isWaitingForConsent()
        // 检查通过 -> setReviewedConsentSessionLocked(createDisplaySession(0)) ->
        // 系统完整设置 session（waitingForConsent=false + VD id + setContentRecordingSession）
        // -> WMS 录制正常。
        // 若保持 waitingForConsent=false，检查失败 -> "Ignore consent result" ->
        // session 永不设置 -> WMS 无录制会话 -> 规则内 App 截图失败重试（闪烁循环）。
        try {
            session.getClass().getMethod("setWaitingForConsent", boolean.class).invoke(session, true);
        } catch (Throwable t) {
            logW("setWaitingForConsent(true) failed: " + t);
        }

        logI("injected content session: target=" + (targetPkg == null ? "display(0)" : targetPkg)
                + " session=" + session.getClass().getSimpleName());
    }

    /**
     * 授予 AppOps OP_PROJECT_MEDIA(46) = MODE_ALLOWED(0)（等效正常弹窗授权的持久化）。
     *
     * <p>hasProjectionPermission 原逻辑 = checkPermission(CAPTURE_VIDEO_OUTPUT) || noteOp(46)==0。
     * 普通 App 无 CAPTURE_VIDEO_OUTPUT，只能靠 AppOps 46 allow。规则内 App 若不授予，
     * 服务端实际权限仍 reject -> 投影无效/反复重试。</p>
     *
     * <p>优先从 createProjectionInternal 的 this 反射取 MediaProjectionManagerService.mAppOps
     * （反编译确认字段存在且直接用 setMode），避免 Context.getSystemService 的权限边界。</p>
     */
    private static boolean grantProjectMediaAppOp(Object chainObj, android.content.Context ctx, int uid, String pkg) {
        if (pkg == null || uid < 0) return false;
        try {
            Object svc = outerServiceFromChain(chainObj);
            if (svc == null && ctx != null) {
                svc = contextService(ctx);
            }
            if (svc == null) {
                logW("grantProjectMediaAppOp: no service instance");
                return false;
            }
            Object appOps = fieldFromChain(svc, "mAppOps");
            if (appOps == null) {
                // 兜底：Context.getSystemService
                if (ctx == null) {
                    logW("grantProjectMediaAppOp: no appOps, no ctx");
                    return false;
                }
                appOps = ctx.getSystemService(android.app.AppOpsManager.class);
            }
            if (appOps == null) {
                logW("grantProjectMediaAppOp: appOps null");
                return false;
            }
            // 【关键】必须 clearCallingIdentity：
            // hook 回调里 Binder.getCallingUid() 泄漏为 SystemUI(如10216)，
            // setMode 内部 enforcePermission(MANAGE_APP_OPS_MODES) 会 SecurityException。
            long identity = android.os.Binder.clearCallingIdentity();
            try {
                // 反编译确认：createProjectionInternal 里 mAppOps.setMode(46, uid, pkg, 0)
                // （46 = OP_PROJECT_MEDIA，int 版本 + MODE_ALLOWED(0)）
                android.app.AppOpsManager.class.getMethod("setMode",
                                int.class, int.class, String.class, int.class)
                        .invoke(appOps, 46, uid, pkg, 0);
                logI("granted PROJECT_MEDIA AppOps: uid=" + uid + " pkg=" + pkg);
                return true;
            } finally {
                android.os.Binder.restoreCallingIdentity(identity);
            }
        } catch (Throwable t) {
            logW("grantProjectMediaAppOp failed: " + t + " cause=" + t.getCause());
        }
        return false;
    }

    /** 从 hook chain 的 this 解析外层 MediaProjectionManagerService 实例。 */
    private static Object outerServiceFromChain(Object chainObj) {
        try {
            Object thiz = chainObj == null ? null
                    : chainObj.getClass().getMethod("getThisObject").invoke(chainObj);
            if (thiz == null) return null;
            for (Class<?> c = thiz.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    java.lang.reflect.Field outer = c.getDeclaredField("this$0");
                    outer.setAccessible(true);
                    Object svc = outer.get(thiz);
                    if (svc != null) return svc;
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 反射读实例字段（逐级父类）。 */
    private static Object fieldFromChain(Object target, String fieldName) {
        if (target == null) return null;
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /** 从 Context 尝试解析服务实例（兜底）。 */
    private static Object contextService(android.content.Context ctx) {
        try {
            return ctx.getSystemService(android.app.AppOpsManager.class);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 单应用规则要求目标任务可解析；整屏规则永远就绪。目标缺失/不可解析时
     * 视为“不确定”，回退原生授权窗，禁止 auto-grant 落成整屏录制。
     */
    private static boolean isRuleReady(RulesConfig.Rule rule) {
        if (rule.mode == RulesConfig.MODE_FULL_SCREEN) return true;
        String target = RulesConfig.effectiveTargetPkg(rule);
        if (target == null || target.isEmpty()) return false;
        // 单应用模式只要求目标任务仍存在；后台任务在投屏 start 后临时置前。
        // 任务不存在时不得注入整屏录制源。
        return findTask(target, false) != null;
    }

    private static Object findForegroundTask(String targetPkg) {
        return findTask(targetPkg, true);
    }

    /**
     * 查询目标包对应的 task。onlyVisible=true 时只返回可见任务（Task 录制才有画面）；
     * false 时含后台任务（用于“单应用-自身”，申请方自己必然可录）。
     */
    /** 取 IActivityTaskManager（ATMS）实例；失败回退 IActivityManager。 */
    private static Object getActivityTaskService() {
        try {
            Class<?> atm = Class.forName("android.app.ActivityTaskManager");
            Method gs = atm.getMethod("getService");
            gs.setAccessible(true);
            return gs.invoke(null);
        } catch (Throwable t) {
            logW("ActivityTaskManager.getService failed: " + t);
        }
        try {
            Method getService = android.app.ActivityManager.class.getMethod("getService");
            return getService.invoke(null);
        } catch (Throwable t) {
            logW("ActivityManager.getService failed: " + t);
        }
        return null;
    }

    /** 在 binder 接口上查找 4 参 getTasks(int, boolean, boolean, int)；找不到时输出全部重载便于适配。 */
    private static Method findGetTasksMethod(Class<?> iface) {
        if (iface == null) return null;
        for (Method m : iface.getMethods()) {
            if ("getTasks".equals(m.getName()) && m.getParameterCount() == 4
                    && int.class == m.getParameterTypes()[0]
                    && boolean.class == m.getParameterTypes()[1]
                    && boolean.class == m.getParameterTypes()[2]
                    && int.class == m.getParameterTypes()[3]) {
                return m;
            }
        }
        StringBuilder sigs = new StringBuilder();
        for (Method m : iface.getMethods()) {
            if ("getTasks".equals(m.getName())) sigs.append(m).append("; ");
        }
        logW("getTasks overloads on " + iface.getName() + ": " + sigs);
        return null;
    }

    private static Object findTask(String targetPkg, boolean onlyVisible) {
        int callerUid = android.os.Binder.getCallingUid();
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            Object atms = getActivityTaskService();
            Method getTasks = findGetTasksMethod(atms == null ? null : atms.getClass());
            if (getTasks == null) {
                logW("getTasks(4) not found on " + (atms == null ? "null" : atms.getClass().getName()));
                return null;
            }
            List<?> tasks = (List<?>) getTasks.invoke(atms, 100, onlyVisible, false, -1);
            if (tasks == null) return null;
            for (Object t : tasks) {
                Object top = topActivity(t);
                if (top != null && targetPkg.equals(topActivityPackage(top))) {
                    return t;
                }
            }
            // 若按 topActivity 未命中，尝试 baseActivity 兜底
            for (Object t : tasks) {
                Object base = baseActivity(t);
                if (base != null && targetPkg.equals(topActivityPackage(base))) {
                    return t;
                }
            }
            logI("findTask no match: pkg=" + targetPkg + " onlyVisible=" + onlyVisible
                    + " tasks=" + tasks.size() + " callerUid=" + callerUid);
            return null;
        } catch (Throwable t) {
            logW("findTask failed: " + t);
            return null;
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
    }

    // ---- 反射辅助 ----
    // RunningTaskInfo/TaskInfo 的 topActivity/baseActivity/token 是 public 字段（TaskInfo 继承），
    // 兼容 getter 与字段两种形态。

    private static Object topActivity(Object taskInfo) throws Throwable {
        return readTaskField(taskInfo, "topActivity", "getTopActivity");
    }

    private static Object baseActivity(Object taskInfo) throws Throwable {
        return readTaskField(taskInfo, "baseActivity", "getBaseActivity");
    }

    private static Object readTaskField(Object taskInfo, String fieldName, String getterName) throws Throwable {
        Class<?> c = taskInfo.getClass();
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getField(fieldName);
                return f.get(taskInfo);
            } catch (NoSuchFieldException ignored) {
                try {
                    Method m = c.getMethod(getterName);
                    return m.invoke(taskInfo);
                } catch (NoSuchMethodException ignored2) {
                    c = c.getSuperclass();
                }
            }
        }
        return null;
    }

    private static String topActivityPackage(Object activity) throws Throwable {
        if (activity == null) return null;
        // TaskInfo.topActivity/baseActivity 是 ComponentName，可直接 getPackageName()
        try {
            Method getPkg = activity.getClass().getMethod("getPackageName");
            Object pkg = getPkg.invoke(activity);
            return pkg == null ? null : pkg.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static IBinder taskToken(Object taskInfo) throws Throwable {
        // TaskInfo 的 token 字段是 WindowContainerToken（public，从 TaskInfo 继承）
        Class<?> c = taskInfo.getClass();
        Object token = null;
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getField("token");
                token = f.get(taskInfo);
                break;
            } catch (NoSuchFieldException ignored) {
                try {
                    token = c.getMethod("getToken").invoke(taskInfo);
                    break;
                } catch (NoSuchMethodException ignored2) {
                    c = c.getSuperclass();
                }
            }
        }
        if (token instanceof IBinder) return (IBinder) token;
        if (token != null) {
            // WindowContainerToken（Parcelable）——取它的 asBinder()
            try {
                Method asBinder = token.getClass().getMethod("asBinder");
                Object binder = asBinder.invoke(token);
                if (binder instanceof IBinder) return (IBinder) binder;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static int taskId(Object taskInfo) throws Throwable {
        try {
            // TaskInfo 有 taskId 字段（RunningTaskInfo 从 TaskInfo 继承）
            Class<?> c = taskInfo.getClass();
            while (c != null) {
                try {
                    java.lang.reflect.Field f = c.getField("taskId");
                    Object v = f.get(taskInfo);
                    if (v instanceof Integer) return (Integer) v;
                    break;
                } catch (NoSuchFieldException ignored) {
                    try {
                        Object v = c.getMethod("getTaskId").invoke(taskInfo);
                        if (v instanceof Integer) return (Integer) v;
                    } catch (NoSuchMethodException ignored2) {
                        c = c.getSuperclass();
                    }
                }
            }
            return -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static Boolean taskVisible(Object taskInfo) {
        try {
            Object value = readTaskField(taskInfo, "isVisible", "isVisible");
            if (value instanceof Boolean) return (Boolean) value;
        } catch (Throwable ignored) { }
        try {
            IBinder token = taskToken(taskInfo);
            if (token != null) {
                Class<?> wcClass = Class.forName("com.android.server.wm.WindowContainer");
                Method fromBinder = wcClass.getDeclaredMethod("fromBinder", IBinder.class);
                fromBinder.setAccessible(true);
                Object container = fromBinder.invoke(null, token);
                if (container != null) {
                    Method requested = wcClass.getDeclaredMethod("isVisibleRequested");
                    requested.setAccessible(true);
                    return (Boolean) requested.invoke(container);
                }
            }
        } catch (Throwable t) {
            logW("WMS task visibility read failed: " + t);
        }
        return null;
    }

    private static boolean moveTaskToFront(int id) {
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            Object atms = getActivityTaskService();
            if (atms == null) return false;
            for (Method method : atms.getClass().getMethods()) {
                if ("moveTaskToFront".equals(method.getName())
                        && method.getParameterCount() == 5) {
                    method.invoke(atms, null, "android", id, 0, null);
                    return true;
                }
            }
            logW("moveTaskToFront(5) unavailable");
        } catch (Throwable t) {
            logW("moveTaskToFront failed: taskId=" + id + " #" + t);
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
        return false;
    }

    private static ReturnTarget findReturnTarget(String capturePkg, int captureTaskId,
            boolean autoReturn, int returnDelayMs) {
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            Object atms = getActivityTaskService();
            Method getTasks = findGetTasksMethod(atms == null ? null : atms.getClass());
            if (getTasks != null) {
                List<?> tasks = (List<?>) getTasks.invoke(atms, 10, false, false, -1);
                if (tasks != null) {
                    for (Object task : tasks) {
                        int id = taskId(task);
                        if (id < 0 || id == captureTaskId) continue;
                        if (!Boolean.TRUE.equals(taskVisible(task))) continue;
                        Object top = topActivity(task);
                        Object base = baseActivity(task);
                        String pkg = topActivityPackage(top != null ? top : base);
                        if (pkg == null || pkg.equals(capturePkg)
                                || "com.android.systemui".equals(pkg)) continue;
                        boolean home = false;
                        try {
                            Object baseIntent = readTaskField(task, "baseIntent", "getBaseIntent");
                            home = baseIntent instanceof android.content.Intent
                                    && ((android.content.Intent) baseIntent).hasCategory(
                                            android.content.Intent.CATEGORY_HOME);
                        } catch (Throwable ignored) { }
                        logI("record previous task: pkg=" + pkg + " taskId=" + id + " home=" + home);
                        return new ReturnTarget(captureTaskId, id, home, autoReturn, returnDelayMs);
                    }
                }
            }
            // getTasks() excludes the launcher task on some builds. The focused root task
            // still identifies HOME before the capture task is raised.
            if (atms != null) {
                for (Method method : atms.getClass().getMethods()) {
                    if (!"getFocusedRootTaskInfo".equals(method.getName())
                            || method.getParameterCount() != 0) continue;
                    Object focused = method.invoke(atms);
                    Object configuration = readTaskField(focused, "configuration", "getConfiguration");
                    Object windowConfiguration = configuration == null ? null
                            : configuration.getClass().getField("windowConfiguration").get(configuration);
                    int activityType = windowConfiguration == null ? 0 : (Integer)
                            windowConfiguration.getClass().getMethod("getActivityType").invoke(windowConfiguration);
                    if (activityType == 2) {
                        logI("record previous HOME root task");
                        return new ReturnTarget(captureTaskId, -1, true, autoReturn, returnDelayMs);
                    }
                    int focusedId = taskId(focused);
                    Object focusedTop = topActivity(focused);
                    String focusedPkg = topActivityPackage(focusedTop);
                    if (focusedId >= 0 && focusedId != captureTaskId
                            && focusedPkg != null && !focusedPkg.equals(capturePkg)
                            && !"com.android.systemui".equals(focusedPkg)) {
                        logI("record previous focused task: pkg=" + focusedPkg
                                + " taskId=" + focusedId);
                        return new ReturnTarget(captureTaskId, focusedId, false, autoReturn,
                                returnDelayMs);
                    }
                    break;
                }
            }
        } catch (Throwable t) {
            Throwable cause = t instanceof java.lang.reflect.InvocationTargetException
                    && t.getCause() != null ? t.getCause() : t;
            logW("find previous task failed: " + cause);
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
        return new ReturnTarget(captureTaskId, -1, false, autoReturn, returnDelayMs);
    }

    private static void restoreOriginalTaskIfCaptureStillFront(ReturnTarget target) {
        android.content.Context ctx = sResolvedContext != null ? sResolvedContext : sContext;
        if (ctx == null || (target.previousTaskId < 0 && !target.previousIsHome)) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                Object atms = getActivityTaskService();
                Method getTasks = findGetTasksMethod(atms == null ? null : atms.getClass());
                if (getTasks == null) return;
                List<?> tasks = (List<?>) getTasks.invoke(atms, 10, false, false, -1);
                if (tasks == null || tasks.isEmpty() || taskId(tasks.get(0)) != target.captureTaskId) {
                    logI("skip task restore: capture task no longer front, taskId=" + target.captureTaskId);
                    return;
                }
                if (!target.previousIsHome) {
                    boolean previousExists = false;
                    for (Object task : tasks) {
                        if (taskId(task) == target.previousTaskId) {
                            previousExists = true;
                            break;
                        }
                    }
                    if (!previousExists) return;
                }
                if (target.previousIsHome) {
                    android.content.Intent home = new android.content.Intent(android.content.Intent.ACTION_MAIN);
                    home.addCategory(android.content.Intent.CATEGORY_HOME);
                    home.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(home);
                } else if (!moveTaskToFront(target.previousTaskId)) {
                    return;
                }
                logI("restored original task after capture: taskId=" + target.previousTaskId);
            } catch (Throwable t) {
                logW("restore original task failed: taskId=" + target.previousTaskId + " #" + t);
            }
        });
    }

    // ---- 日志 ----

    private static volatile long sLastThrottledTs;

    /** 限频日志（5 秒窗口内同一消息只记一次），避免高频 hasProjectionPermission 调用刷屏。 */
    private static void logThrottled(String msg) {
        long now = System.currentTimeMillis();
        long last = sLastThrottledTs;
        if (now - last < 5000L) return;
        sLastThrottledTs = now;
        logI(msg);
    }

    private static String modeName(int mode) {
        switch (mode) {
            case RulesConfig.MODE_FULL_SCREEN: return "full_screen";
            case RulesConfig.MODE_SINGLE_SELF: return "single_self";
            case RulesConfig.MODE_SINGLE_TARGET: return "single_target";
            default: return "unknown(" + mode + ")";
        }
    }

    private static void logI(String msg) {
        try {
            XposedInterface api = sApi;
            if (api != null) api.log(Log.INFO, TAG, msg);
        } catch (Throwable ignored) {
        }
        Log.i("MPFw", "[AutoGrant] " + msg);
    }

    private static void logW(String msg) {
        try {
            XposedInterface api = sApi;
            if (api != null) api.log(Log.WARN, TAG, msg);
        } catch (Throwable ignored) {
        }
        Log.w("MPFw", "[AutoGrant] " + msg);
    }

    private static void logE(String msg, Throwable t) {
        try {
            XposedInterface api = sApi;
            if (api != null) api.log(Log.ERROR, TAG, msg + " #" + t);
        } catch (Throwable ignored) {
        }
        Log.e("MPFw", "[AutoGrant] " + msg, t);
    }
}
