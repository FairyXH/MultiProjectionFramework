# 风险与恢复

本模块在 `system_server` 和 SystemUI 内运行。系统更新、ROM 差异或 Hook 签名变化可能导致功能失效，也可能影响系统服务稳定性。发布前按 [VERIFICATION.md](VERIFICATION.md)核对目标固件和签名包。

## 发生异常时

1. 若设备能正常进入系统，先在 LSPosed 管理器停用本模块；由设备持有人手动重启后观察是否恢复。
2. 若 SystemUI 反复重启，优先用 LSPosed 管理器停用；无法进入管理器时按当前框架的安全模式或恢复模式操作。
3. 若 system_server 无法稳定启动，在安全模式中禁用本模块或暂时禁用 LSPosed 注入，再由设备持有人重启。
4. 保留故障前后的 LSPosed 模块日志与 `logcat`，记录系统版本、模块版本、规则模式和复现步骤。日志分享前去除不相关应用数据。

本模块是 APK，不修改 `/system`、`/vendor` 等系统分区。禁用 Hook 后原生服务行为会在系统进程下次启动时恢复。规则和设置保存在模块 App 私有目录，并同步到 `/data/system/mpfw/`；卸载应用前可自行备份规则。

## 发布约束

- 更新模块 Hook 代码后需要手动重启；安装脚本不自动重启设备。
- 单应用目标不可用时取消投屏，不退回整屏。
- 进程保护仅在活动投屏期间生效，具体条件见 [PROCESS_PROTECTION.md](PROCESS_PROTECTION.md)。
