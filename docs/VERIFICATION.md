# 发布验证

> **当前阻断（2026-10-27）**：夸克与搜题酱的整屏交替录制导致会话累积和 system_server Watchdog。先按 [接力记录](HANDOFF_2026-10-27.md) 修复并复测，再执行下面的发布步骤。

## 构建与签名

1. 在干净的目标提交上执行 `pwsh -NoProfile -File scripts/build-release.ps1`。脚本使用本机 `D:\Files\Develop\Android\keystore` 中的密钥，Gradle 输出写入 `artifacts/release/build.log`。
2. 检查日志结尾有 `BUILD SUCCESSFUL`，产物为 `artifacts/release/MPFw-v<version>.apk`，旁边有 `.sha256`。
3. 用 SDK `apksigner verify --verbose --print-certs <apk>` 核对签名；用 `aapt2 dump badging <apk>` 核对包名 `com.fairyxh.multiprojection` 和版本号。
4. 确认 APK 中有 `META-INF/xposed/java_init.list`、`scope.list`、`module.prop`，作用域为 `system` 和 `com.android.systemui`。

## 安装与激活

```powershell
adb install -r artifacts/release/MPFw-v<version>.apk
adb shell dumpsys package com.fairyxh.multiprojection
```

在 LSPosed 中确认模块启用、作用域正确。首次启用或替换 Hook 后由设备持有人手动重启。不要通过构建脚本自动重启。

## 功能回归

| 场景 | 期望 |
|---|---|
| 无规则应用发起录屏 | 系统授权流程正常 |
| 规则应用整屏 | 自动授权，录制整屏 |
| 单应用自身，其他应用小窗覆盖 | 仅录自身任务，不混入小窗 |
| 单应用指定目标在前台 | 仅录目标任务 |
| 指定目标后台但任务存在 | 按设置临时切回或取消；若开启返回，按规则延时返回 |
| 指定目标任务不存在 | 取消本次投屏，不降级整屏 |
| 目标画面静止数秒后反复截图 | 持续能取得目标画面 |
| 第二录屏应用并存 | 各自会话不互相终止；截图内容正确 |
| 停止投屏后结束申请方 | 进程保护已解除，可正常结束 |
| 规则编辑和应用选择器 | 保存、重开与同步结果一致 |

## 日志检查

从最新 `/data/adb/lspd/log/modules_*.log` 中只筛本模块标签 `MPFw`，确认 Hook 安装、规则命中、目标任务、虚拟显示和镜像刷新信息。重点排除 `frame heartbeat stopped`、`hook unavailable`、`failed` 以及 system_server 崩溃。其他模块的异常不能直接归因于本模块。

实机截图必须从申请方的原生入口验证。PureShot 无法完整捕获悬浮窗和状态栏，因此不能作为录制围栏的唯一证据。
