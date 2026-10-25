# 录屏规则应用的进程保护

## 保护条件

只有同时满足以下条件的应用会进入保护名单：

1. 包名在 `/data/system/mpfw/rules.json` 中。
2. 该包的 AppOps `PROJECT_MEDIA` 为 `allow`。

system_server 每 5 秒重读规则和 AppOps。删除规则或撤销授权后，保护随下一次刷新解除。未授权的规则应用和只有系统录屏授权、但没有模块规则的应用不受保护。

## 实现

- Hook `ActivityManagerService.forceStopPackage` 和 `forceStopPackageEvenWhenStopping` 的公开入口；命中保护名单时直接结束调用。
- Hook `ProcessList.writeLmkd`，在单进程与批量进程优先级命令中，把受保护 UID 的 OOM adj 上限压到 `-900`。lmkd 会据此写入 `/proc/<pid>/oom_score_adj`，降低内存回收和内核 OOM 杀进程的概率。
- 保护按 UID 应用到同 UID 的所有进程；同一 UID 下的其他包也会共享该进程优先级。
- 这不拦截应用自身崩溃、直接 `SIGKILL`、设备重启或其他不经过上述 AMS 入口的终止路径。

## PKG110 验证（2026-10-26）

- LSPosed 日志确认两个 Hook 已加载，保护名单有 2 个：夸克 `com.quark.browser` 和搜题酱 `com.zmzx.college.search`。超星 `com.chaoxing.mobile` 虽有规则，但 `PROJECT_MEDIA` 未授权，因此不在名单中。
- 夸克退到桌面后 PID 为 25567；执行 `am force-stop com.quark.browser` 后 PID 仍为 25567，模块日志出现 `blocked force-stop: pkg=com.quark.browser user=-1`。
- `/proc/25567/oom_score_adj` 为 `-900`。停在桌面 10 秒后 PID 仍不变。
- 真正的夸克截屏画面和重复截屏仍需从夸克自身入口验证；PureShot 输出不能作为悬浮窗范围的依据。

## 后台截图回归（待重启验证）

- 用户在 2026-10-26 反馈连续三次截图均成功，夸克不再被结束。但每次后台请求先跳回夸克，之后才继续截图。
- 日志证明初次请求在 `visible=false` 时经 launcher Intent 切回，1200ms 内任务仍未可见，投影停止；夸克自动重试时任务已可见，第二个投影才取帧。这是多一次失败重试，不是正常的单次后台截图流程。
- 提交 `60bf557` 将临时切回改为直接 `moveTaskToFront` 已存在的目标任务；ShortX 强停现已被上面的保护拦截。保留任务可见性等待。提交 `85c9a5f` 进一步记录截图前的原前台任务：投影结束且目标任务仍在前台时，原任务仍存在则尝试恢复；无法识别或恢复时保留目标应用。应用包名均从规则和任务信息读取，夸克只是验证样本，代码没有写死夸克。APK 已构建，需用户手动重启后重新验证；当前设备是本机唯一网络源，不得由代理重启。
