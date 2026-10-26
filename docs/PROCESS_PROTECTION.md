# 录屏规则应用的进程保护

## 保护条件

只有同时满足以下条件的应用会临时受到保护：

1. 包名在 `/data/system/mpfw/rules.json` 中。
2. 该包的 AppOps `PROJECT_MEDIA` 为 `allow`。
3. 该包有尚未停止的投屏对象。

system_server 每 5 秒重读规则和 AppOps。删除规则或撤销授权后，保护随下一次刷新解除。投屏停止后立即解除强制结束拦截，并尝试恢复临时调整的 OOM adj。持久授权本身不会阻止用户结束应用。

## 实现

- Hook `ActivityManagerService.forceStopPackage` 和 `forceStopPackageEvenWhenStopping` 的公开入口；命中保护名单时直接结束调用。
- Hook `ProcessList.writeLmkd`，在单进程与批量进程优先级命令中，把活动投屏所属 UID 的 OOM adj 上限压到 `-900`。lmkd 会据此写入 `/proc/<pid>/oom_score_adj`，降低截图期间内存回收和内核 OOM 杀进程的概率。投屏结束时按同一 PID/UID 恢复最近一次系统要求的值。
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
- 提交 `60bf557` 将临时切回改为直接 `moveTaskToFront` 已存在的目标任务；保留任务可见性等待。提交 `85c9a5f` 记录原前台任务。实测桌面返回目标被记为 `-1`，因为该系统的 `getTasks()` 未返回启动器任务；`92f73b5` 增加焦点根任务识别桌面，投屏结束后发送 HOME。其他应用仅记录可见任务，找不到时尝试焦点根任务。应用包名均从规则和任务信息读取，夸克只是验证样本，代码没有写死夸克。
- 2026-10-26 发现旧保护仅依据持久 AppOps 授权，导致搜题关闭后仍无法正常结束夸克。现改为只在投屏对象存活时保护，并于 `projection.stop` 后恢复 OOM adj；需要安装新 APK、由用户手动重启后验证。当前设备是本机唯一网络源，不得由代理重启。

## 自动返回原位置

- 设备日志确认，夸克截图后 `MediaProjection` 继续运行；关闭悬浮搜题才停止 `AnswerAssistService` 和投屏。原实现等待 `projection.stop`，因此关闭搜题时才返回桌面或微信。任务恢复本身已成功，`wm_task_to_front` 与原任务 `onResume` 可核对。
- 全局默认 `autoReturnDefault=false` 和 `autoReturnDelayMs=1500` 保存在 `/data/system/mpfw/settings.json`。每条单应用规则（自身或自定义目标）有 `autoReturn=-1/0/1`，分别代表继承默认、关闭、开启；`autoReturnDelayMs=-1` 表示继承全局延时，非负值为此规则专用毫秒数。旧规则不含字段时自动继承。整屏模式不使用这些选项。
- 开启时仅针对模块临时置前的录制目标，在 `notifyVirtualDisplayCreated` 后等待生效延时，若目标任务仍在前台则返回原任务。投屏先停止时在 `projection.stop` 兜底。关闭时不主动返回。无法确认目标仍在前台或原任务仍存在时不切换。
- 授权完成时虚拟显示和录制源尚未建立，立即返回可能使截图无帧；延时 `0` 表示虚拟显示建立后立即尝试返回，仍早于截图完成信号。持续录屏应用可能在返回后台后停止输出，因此默认关闭，需在目标设备上验证开启后的截图结果。
- 自定义目标退后台但任务仍存在时，录制开始前先将目标任务置前。目标任务不存在则立即取消投屏，不回退到整屏或申请方任务。该路径在本次修改时 ADB 已断开，仅完成离线构建，仍需设备回归。
- 设备连接后日志显示：夸克申请录制微信时，`createProjectionInternal` 成功注入微信 task 会话；随后的 `projection.start` 中 `findTask(com.tencent.mm, false)` 却只取到 1 个任务，而 `dumpsys activity` 证明微信 task #1509 仍存在。原因是投屏启动回调保留了申请方 Binder 身份，ATMS 对 `getTasks()` 按调用方过滤。`findTask` 现先清除 Binder 调用身份，再按目标包名匹配，结束后恢复身份；仍需重启验证运行效果。
