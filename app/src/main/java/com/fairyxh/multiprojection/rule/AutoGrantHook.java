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
 * <p>额外修复（ColorOS 15 实测）：
 * <ol>
 *   <li>createProjectionInternal 仅 isPermanentGrant=true（整屏弹窗）会持久化
 *       PROJECT_MEDIA AppOps；单应用授权不持久化 → 每次请求重新弹窗（用户感知“掉授权”）。
 *       本 Hook 对每个成功创建的投影无条件补 grant（createProjectionInternal 只由系统授权流程
 *       调用，等效整屏授权语义，安全）。</li>
 *   <li>授权持久化后免弹窗路径创建的是整屏投影（无目标选择）。本 Hook 记忆最近一次单应用目标
 *       （投影 stop 时从 session.targetUid 记录），在免弹窗投影创建 VD 前自动回填上次的
 *       task session，避免“免弹窗后变成全局”。</li>
 * </ol></p>
 *
 * <p>安全设计：规则注入仅当规则命中（包名精确匹配）且目标 task 存在时才生效；记忆回填仅当
 * 投影无任务选择且目标 task 存在时才注入，任何异常都 PROTECTIVE 放行原逻辑。</p>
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
    /** 最近单应用目标记忆：请求方包名 -> 目标包名（投影 stop 时从 session.targetUid 记录）。
     *  免弹窗路径创建的投影无 task 选择（整屏），用该记忆自动回填上次的单应用目标。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> sRecentSingleTarget =
            new java.util.concurrent.ConcurrentHashMap<>();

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

        // 2. createProjectionInternal 返回后：无条件持久化授权；命中规则则预置 ContentRecordingSession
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
                        RulesConfig.Rule rule = RuleStore.findRule(ctx, pkg);
                        if (result != null) {
                            // 无条件持久化 PROJECT_MEDIA AppOps：
                            // ColorOS createProjectionInternal 仅 isPermanentGrant=true（整屏弹窗）
                            // 会 mAppOps.setMode(46, uid, pkg, 0)；单应用授权传 false → 授权不持久化，
                            // 下次请求重新弹窗（用户感知“截图失败+掉授权”）。
                            // createProjectionInternal 只由系统授权流程调用，补 grant 等效整屏授权语义
                            //（用户已明确允许过一次），持久化后 hasProjectionPermission=true → 免弹窗直达。
                            grantProjectMediaAppOp(chain, ctx, uid, pkg);
                            if (rule != null) {
                                // 为命中规则投影预置 ContentRecordingSession：
                                // 整屏 -> createDisplaySession(0)；单应用 -> createTaskSession(targetPkg)
                                // 免弹窗分支创建的投影 mSession 为 null，VD 创建会失败 -> 搜题酱重试
                                injectContentSession(result, projection, crs, rule);
                            }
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
        //    isValid() 失败 -> SecurityException -> 搜题酱反复重试 -> 状态栏闪烁。
        //    恢复原生语义：getProjection 始终返回 null（无 waitingForConsent 投影）,
        //    每次都 createProjection 新建，等价于正常弹窗路径。

        // 4. MediaProjection.start/stop 诊断 + 记录最近单应用目标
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
                        // 调用栈前8帧，判定 stop 来源
                        StackTraceElement[] st = Thread.currentThread().getStackTrace();
                        StringBuilder sb = new StringBuilder("  stop caller:");
                        for (int i = 2; i < Math.min(st.length, 10); i++) {
                            sb.append("\n    at ").append(st[i]);
                        }
                        logI(sb.toString());
                        // 记忆最近单应用目标：stop 时 session 仍携带 targetUid（整屏为 -1，跳过）
                        try {
                            Object session = fieldFromChain(thiz, "mSession");
                            if (session != null) {
                                Object targetUid = session.getClass().getMethod("getTargetUid").invoke(session);
                                if (targetUid instanceof Integer && ((Integer) targetUid) >= 0) {
                                    String targetPkg = uidToPkg((Integer) targetUid);
                                    if (targetPkg != null) {
                                        sRecentSingleTarget.put(pkgOfProjection(thiz), targetPkg);
                                        logI("remembered single-app target: pkg=" + pkgOfProjection(thiz)
                                                + " target=" + targetPkg);
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            logW("remember target failed: " + t);
                        }
                        return chain.proceed();
                    });
        } catch (Throwable t) {
            logW("hook MediaProjection.stop failed: " + t);
        }
        try {
            // 免弹窗整屏回填：VD 创建前，若投影无任务选择（mTaskId=0/mLaunchCookie=null）
            // 且有记忆的单应用目标，自动注入上次的 task session，避免“免弹窗后变成全局”。
            final Method notifyVd = projection.getDeclaredMethod("notifyVirtualDisplayCreated", int.class);
            notifyVd.setAccessible(true);
            sApi.hook(notifyVd)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        try {
                            Object thiz = chain.getThisObject();
                                                        String pkg = pkgOfProjection(thiz);
                                                        if (fieldFromChain(thiz, "mSession") == null && !projectionHasTaskSelection(thiz)) {
                                                            String targetPkg = sRecentSingleTarget.get(pkg);
                                                            if (targetPkg == null || findForegroundTask(targetPkg) == null) {
                                                                // 无记忆或目标已不可用：自动采用当前前台应用，
                                                                // 避免免弹窗投影默认退化成全局（整屏）。
                                                                targetPkg = findTopForegroundApp();
                                                                if (targetPkg == null) {
                                                                    logW("no remembered target and no foreground app, keep native");
                                                                    return chain.proceed();
                                                                }
                                                            }
                                                            injectContentSession(thiz, projection, crs, targetPkg);
                                                            logI("injected single-app target: pkg=" + pkg
                                                                    + " target=" + targetPkg + " (source="
                                                                    + (sRecentSingleTarget.containsKey(pkg) ? "memory" : "foreground") + ")");
                                                        }
                        } catch (Throwable t) {
                            logW("notifyVirtualDisplayCreated inject failed: " + t);
                        }
                        return chain.proceed();
                    });
        } catch (Throwable t) {
            logW("hook notifyVirtualDisplayCreated failed: " + t);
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

    /** 从 BinderService 实例反射取 this$0（外层 MediaProjectionManagerService）。 */
    private static Object outerService(Object binderService) throws Throwable {
        for (Class<?> c = binderService.getClass(); c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField("this$0");
                f.setAccessible(true);
                Object svc = f.get(binderService);
                if (svc != null) return svc;
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    // ---- 投影缓存已移除：getProjectionInternal 不再 hook，
    //      恢复原生语义（无 waitingForConsent 投影时返回 null -> 每次都新建）。

    private static String typeName(int mode) {
        switch (mode) {
            case RulesConfig.MODE_FULL_SCREEN: return "full_screen";
            case RulesConfig.MODE_SINGLE_SELF: return "single_self";
            case RulesConfig.MODE_SINGLE_TARGET: return "single_target";
            default: return "unknown(" + mode + ")";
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
        if (resolved != null) sResolvedContext = resolved;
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
     *  整屏 -> createDisplaySession(0)；单应用 -> createTaskSession(前台目标 task)。 */
    private static void injectContentSession(Object projection, Class<?> projectionCls, Class<?> crsCls,
                                             RulesConfig.Rule rule) throws Throwable {
        injectContentSession(projection, projectionCls, crsCls,
                rule.mode == RulesConfig.MODE_FULL_SCREEN ? null : RulesConfig.effectiveTargetPkg(rule));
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
            Object taskInfo = findForegroundTask(targetPkg);
            if (taskInfo == null) {
                logW("no foreground task for target=" + targetPkg);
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

        // 【关键】把 session 设为 waitingForConsent=true，模拟"授权页等待用户同意"状态。
        // 免弹窗分支（hasProjectionPermission=true）SystemUI 会走 finish(1, proj) ->
        // setUserReviewGrantedConsentResult(1) -> 405行 mSession.isWaitingForConsent()
        // 检查通过 -> setReviewedConsentSessionLocked(createDisplaySession(0)) ->
        // 系统完整设置 session（waitingForConsent=false + VD id + setContentRecordingSession）
        // -> WMS 录制正常，搜题酱截图成功，不再循环。
        // 若保持 waitingForConsent=false，405行检查失败 -> "Ignore consent result" ->
        // session 永不设置 -> WMS 无录制会话 -> 搜题酱截图失败重试（闪烁循环）。
        try {
            session.getClass().getMethod("setWaitingForConsent", boolean.class).invoke(session, true);
        } catch (Throwable t) {
            logW("setWaitingForConsent(true) failed: " + t);
        }

        logI("injected content session: target=" + (targetPkg == null ? "display(0)" : targetPkg)
                + " session=" + session.getClass().getSimpleName());
    }

    /** 投影是否已带任务选择：弹窗单应用路径由 SystemUI 设置 mTaskId>0/launchCookie；
         *  免弹窗整屏路径 mTaskId 保持默认 -1、launchCookie=null。 */
        private static boolean projectionHasTaskSelection(Object projection) {
            try {
                Object taskId = fieldFromChain(projection, "mTaskId");
                // 反编译确认默认值 -1（未设置），SystemUI 选择目标后设为 >0
                if (taskId instanceof Integer && ((Integer) taskId) > 0) return true;
            } catch (Throwable ignored) {
            }
            try {
                if (fieldFromChain(projection, "mLaunchCookie") != null) return true;
            } catch (Throwable ignored) {
            }
            return false;
        }

    /** uid -> 包名（用于记忆单应用目标）。 */
    private static String uidToPkg(int uid) {
        try {
            android.content.Context ctx = sResolvedContext != null ? sResolvedContext
                    : resolveContext(null);
            if (ctx == null) return null;
            String[] pkgs = ctx.getPackageManager().getPackagesForUid(uid);
            return pkgs != null && pkgs.length > 0 ? pkgs[0] : null;
        } catch (Throwable t) {
            logW("uidToPkg failed: " + t);
            return null;
        }
    }

    /**
     * 授予 AppOps OP_PROJECT_MEDIA(46) = MODE_ALLOWED(0)（等效正常弹窗授权的持久化）。
     *
     * <p>hasProjectionPermission 原逻辑 = checkPermission(CAPTURE_VIDEO_OUTPUT) || noteOp(46)==0。
     * 普通 App 无 CAPTURE_VIDEO_OUTPUT，只能靠 AppOps 46 allow。正常弹窗授权会
     * mAppOps.setMode(46, uid, pkg, 0)；我们的免弹窗分支若不授予，服务端实际权限
     * 仍 reject -> 投影无效/反复重试。</p>
     *
     * <p>优先从 createProjectionInternal 的 this 反射取 MediaProjectionManagerService.mAppOps
     * （反编译 452 行确认字段存在且直接用 setMode），避免 Context.getSystemService 的权限边界。</p>
     */
    private static void grantProjectMediaAppOp(Object chainObj, android.content.Context ctx, int uid, String pkg) {
        if (pkg == null || uid < 0) return;
        try {
            Object svc = outerServiceFromChain(chainObj);
            if (svc == null && ctx != null) {
                svc = contextService(ctx);
            }
            if (svc == null) {
                logW("grantProjectMediaAppOp: no service instance");
                return;
            }
            Object appOps = fieldFromChain(svc, "mAppOps");
            if (appOps == null) {
                // 兜底：Context.getSystemService
                if (ctx == null) {
                    logW("grantProjectMediaAppOp: no appOps, no ctx");
                    return;
                }
                appOps = ctx.getSystemService(android.app.AppOpsManager.class);
            }
            if (appOps == null) {
                logW("grantProjectMediaAppOp: appOps null");
                return;
            }
            // 【关键】必须 clearCallingIdentity：
            // hook 回调里 Binder.getCallingUid() 泄漏为 SystemUI(如10216)，
            // setMode 内部 enforcePermission(MANAGE_APP_OPS_MODES) 会 SecurityException。
            // 反编译 createProjectionInternal(452行) 里正常路径也是 Binder.clearCallingIdentity
            // 包裹后才 mAppOps.setMode(46, uid, pkg, 0)。
            long identity = android.os.Binder.clearCallingIdentity();
            try {
                // 反编译确认：createProjectionInternal 里 mAppOps.setMode(46, uid, pkg, 0)
                // （46 = OP_PROJECT_MEDIA，int 版本 + MODE_ALLOWED(0)）
                android.app.AppOpsManager.class.getMethod("setMode",
                                int.class, int.class, String.class, int.class)
                        .invoke(appOps, 46, uid, pkg, 0);
                logI("granted PROJECT_MEDIA AppOps: uid=" + uid + " pkg=" + pkg);
            } finally {
                android.os.Binder.restoreCallingIdentity(identity);
            }
        } catch (Throwable t) {
            logW("grantProjectMediaAppOp failed: " + t + " cause=" + t.getCause());
        }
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

    /** 取当前前台可录制应用包名（免弹窗无记忆目标时的自动回填来源）。
     *  按 getTasks 顺序取第一个非系统/非桌面/非本模块的 topActivity。 */
    private static String findTopForegroundApp() {
        try {
            Method getService = android.app.ActivityManager.class.getMethod("getService");
            Object atms = getService.invoke(null);
            Method getTasks = null;
            for (Method m : atms.getClass().getMethods()) {
                if ("getTasks".equals(m.getName()) && m.getParameterCount() == 4
                        && int.class == m.getParameterTypes()[0]
                        && boolean.class == m.getParameterTypes()[1]
                        && boolean.class == m.getParameterTypes()[2]
                        && int.class == m.getParameterTypes()[3]) {
                    getTasks = m;
                    break;
                }
            }
            if (getTasks == null) return null;
            List<?> tasks = (List<?>) getTasks.invoke(atms, 100, true, false, -1);
            if (tasks == null) return null;
            for (Object t : tasks) {
                Object top = topActivity(t);
                String pkg = topActivityPackage(top);
                if (pkg == null || isSystemLikePackage(pkg)) continue;
                return pkg;
            }
            return null;
        } catch (Throwable t) {
            logW("findTopForegroundApp failed: " + t);
            return null;
        }
    }

    /** 桌面/系统 UI/模块自身等不应作为自动单应用目标的包名。 */
    private static boolean isSystemLikePackage(String pkg) {
        if (pkg == null) return true;
        if (pkg.startsWith("com.android.")) return true;
        if (pkg.startsWith("com.oplus.")) return true;
        if (pkg.startsWith("com.coloros.")) return true;
        if (pkg.startsWith("com.oneplus.")) return true;
        if (pkg.startsWith("com.fairyxh.")) return true;
        if (pkg.startsWith("io.github.fairyxh.")) return true;
        if (pkg.contains("launcher")) return true;
        return false;
    }

    private static Object findForegroundTask(String targetPkg) {
        try {
            Method getService = android.app.ActivityManager.class.getMethod("getService");
            Object atms = getService.invoke(null);
            Method getTasks = null;
            for (Method m : atms.getClass().getMethods()) {
                if ("getTasks".equals(m.getName()) && m.getParameterCount() == 4
                        && int.class == m.getParameterTypes()[0]
                        && boolean.class == m.getParameterTypes()[1]
                        && boolean.class == m.getParameterTypes()[2]
                        && int.class == m.getParameterTypes()[3]) {
                    getTasks = m;
                    break;
                }
            }
            if (getTasks == null) {
                logW("getTasks(4) not found on IActivityTaskManager");
                return null;
            }
            List<?> tasks = (List<?>) getTasks.invoke(atms, 100, true, false, -1);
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
            return null;
        } catch (Throwable t) {
            logW("findForegroundTask failed: " + t);
            return null;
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