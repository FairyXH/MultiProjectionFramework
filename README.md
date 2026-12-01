<div align="center">
<h1>MultiProjection Framework</h1>
<p>面向 LSPosed 的 MediaProjection 规则框架：按应用自动授权录屏，并把录制源限定为整屏、申请方自身任务或指定应用任务。</p>
<img src="https://img.shields.io/badge/platform-LSPosed%20%7C%20libxposed%20102-orange" alt="LSPosed"><img src="https://img.shields.io/badge/Android-15%20%2F%20ColorOS%2015-3DDC84" alt="Android"><img src="https://img.shields.io/badge/minSdk-28-blue" alt="minSdk"><img src="https://img.shields.io/badge/Java-17-ED8B00" alt="Java"><img src="https://img.shields.io/badge/status-release%20paused-red" alt="status">
</div>

<p align="center">
🇨🇳 <a href="./README.md">简体中文</a> | 🇺🇸 <a href="./README.en.md">English</a>
</p>

## 目录

- [简介](#简介)
- [特性](#特性)
- [环境要求](#环境要求)
- [安装](#安装)
- [快速开始](#快速开始)
- [使用说明](#使用说明)
- [工作原理](#工作原理)
- [API 参考](#api-参考)
- [配置](#配置)
- [项目结构](#项目结构)
- [常见问题](#常见问题)
- [贡献](#贡献)
- [许可证](#许可证)

## 简介

MultiProjection Framework（下称 MPFw）在 **system_server** 与 **SystemUI** 两个系统进程内工作，拦截 Android 的 MediaProjection 授权链路：

- 命中规则的应用发起录屏/截图时，**跳过系统授权弹窗自动授权**；
- 录制源可以限定为**整屏**、**申请方自身任务**或**用户指定的第三方应用任务**；
- 按申请方隔离投屏会话，尽量避免新投屏把旧投屏顶掉；
- 目标应用不在前台时，可**临时切回**目标任务取帧，并按配置自动返回原位置。

未命中任何规则的应用仍走原生系统授权流程，模块不介入其会话。

> [!WARNING]
> **发布暂缓（2026-10-27）**：在目标设备上，当夸克与搜题酱都配置为整屏规则并轮流截图时，投影会话会累积并触发 `system_server` Watchdog。当前提交**不可作为稳定版发布**。复现步骤与接力记录见 [`docs/HANDOFF_2026-10-27.md`](docs/HANDOFF_2026-10-27.md)。

## 特性

| 能力 | 状态 | 说明 |
|---|---|---|
| 规则管理 | 已实现 | 在模块 App 中添加 / 编辑 / 删除规则，应用选择器支持搜索已安装应用 |
| 录制范围 | 已实现 | `0` 整屏；`1` 单应用·自身；`2` 单应用·指定目标 |
| 规则自动授权 | 已实现 | 仅命中规则时跳过弹窗；未命中走系统流程 |
| 后台目标策略 | 已实现 | 临时切回目标任务，或取消本次截图；目标任务不存在时取消 |
| 自动返回 | 已实现 | 全局默认 + 单规则覆盖，延时支持 `0 ms` |
| 会话隔离 | 部分 | Token 层已实现；整屏双应用交替录制仍会累积会话（发布阻断项） |
| 进程保护 | 已实现 | 仅对规则内、已授权且投屏活动中的申请方进程生效，停止后释放 |
| 静止画面刷新 | 已实现 | 自定义目标画面静止时，定期重建任务镜像以维持帧输出 |
| 范围选择增强 | 已实现 | SystemUI 授权界面提供整屏 / 单应用选项，可用性取决于设备实现 |

## 环境要求

以下数值读取自 `app/build.gradle.kts` 与 `gradle/libs.versions.toml`：

| 项 | 值 |
|---|---|
| `minSdk` | 28 |
| `targetSdk` | 37 |
| `compileSdk` | 37（minor API level 1） |
| AGP | 9.1.1 |
| libxposed API | 102.0.0（`compileOnly`，运行时由框架提供） |
| Java | 17（`sourceCompatibility` / `targetCompatibility`） |
| 构建工具（Windows 实机环境） | JDK 17、Android SDK 37.1、build-tools 37.0.0 |
| 模块元数据 | `minApiVersion=102`、`targetApiVersion=102`、`staticScope=true` |

**运行前提**：

- Root + **LSPosed**（或 Vector 2.2 / LSPatch 1.2 等提供 libxposed API 102 的框架）。
- 作用域**只有**两个：`system`（system_server）与 `com.android.systemui`。模块不向任何第三方应用进程注入代码。
- 实机验证平台：OnePlus PKG110 / Android 15 / ColorOS 15。其他 ROM 需按 [`docs/ADAPTATION.md`](docs/ADAPTATION.md) 逐项核对私有类与字段。

## 安装

<details>
<summary>展开：安装与启用步骤</summary>

1. 获取签名 APK。发布构建由 `scripts/build-release.ps1` 产出，位于 `artifacts/release/MPFw-v<version>.apk`（当前发布暂停，请自行构建）。
2. 安装 APK（包名 `com.fairyxh.multiprojection`）。
3. 打开 **LSPosed** → 模块 → 启用 **MultiProjection Framework**。
4. 勾选作用域：**系统框架** + **SystemUI**。
5. **手动重启设备**。libxposed 模块的 Hook 代码在 system_server / SystemUI 启动时加载，仅重启应用无效。
6. 打开模块 App，进入「规则」页配置第一条规则。

</details>

> [!WARNING]
> 只给确实需要「静默授权」的应用添加规则。规则命中后会跳过系统授权弹窗，用户将失去该应用录屏的知情确认环节。

## 快速开始

```powershell
# Windows 发布构建（读取本机密钥目录的环境变量后构建 + 生成 SHA-256）
pwsh -NoProfile -File scripts/build-release.ps1

# 本地调试构建
.\gradlew.bat :app:assembleDebug --console=plain --no-daemon *> artifacts/manual/build-debug.log
Get-Content artifacts/manual/build-debug.log -Tail 80
```

版本号由 `buildSrc/src/main/java/GitVersion.java` 依据 Git 提交次数与 `version.properties` 历史上限取较大值生成，因此**发布前必须先提交代码**。当前 `VERSION_CODE=60`。

## 使用说明

### 1. 配置规则

进入模块 App →「规则」→ 新增：

| 字段 | 含义 | 取值 |
|---|---|---|
| 申请方应用 | 触发规则的包名 | 任意已安装应用 |
| 录制范围 | 录制源 | 整屏 / 单应用·自身 / 单应用·指定目标 |
| 目标应用 | 仅「单应用·指定目标」需要 | 任意已安装应用 |
| 自动返回 | 临时切回后是否回到原任务 | 继承全局 / 关闭 / 开启 |
| 返回延时 | 自动返回的等待时间 | ≥ 0 ms，`-1` 表示继承 |

规则保存后写入模块 App 私有目录的 `rules.json`，同时 best-effort 同步到 `/data/system/mpfw/`（需 su），供 system_server 直读实时生效。

### 2. 触发录制

由申请方**正常发起**截图或录屏（`createScreenCaptureIntent` → `MediaProjection`）。规则命中时授权弹窗被跳过，系统按规则指定的范围建立录制会话。

### 3. 全局设置

「设置」页提供：

- 后台目标策略（临时切回 / 取消截图）；
- 自动返回默认值与默认延时；
- 界面主题等显示项。

### 4. 生效时机

| 变更 | 生效方式 |
|---|---|
| 规则增删改 | 立即生效（文件同步后 system_server 重读） |
| 模块 App 界面 | 立即更新 |
| Hook 代码更新 / 首次启用 | **手动重启设备** |

## 工作原理

### 模块分布（实验性示意图）

```mermaid
graph TD
    A[模块 App<br/>com.fairyxh.multiprojection] -->|写 rules.json| B["/data/system/mpfw/rules.json"]
    A -->|导出 RuleProvider| C[content://.../rules]
    D[system_server] -->|su 直读| B
    D -->|Provider 兜底| C
    D --> D1[AutoGrantHook]
    D --> D2[MultiSessionHook]
    D --> D3[MultiDisplayRecordingHook]
    D --> D4[TaskFrameHeartbeat]
    D --> D5[ProjectionProcessProtection]
    E[SystemUI] --> E1[RangeChoiceHook]
```

### 注入方式

- 入口类：`com.fairyxh.multiprojection.ModuleEntry`，继承 `io.github.libxposed.api.XposedModule`。
- 入口声明：`app/src/main/resources/META-INF/xposed/java_init.list`（内容即上述类名）。
- 作用域：`META-INF/xposed/scope.list`，仅 `system` 与 `com.android.systemui`。
- 模块元数据：`META-INF/xposed/module.prop`（`minApiVersion=102`、`exceptionMode=protective`、`autoHotReload=false`）。
- 没有 `assets/xposed_init`，也没有 manifest 的经典 Xposed 标记——完全走 libxposed 现代发现机制。

进程级过滤在 `TemplateConfig.shouldHookProcess()` 中执行，显式跳过 `:push`、`:pushservice`、`:gameservice`、`:anticheat`、`:sandboxed_process` 等卫星进程，避免无谓注入。

### 权限模型

模块**不自建特权服务**，全部能力来自两个已获得系统权限的宿主进程：

| 宿主 | 权限来源 | 用途 |
|---|---|---|
| `system_server`（uid 1000） | LSPosed 注入 | Hook `MediaProjectionManagerService`、`ContentRecordingController`、`ContentRecorder`、`ActivityManagerService` |
| `com.android.systemui` | LSPosed 注入 | Hook 授权对话框的选项构造，恢复「单应用」可选性 |

`system_server` 以 uid 1000 运行，**不是 root**，读不到模块 App 的私有目录（`/data/user/0/...` 权限 0600）。因此规则下发走双通道：

1. `su` 把 `rules.json` 复制到 `/data/system/mpfw/`，system_server 直读；
2. 副本不可用时，通过导出的只读 `ContentProvider` 取回 JSON 字符串。

### 关键 Hook 点

| 类 | 方法 | 目的 |
|---|---|---|
| `com.android.server.media.projection.MediaProjectionManagerService$BinderService` | `createProjection` / `getProjection` | 规则命中时跳过授权，直接创建投影 |
| `MediaProjectionManagerService` | `startProjectionLocked` / `stopProjectionLocked` / `isCurrentProjection` | 会话隔离，避免新投影顶掉旧投影 |
| `MediaProjectionManagerService$CallbackDelegate` | `dispatch*` | 按投影过滤回调，避免广播到无关会话 |
| `com.android.server.wm.ContentRecordingController` | `setContentRecordingSessionLocked` | 替换全局单会话语义 |
| `com.android.server.wm.ContentRecorder` | 录制启停 / 帧输出 | 静止画面心跳重建 |
| `android.view.ContentRecordingSession` | 构造 / 字段 | `RECORD_CONTENT_DISPLAY=0`（整屏）、`RECORD_CONTENT_TASK=1`（单应用） |
| `com.android.server.am.ActivityManagerService` / `ProcessList` | oomAdj 相关 | 投屏期间保护申请方进程 |
| `MediaProjectionPermissionDialogDelegate$Companion.createOptionList` | 返回值 | SystemUI 恢复「单应用」选项 |

> 上表类名与方法均来自 `docs/HOOK_POINTS.md` 的本机反编译结论与 `rule/*.java` 的 `Class.forName` 常量（如 `MediaProjectionManagerService`、`ContentRecordingController`）。ColorOS 私有实现与 AOSP 存在差异，其他 ROM 必须重新核对。

### 端到端调用链

```text
第三方 App: createScreenCaptureIntent()
   ▼
SystemUI: MediaProjectionPermissionActivity（规则命中时被跳过）
   ▼
MediaProjectionManagerService$BinderService.createProjection(uid, pkg, type=0)
   ▼
MediaProjection.start(callback) → startProjectionLocked
   ▼
App.createVirtualDisplay(surface) → notifyVirtualDisplayCreated(displayId)
   ▼
ContentRecordingSession（DISPLAY 或 TASK）
   ▼
WindowManagerService.setContentRecordingSession → ContentRecordingController
   ▼
DisplayContent → ContentRecorder → SurfaceControl / SurfaceFlinger
```

模块改造集中在 `MediaProjectionManagerService`（授权与会话表）与 `ContentRecordingController`（多会话语义）。`ContentRecorder` 每 Display 仍是单个镜像 Surface，受 SurfaceFlinger 约束——这也是「同一 Display 多路并行镜像」无法纯 Java 实现的根因，详见 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) 第 7 节。

### 进程保护

`ProjectionProcessProtection` 仅在三个条件同时满足时提升申请方进程优先级：规则命中、已授权、投屏活动。会话停止或进程死亡后立即释放，避免常驻 oomAdj 修改。

## API 参考

模块对外只有一个数据接口：只读 `ContentProvider`。完整契约见 [`docs/API.md`](docs/API.md)。

| 项 | 值 |
|---|---|
| Authority | `com.fairyxh.multiprojection.rule` |
| URI | `content://com.fairyxh.multiprojection.rule/rules` |
| 方法 | 仅 `query`；`insert` / `update` / `delete` 抛 `UnsupportedOperationException` |
| 返回 | 单列表 `json`，一行，内容为规则数组 JSON |
| MIME | `application/json` |

模块**没有**对外广播 Action，也没有 HTTP 路由。

## 配置

### 规则文件 `rules.json`

```json
[
  {
    "appPkg": "<申请方包名>",
    "mode": 0,
    "targetPkg": null,
    "autoReturn": -1,
    "autoReturnDelayMs": -1
  }
]
```

| 键 | 类型 | 取值 | 说明 |
|---|---|---|---|
| `appPkg` | string | 包名 | 规则命中条件，空值记录被跳过 |
| `mode` | int | `0` / `1` / `2` | 整屏 / 单应用·自身 / 单应用·指定目标 |
| `targetPkg` | string? | 包名或 `null` | 仅 `mode=2` 使用 |
| `autoReturn` | int | `-1` / `0` / `1` | 继承全局 / 关闭 / 开启 |
| `autoReturnDelayMs` | int | `≥0` 或 `-1` | 返回延时，`-1` 继承 |

### 模块元数据 `module.prop`

```properties
id=com.fairyxh.multiprojection
name=MultiProjection Framework
version=v0.1.0
versionCode=1
author=<作者>
description=<模块描述>
minApiVersion=102
targetApiVersion=102
staticScope=true
autoHotReload=false
exceptionMode=protective
```

> [!WARNING]
> 签名密钥与口令存放在仓库外的本机密钥目录，通过环境变量 `TEMPLATE_KS_PATH` / `TEMPLATE_KS_PASS` / `TEMPLATE_KEY_ALIAS` / `TEMPLATE_KEY_PASS` 传入构建。**任何情况下不要把 keystore、口令或证书指纹提交进仓库。**

## 项目结构

```text
MultiProjectionFramework/
├── app/src/main/
│   ├── java/com/fairyxh/multiprojection/
│   │   ├── ModuleEntry.java              # libxposed 入口
│   │   ├── Bootstrap.java                # 进程分支初始化
│   │   ├── TemplateConfig.java           # 作用域 / 进程过滤 / 开关
│   │   ├── RangeChoiceHook.java          # SystemUI 范围选择
│   │   ├── Diagnostics.java              # 只读诊断
│   │   ├── rule/
│   │   │   ├── AutoGrantHook.java        # 自动授权
│   │   │   ├── MultiSessionHook.java     # 会话表改造
│   │   │   ├── MultiDisplayRecordingHook.java
│   │   │   ├── TaskFrameHeartbeat.java   # 静止画面心跳
│   │   │   ├── ProjectionProcessProtection.java
│   │   │   ├── RuleProvider.java         # 只读 ContentProvider
│   │   │   ├── RulesConfig.java          # 规则模型 + JSON
│   │   │   └── CaptureSettings.java
│   │   └── ui/                           # 模块 App 界面
│   ├── res/                              # 图标与字符串
│   └── resources/META-INF/xposed/        # java_init.list / scope.list / module.prop
├── buildSrc/src/main/java/GitVersion.java
├── docs/                                 # 架构、Hook 点、适配、验证、风险
├── scripts/                              # 发布构建、调试构建、真机自检
├── tests/                                # host-stubs + Java/文档/工具测试
├── tools/                                # 逆向辅助脚本
├── artifacts/                            # 构建产物（默认不提交）
└── version.properties
```

## 常见问题

**Q：规则已保存，但授权弹窗仍然出现。**
依次检查：作用域是否包含「系统框架」；是否在改规则后**重启过设备**（Hook 代码更新需重启）；`/data/system/mpfw/rules.json` 是否成功写入（需 su）；日志 tag `MPFw` 是否有规则解析失败。

**Q：目标应用在后台时截出来是黑屏。**
单应用录制依赖目标任务处于可捕获状态。请开启「临时切回」策略，并留出足够的返回延时；申请方的截帧时机也会影响结果。

**Q：两个应用同时整屏录制就卡死。**
这是已知发布阻断项，见 [`docs/HANDOFF_2026-10-27.md`](docs/HANDOFF_2026-10-27.md)。当前请避免「多个整屏规则交替截图」。

**Q：单应用规则的目标应用被卸载了会怎样？**
本次录制直接失败，**不会**回退整屏。这是刻意的安全设计，避免把用户不想暴露的画面录进去。

**Q：为什么 `minSdk` 是 28 而 `compileSdk` 是 37？**
`compileSdk` 是构建期要求（用到 API 37 的类），`minSdk=28` 对齐 Vector / LSPatch 的 Android 9 运行时下限。

## 贡献

- 提交前先读 [`docs/ADAPTATION.md`](docs/ADAPTATION.md)：不同 ROM 的 `MediaProjectionManagerService`、`ContentRecordingController` 实现差异很大。
- Hook 点变更必须同步更新 `docs/HOOK_POINTS.md` 与 `docs/ARCHITECTURE.md`。
- 运行 `tests/` 下的 Java 与文档测试；`scripts/run-device-self-test.ps1` 提供真机自检入口。
- 不要把 `artifacts/`、日志、密钥文件提交进仓库。

## 许可证

CC BY-NC-ND 4.0（见仓库根目录 `LICENSE`，SPDX：`CC-BY-NC-ND-4.0`）。

该许可禁止商业使用与演绎作品。若你计划提交改进，请先确认许可条款是否允许；本项目按现状分发，不提供任何担保。

> 本项目涉及系统级 MediaProjection 改造。请仅在自有设备与已授权环境中使用；因绕过系统录屏授权提示所产生的合规责任由使用者承担。
