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
