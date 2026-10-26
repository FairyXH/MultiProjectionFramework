# 录屏申请方进程保护

只有**规则内、`PROJECT_MEDIA` 已授权、且投屏对象正在运行**的申请方才会临时受保护。后台刷新规则和 AppOps；删除规则或撤销授权后，名单会随刷新收敛。投屏停止时立即移除活动保护，并尝试恢复临时调整的 OOM adj。持久授权本身不会让应用无法结束。

## 实现范围

- 拦截 `ActivityManagerService.forceStopPackage` / `forceStopPackageEvenWhenStopping`，仅对活动保护名单里的包阻止强制结束。
- 拦截 `ProcessList.writeLmkd`，把活动投屏所属 UID 的 OOM adj 上限设为 `-900`，降低 lmkd 和内核 OOM 在截图期间结束进程的概率；结束投屏后恢复最近一次系统要求的值。
- 同 UID 的进程共享该优先级影响。应用自身崩溃、直接 `SIGKILL`、设备重启等不由此机制阻止。

保护按规则里的**申请方**计算，与单应用规则选择的目标包不是同一概念。代码不含夸克、微信等测试包名。

## 目标设备验证

2026-10-26，OnePlus PKG110：夸克发起投屏期间，后台进程保持存活，`oom_score_adj` 为 `-900`；投屏结束后可以正常结束夸克。后续夸克录制静止微信任务的连续截图及与搜题酱并存测试由用户确认成功。当前进度见 [PROGRESS.md](PROGRESS.md)。
