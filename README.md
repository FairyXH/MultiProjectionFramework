# MultiProjection Framework

> **发布暂缓（2026-10-27）**：目标设备上，夸克与搜题酱均使用整屏规则并轮流截图时，投影会话累积并触发 system_server Watchdog。不要把当前提交作为稳定版发布；复现和接力记录见 [HANDOFF_2026-10-27.md](docs/HANDOFF_2026-10-27.md)。

面向 LSPosed 的 MediaProjection 规则模块。它在系统框架与 SystemUI 中工作，让指定应用按规则取得录屏授权，并选择整屏、申请方自身任务或指定应用任务作为录制源。没有命中规则的应用仍走系统授权流程。

## 功能

- **规则管理**：在模块 App 中选择申请方和录制目标，添加、编辑、删除规则；应用选择器支持搜索已安装应用。
- **录制范围**：整屏、单应用自身、单应用指定目标。单应用录制使用任务镜像，避免把其他应用的小窗或状态栏混入录制画面。
- **后台目标策略**：目标不可见时，可临时切回目标任务，也可取消本次截图。临时切回后可按全局默认或单条规则设置是否返回原位置及返回延时，延时允许 0 毫秒。
- **多会话与稳定性**：按申请方管理投屏会话；仅在规则内、已授权且投屏活动期间保护申请方进程。对静止的自定义目标画面，定期重建任务镜像以维持帧输出。整屏双应用交替录制仍有严重问题，见上方发布状态。
- **范围选择**：SystemUI 授权界面可提供整屏和单应用选项。具体可用性取决于设备系统实现。

作用域仅为 `system`（system_server）和 `com.android.systemui`，不向第三方应用进程注入代码。当前实机验证平台为 OnePlus PKG110、Android 15 / ColorOS 15、libxposed API 102。其他 ROM 需要按 [适配文档](docs/ADAPTATION.md)核对 Hook 点。

## 使用

1. 安装签名 APK，在 LSPosed 中启用模块并勾选系统框架及 SystemUI，手动重启设备。
2. 打开模块 App，进入「规则」，为发起录屏的应用添加规则。自定义目标规则需选择目标应用。
3. 在「设置」选择后台目标策略、自动返回默认值和延时；单条规则的返回设置可覆盖默认值。
4. 由申请方正常发起截图或录屏。规则同步后立即生效；更新 Hook 代码或首次启用模块需要重启。

自动授权会跳过规则命中应用的系统授权弹窗，请只为需要此行为的应用添加规则。单应用目标任务不存在时，本次录制会失败，不会退回整屏。后台临时切回和自动返回涉及任务切换；是否取得有效画面还取决于申请方的截帧时机。

## 构建与发布

Windows 构建环境：JDK 17、Android SDK 37.1 / build-tools 37.0.0、Gradle Wrapper。发布包使用 `D:\Files\Develop\Android\keystore\ZhangKey.jks` 签名，密钥信息保存在同目录的 `Key信息.txt`，**密钥和口令不进入仓库**。运行 `scripts/build-release.ps1`；脚本从本机密钥目录读取签名配置，构建 release，并在 `artifacts/release/` 保存 APK 和 SHA-256。完整步骤见 [环境与构建](docs/ENVIRONMENT.md)。

版本号由 [GitVersion](buildSrc/src/main/java/GitVersion.java) 按提交次数计算，并与 `version.properties` 的历史上限取较大值。发布前先提交代码和文档，再构建发布包。

## 验证与文档

- [发布验证](docs/VERIFICATION.md)：安装、规则、静止画面、并发投屏、日志检查。
- [当前进度](docs/PROGRESS.md)：实机结果和剩余适配边界。
- [进程保护](docs/PROCESS_PROTECTION.md)：生效条件和释放时机。
- [恢复方案](docs/RISKS_AND_RECOVERY.md)：系统作用域异常时的处理。
- [架构与 Hook 点](docs/ARCHITECTURE.md)、[会话模型](docs/SESSION_MODEL.md)、[适配](docs/ADAPTATION.md)：实现与早期系统分析。

`docs/EXTRACTION.md` 等逆向记录描述当时的固件快照，不能替代当前运行状态。遇到冲突，以当前设备日志和代码为准。
