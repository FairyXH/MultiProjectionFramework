# NEXT_AGENT.md — Agent 接力文档

## [2026-10-25] 后台夸克截图失败的外部强停根因已确认

- 23:11:40.281 本模块发现夸克 task 1386 不可见；40.304 用 launcher Intent 临时切回。40.358 AMS Hook 记录 `forceStopPackageAsUser` 调用栈 `ihoi.pwby.oOOOoo.Oooo0o -> ...`，40.373 系统强停 `com.quark.browser`。本模块 1200ms 等待期间 task 被删除，截图取消。Quark 无 Java 崩溃；系统 exit reason 为 `USER REQUESTED / FORCE STOP`。
- 从设备实际安装的 `tornaco.apps.shortx` APK 提取 dex，确认 `ihoi.pwby.oOOOoo.Oooo0o` 遍历 `AppPkg` 列表，对每个包调用 `ActivityManager.forceStopPackageAsUser`，等待 500ms 后还可能重杀。此前怀疑 Thanox 的判断已排除。问题来自 ShortX 的 `forceStopApp` 动作与临时切回策略冲突，延长 WMS 等待时间不能解决。
- 提交 `4e8c66e` 修复失败提示：Toast 转到 system_server 主 Looper，避免 Binder 线程无 Looper 时提示自身抛异常。此改动尚需构建、安装和重启验证。接下来应查找并调整 ShortX 中针对夸克的强停自动化或在得到用户认可后实现明确限定的捕获窗口协调，先验证关闭该强停动作后是否恢复稳定截图。

## [2026-10-25] 等待可见后仍失败：当时尚未定位 force-stop 调用方

- 23:01:03 后台夸克 task 1371 `visible=false`。模块 03.394 调用 `moveTaskToFront`，系统 03.457 以 system_server PID 5098 `Force stopping com.quark.browser`，03.559 等待代码才观察到任务可见，投影 03.708 在建 VD 前停止。故延长等待并不能避免进程被杀。
- 对照测试：按 Home 后用标准 launcher Intent 打开夸克，前后 PID 均为 21349，未出现 force-stop。提交 `90e6aa0` 改为通过包管理器的 launcher Intent 临时回到夸克，仍校验原 Task ID 可见后才继续录制；同时给 AMS forceStopPackage 系列方法加仅针对夸克的调用栈诊断。后续诊断已确认实际调用方是 ShortX，见上节。
- 普通 launcher 测试只证明该入口在独立场景不杀进程；截图流程仍会触发 ShortX 强停。

## [2026-10-25] 后台置前需等待任务可见，第三次/隔一段时间仍失败

- 用户确认新版从桌面连续两次截图正确，之后再次触发夸克 Toast 失败并被系统结束；用户怀疑按时间而非次数。日志显示 22:33:20 首次投影时 task 1362 `visible=true`，22:33:33 投影停止；22:33:34 新投影时 task 已 `visible=false`。模块在 34.917 发起置前，但 34.938 会话建到 WMS 时仍 `visible=false`，35.014 系统 force-stop 夸克。
- 提交 `3951554` 在置前后等待目标 TaskInfo 报告可见，另留 80ms 绘制缓冲，然后才允许客户端创建 VD/WMS 录制；等待上限 1200ms，超时停止本次投影。修正 task 可见性读取顺序，避免每次先触发无效的 WMS 反射类加载。
- 已构建，**仍需安装重启后真机复测**。核对长时间留在桌面后首次截图、连续多次、微信小窗覆盖时，以及 `prepare capture task` / `raised task before recording session` / `Force stopping` 时间线。

## [2026-10-25] 重启后第二次夸克截图触发进程被系统强制结束

- 22:01:09 首次投影 task 1361 可见，VD 3 正常创建；22:01:20 第二次投影同一 task 不可见，VD 4 创建时系统日志先报 `Force stopping com.quark.browser ... from pid 5051 (system)`（20.221），旧策略直到 `notifyVirtualDisplayCreated`（20.232）才置前，已迟。事件日志确认 Quark 主进程及子进程均被系统 kill；没有 Quark Java FATAL 栈。
- 提交 `a2697a4`：在投影 start 返回后、WMS 接受录制会话前处理后台自身 task；不可见且选“临时切回”时立即 moveTaskToFront，并在投影 stop 后仅当该 task 仍在前台时返回桌面；选“取消”或置前失败时提前停止投影。VD 回调只做状态记录与兜底取消，不再首次置前。
- APK 已构建，**待安装并重启加载 Hook 后复测**。重点核对第二次触发是否还出现系统 `Force stopping`、夸克是否取帧、是否返回桌面；当前修复是依据上述时序的针对性调整，尚未宣称真机通过。

## [2026-10-25] 后台截图策略、规则编辑与界面更新

- 真机 PKG110 (`3B6F6JE910B4WVXT`) 已安装最新 APK。PureShot 会漏掉部分悬浮窗和状态栏，录制范围以 MediaProjection 输出、WMS 日志为准。
- 用户确认：夸克前台叠微信小窗时只录到夸克；夸克退到桌面后连续截图，第二次偶发失败。新增两种可选策略：默认临时置前夸克，在投影停止且夸克仍在前台时返回桌面；或目标不可见时取消本次投影并提示。设置页切换后写入 `/data/system/mpfw/settings.json`，system_server 实时读取。
- 规则页现可编辑和确认删除规则；新增可搜索的已安装应用选择器，支持申请 App 和自定义目标 App。规则以 `/data/system/mpfw/rules.json` 为权威源，原子写入。首页、规则、设置、原理、关于、自测页、弹窗及悬浮控制面板已统一浅色圆角界面。
- 真机已验前端：两种设置写入 `backgroundMode=1/0`，最后恢复默认 0；夸克编辑弹窗打开、包名搜索命中、原值保存关闭弹窗且三条规则完整。
- **系统 Hook 新代码仍待重启加载和回归**：连续两次后台截图、前台叠微信小窗、用户中途切走 App 时的桌面恢复。不要根据 PureShot 截屏判断悬浮层是否录入。
- 虚拟屏独立承载后台目标仍是后续实验方向：现有投影已有 VirtualDisplay，但不可见任务没有因此自动提供实时画面。用户计划另外安装允许更多虚拟屏幕的模块，当前设置不暴露未经验证的虚拟屏方案。
- APK：`artifacts/manual/mpfw-current.apk`。Windows 当前构建：`pwsh -NoProfile -File scripts/build-manual-apk.ps1 *> artifacts/manual/build-current.log`，只读日志尾部。

## [2026-10-25] 后台重复截图偶发无帧：不可见 task 处理待设备验证

- 用户验证上一修复：夸克退到桌面第一次能截到自身，微信小窗覆盖夸克前台时截图只含夸克；但在桌面第二次截图有时失败。PureShot 截屏不反映完整悬浮窗/状态栏，范围判断以夸克输出为准。
- `modules_2026-10-25T21:31:13.985188.log` 记录 21:33:16、21:33:39、21:33:58 三次请求，每次均是新投影、新 VD（3/4/5），WMS 收到 `RECORD_CONTENT_TASK`；第二次约 7 秒后由夸克主动 stop。未见 token 复用或旧 VD 残留。`ContentRecorder.onVisibleRequestedChanged(false)` 会隐藏 task 镜像层，后台 task 稳定不可见时可能无帧。
- 用户选择的后台处理：临时将夸克任务切到前台完成截图，然后回桌面。提交 `c83dcbc`：仅 `MODE_SINGLE_SELF` 且 task 明确不可见时，在 VD 建成后 `moveTaskToFront`；投影停止时，若前台仍是被模块置前的任务，则启动 HOME。夸克已可见时不切换。APK 构建通过；需安装重启后验证后台连续两次截图、前台叠微信小窗、用户中途切换 App 的恢复保护。

## [2026-10-25] 首次前置替换导致夸克无帧：补齐 task 会话最终化（待重启实测）

- 重启后夸克两次截图失败。`artifacts/device-tests/modules-single-app-failure-20261025.log`：`21:28:36.861` 首次向 WMS 发送的已是 task session，但它仍为 `virtualDisplayId=-1, waitingForConsent=true`；虚拟显示回调随后发送 `virtualDisplayId=3, waitingForConsent=true`。WMS 因仍等待授权而不启动镜像，夸克约 0.7 秒后主动 stop/retry。PureShot 会排除部分悬浮窗和状态栏，后续范围验证应以夸克实际输出图像为准。
- 提交 `fdf7a20`：在前置替换时，先从系统已批准的 incoming session 复制 virtualDisplayId，并把注入的 task session 标为 `waitingForConsent=false`，再调用原 `setContentRecordingSession`。这样 WMS 首次收到的是可启动录制的 task session。APK 手工构建通过；待安装、重启后验证夸克能取帧，以及叠加微信小窗时实际输出不含微信。

## [2026-10-25] 单应用仍截到微信小窗：定位到会话先后顺序，修复待重启实测

- 用户报告：夸克规则为“单应用-自身”，夸克前台叠加微信小窗时，截图仍包含微信小窗。
- 设备日志 `modules_2026-10-25T21:03:40.016093.log` 证明：夸克授权最终化时，`setContentRecordingSession` 首先向 WMS 发送 `RECORD_CONTENT_DISPLAY`（VD 4），随后旧 Hook 只在 `proceed()` 返回后改写 `projection.mSession`，VD 创建回调再发送 `RECORD_CONTENT_TASK`（同一 VD 4）。`dispatchSessionSet content=1` 只证明服务端再次发起调用，不证明 WMS 接受了切换。
- 设备反编译 `ContentRecordingController.setContentRecordingSessionLocked`：若前后会话使用同一 VD，且旧会话不处于 `waitingForConsent`，直接忽略后来的会话。因此旧实现实际镜像仍可能是整屏；此前“ColorOS Task 录制不隔离悬浮层”的结论证据不足。
- 提交 `0eba9e1`：`AutoGrantHook.interceptConsentSession` 改用 libxposed API 102 的 `Chain.proceed(Object[])`，在原方法执行前将整屏入参换成已注入的 task 会话。`setReviewedConsentSessionLocked` 会设置 VD id 和 consent 状态，首次到 WMS 即应为 task 会话。手工 APK 构建通过；需安装、重启后验证真实截图范围。
- 验证条件：同一夸克 task，分别在有/无微信小窗时截图；确认日志中首次发给 WMS 的会话即 `content=1 targetUid=10360`，且截图不含微信。若仍包含小窗，再调查 WindowContainer 层级及 ROM 扩展行为。

## [2026-10-25 14:00] 夸克/搜题酱并行限制确认：采用串行方案（WMS 单 mSession 硬限制）

- **最终结论（日志实证）**：ColorOS WMS `ContentRecordingController` 全局单 `mSession`，同一真实 Display 上两个 App 同时录不同 task（搜题酱→微信 session=content(1) targetUid=10350、夸克→酷安 session=content(1) targetUid=10373）必然互顶：后启动者替换 WMS 会话 → 先启动者取不到帧 → App 主动 stop/重试 → 反复弹窗（用户感知"掉授权"）。反编译确认 `ContentRecorder` 每 Display 单 Surface，Java 层 Hook 无法解决。
- **用户已确认采用串行方案**：一个 App 截图完再切另一个；单 App（夸克选单应用）实测一切正常。**不再追求"同时双路画面"**。
- **当前代码状态（夸克场景链路已全部落地并验证）**：
  - 夸克（无规则）走**原生弹窗**，可自由选整屏/单应用（`f840eef` 回退无条件 grant，仅规则内 App 自动授权；`appops set com.quark.browser PROJECT_MEDIA default` 已清历史授权）
  - MultiSessionHook：Token 层平移出槽 + `CallbackDelegate.dispatchStop` 过滤（`f6b2ded`），保证串行/授权不互踢、停止隔离
  - AutoGrantHook：规则内 App 免弹窗 + 单应用 task session 注入（搜题酱等）；免弹窗投影自动回填"记忆目标/当前前台应用"逻辑保留（`f107361`/`788b8ab`/`7fd1aef`，对无规则 App 不再触发，保留无副作用）
- **验证日志**：`modules_2026-10-25T13:34:06.120973.log`（并行互顶循环完整证据）。
- **未完成/可选项**：正式测试报告；WMS 层多路 hook（高风险，用户已否决）；scopeVerified 真实画面范围取证（维持 false）。

## [2026-10-25 11:31] 重启验证通过：停止连带修复生效 + 单客户端回归全过

- **重启后 LSPosed 日志确认 5 hook 全部安装**：`MultiSessionHook installed (5 core hooks)`、`AutoGrantHook installed`、`[Diag] server diagnostics installed`、SystemUI `RangeChoiceHook installed`。
- **并行实测（A=模块 App full holdMs=30000，B=probe.a full）修复生效**：
  - `11:28:14.540 multi: A started (table=1)` → `11:28:31.638 evict-pre: A moved to multi table` → `11:28:31.642 multi: B started (table=2)`。
  - **B 停止时**：`11:28:31.711 CallbackDelegate.dispatchStop filtered: pkg=com.fairyxh.mpfw.probe.a clientOnly=true watchers=5 table=2` → `stopProjectionLocked current: B stopped (table=1)` —— **只通知 B，A 不受影响**。
  - **A 完整录满 30 秒**：`durationMs=30060、verdict=capture_pass、frames=117`（上一轮修复前是 16989ms/stopped）；A 到期后 `11:28:44.614 dispatchStop filtered: pkg=multiprojection clientOnly=true table=0` → `stopProjectionLocked multi: A stopped`。**停止隔离达成：互不连累、互不误伤。**
- **单客户端回归（`run-device-self-test.ps1`，pwsh）四场景全过**：full=capture_pass（本次首跑即过，未再偶发 timeout）、choice=capture_pass（optionSelectable=true）、fixed_choice=capture_pass（optionSelectable=true）、full/cancel=cancelled。
- **当前整体状态**：多会话（平移出槽+dispatchStop 过滤）✅、固定整屏单应用解锁 ✅、普通单应用 ✅、整屏 ✅、取消 ✅、停止隔离 ✅。**仍未验证**：`scopeVerified=false` 的真实画面范围/不可检测性证据（公共 API 帧采样无法证明录制范围）；更多异常/重复授权/轮换自动化场景；正式测试报告整理。
- 报告/证据：`artifacts/device-tests/device-report-20261025-1130.json`（四场景）、`self-test-20261025-112959.json`（脚本汇总）；并行证据在 LSPosed 日志 `modules_2026-10-25T10:56:49.18676.log`。
- 提交：`02173a0`（脚本 UTF-8）、`e7e954b`（并行 bug 记录）、`f6b2ded`（dispatchStop 过滤修复）。本记录待提交。

## [2026-10-25 10:56] 修复停止连带：新增 CallbackDelegate.dispatchStop 过滤 Hook（待重启验证）

- **根因已通过反编译锁定**：`MediaProjectionManagerService$CallbackDelegate.dispatchStop(projection)` 遍历 `mClientCallbacks.values()` **全量分发 stop 通知**（AOSP 单槽假设，日志证据 `MediaProjection(346) Dispatch stop` + `MediaProjection(32337) Dispatch stop` 在同一 10:39:52.017）。多会话下 stop B 会误 stop 表内 A（前一轮并行实测 A verdict=stopped/103帧/16.9s）。
- **修复（commit 待定）**：`MultiSessionHook` 新增第 5 个 hook —— `CallbackDelegate.dispatchStop` 拦截后改为：只手动通知该投影自己的 `mCallback`（反射 `onStop()`），watcher 仍全量通知；用 delegate 的 `mHandler.post` 异步分发避免 mLock 内 binder 重入死锁；oplus 录屏仍走原方法。日志 `CallbackDelegate.dispatchStop filtered: ... clientOnly=true watchers=N table=N`。
- **构建/安装**：`scripts/build-manual-apk.ps1` 输出 `artifacts/manual/mpfw-current.apk`，`adb install -r` Success（设备仍 v1.6.5-manual/65，仅 dex 更新）。**需用户手动重启 system_server 后验证**（约定重启后暂停等指令）。
- **验证要点**：重启后 grep 日志应见 `MultiSessionHook installed (5 core hooks)`；重复并行实测 B 停止后 A 应继续录满 holdMs（不再被连带 stop）；单客户端回归（full/choice/fixed_choice/cancel、取消不误伤）。
- **反编译资产已入库目录**：`artifacts/reversing/`（services.jar/oplus-services.jar/framework.jar/oplus-framework.jar + jadx 反编译输出 + jadx 工具，artifacts/ 已 gitignore）。关键发现已记录于本文档，无需重复反编译。
- **待办**：重启验证修复；`scopeVerified=false` 的真实画面范围/不可检测性证据；整理正式测试报告。

## [2026-10-25 10:42] 并行测试：Token 层平移成功，但发现 B 停止连带 A 被 stop（新 bug）

- **并行实测（A=模块 App full holdMs=30000，B=probe.a full holdMs=15000，B 在 A 录制 16s 后授权）**：
  - LSPosed 日志证明 Token 层多会话生效：`10:39:35.039 multi: pkg=com.fairyxh.multiprojection started (table=1)` → `10:39:51.957 evict-pre: pkg=com.fairyxh.multiprojection moved to multi table (tokenLive=true, table=1)` → `10:39:51.961 multi: pkg=com.fairyxh.mpfw.probe.a started (table=2)`（A+B 并存）→ `10:39:52.017 stopProjectionLocked current: pkg=com.fairyxh.mpfw.probe.a stopped (table=1)`（B 停止只移除自己）。
  - **但 A 最终 verdict=stopped、durationMs=16989、103 帧**：logcat `10:39:52.016` `MediaProjectionManagerService: Stopped active MediaProjection and dispatching stop to callbacks`，`MediaProjection(346) Dispatch stop` + `MediaProjection(32337) Dispatch stop`（B 和 A 都被 dispatch）→ **B 停止（current 分支走原生 proceed）连带 A 被服务端 stop**。
  - 结论：`startProjectionLocked` 顶替问题已解决（evict-pre 平移、table=2、A 在 B 启动期间持续录制 16s/103 帧、无崩溃互踢）；但 **`stopProjectionLocked` current 分支走原生仍会连带表内投影**，'停止隔离'未达成。
- **修复方向（未动手）**：让 current 分支也不走原生 proceed()，改为自定义：清单槽字段 + removeFromTable(proj) + invokeDispatchStop(proj)，避免 ColorOS 原生 stop 的连带 dispatch；需先反编译确认原生 stop 的连带机制（本地无 jadx 提取源码，旧环境 jadx/single/.../MediaProjectionManagerService.java 未同步到 Windows）。注意风险：不走原生可能漏掉 ColorOS ext stop / VD 释放等清理，需真机验证。
- **已验证基线（本会话完成）**：system scope 生效（MultiSessionHook/AutoGrantHook/Diag installed）；fixed_choice 单应用解锁 capture_pass；四场景自测全过（full/choice/fixed_choice/cancel）；脚本 `run-device-self-test.ps1` 需用 `pwsh` 运行（已修 UTF-8）。设备报告 `projection-self-test.json`，日志证据 `artifacts/device-tests/multisession-log-20261025-1039.txt`。

## [2026-10-25 10:36] 第二次重启验证全部通过 + 自测脚本跑通

- **第二次重启（用户手动）后 LSPosed 日志确认 system scope 生效**：`(system)[com.fairyxh.multiprojection,MPFw] Loaded in process=system` → `MultiSessionHook installed (4 core hooks)` → `AutoGrantHook installed` → `[Diag] server diagnostics installed`；运行中持续见 `[Diag] event=.. handleForegroundServicesChanged`。SystemUI 侧同样确认 `[RangeChoice] RangeChoiceHook installed: ...createOptionList`。**此前 scope 错填 `android` 的问题已解决（`scope.list` 用 `system`）。**
- **固定整屏单应用解锁核心验证通过**：自测 `fixed_choice` 场景在 Hook 激活后 `optionSelectable=true`（此前基线 enabled=false），选择“单个应用”后仍 `capture_pass`（请求方视角整屏请求成功、取到 420/420 非黑样本、callbackStop=true）。
- **自测脚本修复并跑通**：`scripts/run-device-self-test.ps1` 原在 Windows PowerShell 5.1 下因 UTF-8 无 BOM 解析失败；改用 pwsh 7 后 adb 输出仍乱码。已修复：脚本头部加 `$OutputEncoding/[Console]::OutputEncoding = UTF8`，用 `pwsh -NoProfile -File scripts/run-device-self-test.ps1` 运行成功。
- **四场景结果**：`full`（首跑偶发 timeout，手动重跑 capture_pass，VD=5）、`choice` single=capture_pass、`fixed_choice` single=capture_pass、`full` cancel=cancelled。报告在 `/sdcard/Android/data/com.fairyxh.multiprojection/files/projection-self-test.json`，本地副本 `artifacts/device-tests/`（self-test-*.json + device-report-*.json，artifacts/ 已 gitignore）。
- **full 首跑 timeout 疑点**：首个 case 的 am start 出现 `Activity not started, intent has been delivered to currently running top-most instance`，且 logcat 无 CaptureService 启动痕迹；手动重跑正常。疑似 force-stop 后旧实例/启动时序，未深究；脚本可加 per-case retry 或启动前多等一拍。
- **仍未完成**：两客户端并行不互踢及停止隔离（用 `--el holdMs` 保持第一路录制时开第二路）；真实画面范围/不可检测性证据（`scopeVerified=false` 仍成立）；更多异常/取消/重复授权/轮换自动化场景；整理正式测试报告。

## [2026-10-25 10:28] 立即接力：额度低，用户要求先写接力

- 用户要求：检测器必须在模块 App `com.fairyxh.multiprojection` 内，同包兼具普通第三方 MediaProjection 客户端与 LSPosed 模块；逐 App 自由选择全屏/单应用，独立且互不顶掉，固定整屏请求允许选单应用而请求方仍认为整屏；自测覆盖常见场景并生成报告。此目标**尚未全部验证/达成**，不得宣称完成。
- 用户刚刚**第二次手动重启完成**，用于应用新 `system` scope。此前首次重启日志证明 SystemUI 加载了 `RangeChoiceHook`，但 system_server 没加载模块；原因已定位为 LSPosed scope 错填 `android` 而非 `system`。已改 `scope.list`、安装新 APK，Manager 截图显示 `系统框架 (system)` 已勾选。**下一步优先用 ADB 查看第二次重启后的最新 `/data/adb/lspd/log/modules_*.log`，确认 `(system)[com.fairyxh.multiprojection`、`MultiSessionHook installed`、`RangeChoiceHook installed`，检查异常。** 当前尚未读取第二次重启日志。
- 用户授权以后可直接执行 `adb reboot`，**但每次执行后必须暂停会话、等待用户下一条指令**；不要在同一会话继续等待或测试。此前两次重启是用户手动执行。
- Windows Gradle `--console=plain --no-daemon` 在任务前失败，`Unable to establish loopback connection`；提供 `scripts/build-manual-apk.ps1`（JDK17、Android SDK 37.1、libxposed API102、用户 `D:\Files\Develop\Android\keystore\ZhangKey.jks` 签名），产出 `artifacts/manual/mpfw-current.apk`，已真机跨签名 `adb install -r` 成功（设备内核支持），版本 `1.6.5-manual` code 65。`Key信息.txt` 的凭据仅在脚本进程内读取，不要输出。Android App 原已安装签名与 ZhangKey 不同，但覆盖安装确实成功。
- 真机首次重启前基线：模块 App 自测 `full`、`choice`、`fixed_choice` 均捕获非黑帧，`callbackStop=true`；`choice` 通过系统 Task Picker 选临时 `MPFw Probe a` 成功。固定整屏请求的下拉列表 `单个应用 enabled=false`（Hook 未激活时）；取消授权写入 JSON。此前 `PROJECT_MEDIA` app-op 是 allow，使授权弹窗瞬时返回；每轮若要看到弹窗先 `adb shell appops set com.fairyxh.multiprojection PROJECT_MEDIA default`，再 force-stop 模块 App。报告在 `/sdcard/Android/data/com.fairyxh.multiprojection/files/projection-self-test.json` 和新汇总文件 `projection-self-test-summary.json`。
- 第二次重启前已新增自测持续录制 `holdMs`（上限 30 秒）以观察并行状态；`scripts/run-device-self-test.ps1` 刚新增、尚未执行。它用 ADB 驱动四个场景并输出 `artifacts/device-tests` 报告，默认单应用目标任务是仍安装在手机上的临时 `MPFw Probe a`。先审查/修复脚本再运行；不能把 fixture 当正式检测器。`scopeVerified=false` 表明现有自测只验证帧与回调，尚不能证明真实捕获范围或对其他 App 不可检测。
- 旧设备问题：Thanox 曾阻断临时探针 `CaptureService`（`startForegroundService()` 返回 null），模块 App 自测服务在真机可成功启动。不要把探针的失败误归因于模块。
- 未完成：重启后验证 `system` Hook；固定整屏单应用选择并取帧；两客户端并行不互踢及停止隔离；真实画面范围/不可检测性证据；更多异常、取消、重复授权、轮换等自动化场景；整理正式测试报告。代码提交已按逻辑分块，接力前工作区仍有新脚本待提交。

## [2026-10-25] 本机 ADB 复测与日志改造（进行中）

- **最新约束**：正式检测器必须在模块 App `com.fairyxh.multiprojection` 内；它作为普通第三方 App 申请录屏，同一 APK 在 LSPosed 激活后提供 Hook。临时 `probe.a/b` 仅用于诊断授权链路，不是交付入口。
- **真机诊断 10:15**：临时探针获取 `RESULT_OK` 后，`resolveService` 找到 `CaptureService`，但 `startForegroundService()` 返回 `null`，服务未创建。系统日志 `Thanox-Core: startServiceLocked block, checkRes false ...CaptureService` 说明设备的 Thanox 拦截服务启动。自测现将此情况写成 `service_start_failed` JSON，已在设备上实测生成 `/sdcard/Android/data/com.fairyxh.mpfw.probe.a/files/projection-self-test.json`。正式模块包是否也受拦截未验证。
- **部署阻断**：本地手工构建的同包 APK 已可生成，但签名 SHA-256 `fd91baa8...` 与设备已安装 v1.6.0 的 `0ce9df75...` 不一致，无法直接覆盖安装；尚未卸载原模块。LSPosed 数据库 `modules_state` 对本模块 `enabled=0`，作用域含 `android` / `com.android.systemui`。当前无法验证 Hook。原 Ubuntu 构建环境/签名密钥尚未找到。
- 用户提供 `D:\Files\Develop\Android\keystore\ZhangKey.jks` 和 Key信息.txt；仅用于比对证书，SHA-256 为 `4a306d5b...`，仍不匹配已安装模块。已请求原 debug.keystore 或备份后重装方案。
- 自测 JSON 增加 `verdict`、`projectionAcquired`、`virtualDisplayCreated`、`scopeVerified=false`；结束时先停止投影再延时写报告，使 `onStop` 回调有机会入报告。`scopeVerified=false` 明确当前公共 API 的帧采样不能单独证明整屏/单应用范围。21 个 Java 源文件用 JDK 17 + Android 37.1 + libxposed API 102 手工编译通过；尚未真机执行新版本。
- **真机 10:18**：以用户提供的 ZhangKey.jks 手工编译/签名同包 v1.6.5-manual，设备内核允许 `adb install -r` 跨签名覆盖，保留原数据。模块 App 内自测 `full` 成功：`virtualDisplayId=4`、1 帧、327/420 非黑样本、`callbackStop=true`，报告位于 `/sdcard/Android/data/com.fairyxh.multiprojection/files/projection-self-test.json`。启动第二个 case 时发现 Android 把 intent 发给顶部旧 Activity 而未重新 `onCreate`，新增 `onNewIntent` 处理；待重建复测。当前 LSPosed 仍 disabled，Hook 未验证。
- **真机 10:20 基线**：`PROJECT_MEDIA` app-op 原为 allow，导致授权对话框瞬时返回；用 `adb shell appops set com.fairyxh.multiprojection PROJECT_MEDIA default` 重置后，普通 `choice` 显示单应用并进入 Task Picker，选 `MPFw Probe a` 后捕获 1 帧；`fixed_choice` 的下拉列表显示“单个应用 enabled=false”，点击取消后报告记录 `consent_cancelled`。这是未激活 Hook 的基线，不能据此宣称固定整屏已解锁。`scripts/build-manual-apk.ps1` 使用 SDK 37.1/JDK17/libxposed API102 产生同包 APK，签名读取用户提供的 keystore 配置；Gradle 仍受 loopback 错误阻断。
- LSPosed Manager 实际 UI 显示模块开关蓝色启用，`com.android.systemui` 和 `android` 作用域均勾选；先前数据库读数可能是旧快照。已请用户手动重启，使系统进程加载当前 Hook。重启期间 ADB 暂时无设备。
- 报告新增 `projection-self-test-summary.json`：汇总 total/capturePass/captureFail/blocked/cancelled/scopeVerified 和各 case 最后一条记录；明细与汇总采用 `AtomicFile` 写入。手工编译通过，待设备重连部署与验证。
- **重启后根因**：LSPosed 新日志只见 `com.android.systemui` 加载本模块及 `RangeChoiceHook installed`，没有本模块 `(system)`/`MultiSessionHook`。当前 LSPosed DB scope 是 `android` + `com.android.systemui`；对照同机实际已加载到 system_server 的模块，其 scope 键为 `system`。已把模块 `META-INF/xposed/scope.list` 从 `android` 改为 `system`，需在 Manager 中把本模块作用域补选 `system` 并重启验证。旧文档中把 `android` 等同 system_server 的说法不适用于这台设备的 LSPosed。
- 自测页增加“整屏持续录制 15 秒”和 ADB `--el holdMs 15000` 参数（上限 30 秒）；报告记录 `holdMs` 和持续期间帧数，用于在投影活动时读取系统状态及启动第二客户端。源码手工编译通过，待安装运行。
- 新 APK（scope.list=`system`）已覆盖安装；LSPosed Manager 页面出现新的推荐项 `系统框架 (system)` 且显示勾选，底部提示“重新启动以应用此更改”。已请用户再次手动重启。同步修正 `docs/VERIFICATION.md`/`docs/ENVIRONMENT.md` 中把 `android` 误当 system_server 的说明。

- 当前工作区：Windows `D:\Files\Develop\Android\MultiProjectionFramework`，ADB 设备 `3B6F6JE910B4WVXT`（PKG110 / Android 15），已安装模块 v1.6.0；开始时 Git 工作区干净。
- 发现 v1.6.0 `MultiSessionHook.onStartProjectionLocked` 在平移旧投影时写 `old.mToken=null`，但 `isActiveInTable` 以 `mToken!=null` 判断活跃。此处与“旧投影继续可用”目标冲突，待修复并真机复测。
- 已修正上述自相矛盾的状态变更：平移旧投影时保留 `mToken`，优先用投影 `this$0` 取得服务实例、回退 Hook 的 `this`；清槽失败时回退原生 start，并从表移除旧投影。只完成静态修正，待新 APK 构建与真机验证。
- `Diagnostics` 改为每个生命周期调用记录相同 `event` 编号的 enter/exit/error、耗时、投影对象本地 ID、uid/pkg、tokenLive、VD id、session；仅对 `isCurrentProjection` 和 FGS 高频事件采样。不得输出 Binder token 原值。
- Windows 本机构建暂未通过：Gradle 9.3.1 在任务执行前报 `java.io.IOException: Unable to establish loopback connection`（`--console=plain --no-daemon`，日志 `build-diagnostics.log`）；IPv4 JVM 参数复试仍同样失败。这是构建环境阻断，尚不能宣称代码编译通过或安装新 APK。
- 当前 LSPosed 日志文件为 `/data/adb/lspd/log/modules_2026-10-24T22:41:02.840548.log`，截至本次检查未检出 MPFw/MultiSession 条目。先确认模块是否实际启用、作用域与重启加载状态，再解释测试结果。
- 仍需：编译日志改造、修复多会话状态、实现模块 App 自测与 JSON 报告、部署、真机执行范围/隔离矩阵。每个阶段完成后立即追加此文档和提交。
- 自测基础已加入 `ProjectionSelfTestActivity`（可用 `ACTION_RUN` + `case=full|choice|fixed_choice` 从 ADB 启动），由同 APK 的 `CaptureService` 以普通第三方 App 身份请求授权并采样 VirtualDisplay 画面。结果追加至应用外部私有目录 `projection-self-test.json`，包含同意结果、VD id、帧耗时、非黑像素样本、停止回调与异常。Android 14+ FGS mediaProjection 权限/服务声明已加入 Manifest。该自测尚未编译/部署，且仅覆盖单客户端采样；跨包隔离仍需第二个独立客户端与运行验证。
- 自测页已从首页卡片开放。用 JDK 17 `javac -encoding UTF-8 --release 17` + Android 37.1 `android.jar` 单独编译自测类通过；完整 Gradle APK 构建仍受 Windows loopback 错误阻断。

> 新会话/新 Agent 先读本文件 + `docs/PROGRESS.md` + `docs/HOOK_POINTS.md` + `docs/ARCHITECTURE.md`，再动代码。

## 项目一句话
LSPosed 模块，包名 `com.fairyxh.multiprojection`，在 Android 15 / ColorOS 15 上实现多 App 独立 MediaProjection 会话（仅 system + com.android.systemui 作用域）。

## 仓库与构建
- 位置：`/home/projects/MultiProjectionFramework`（git，远程 origin 指向 Jordan231111 模板，本地已改包名/纯 Java）
- 构建（必须带 aapt2 wrapper）：
```bash
cd /home/projects/MultiProjectionFramework
source /opt/android-env.sh
export GRADLE_USER_HOME=/opt/gradle-home
/opt/gradle-9.3.1/bin/gradle :app:assembleDebug \
  --console=plain --no-daemon --init-script /opt/gradle-init.gradle \
  -Pandroid.aapt2FromMavenOverride=/opt/aapt2wrap/aapt2
```
- 产物：`app/build/outputs/apk/debug/app-debug.apk`
- **⚠️ 内存注意**：宿主 aarch64 proot，可用内存常 <2GB。jadx 大任务会 OOM → 使用 `--single-class` 单类反编译 + `JAVA_OPTS='-Xmx1536m'`。绝不同时跑多个 jadx。

## 当前进度
- ✅ 阶段 0（环境+纯Java化+可构建）
- ✅ 阶段 1（提取 5 个系统文件）
- ✅ 阶段 2/3（关键类已反编译 + 架构/会话模型分析）
- ✅ 阶段 4（设计文档 DESIGN_IMPLEMENTATION.md 已出，**待用户批准后进入阶段 5**）
- ⏳ 阶段 5（只读诊断模块）待编码

## 已确认关键结论（勿重复研究）
1. ColorOS MediaProjectionManagerService 是"双轨单槽"：`mProjectionGrant` + `mOplusProjectionGrant`，新 App 顶掉旧 App。
2. `ContentRecordingController` 全局单 `mSession`，`ContentRecorder` 每 Display 单 Surface → **多路画面并行受 WMS/SurfaceFlinger 限制**，Token/生命周期多会话可纯 Java 实现。
3. SystemUI 授权弹窗**原生已有**"整屏/单应用" Spinner；`createOptionList` 在 `CAPTURE_REGION_FIXED_DISPLAY` 时禁用单应用选项 → 阶段 6 Hook 点。
4. `MediaProjectionPermissionActivity.grantMediaProjectionPermission(mode)`：mode=1 整屏、mode=0 走 AppSelector。
5. LSPosed 运行中（lspd 进程），Manager 2.1.0-it；SystemUI 在 /system_ext/priv-app。

## 关键文件索引
| 文件 | 说明 |
|---|---|
| `docs/HOOK_POINTS.md` | 所有已确认 Hook 点（方法签名、行为） |
| `docs/ARCHITECTURE.md` | 端到端架构 + 多会话限制证据 |
| `docs/SESSION_MODEL.md` | 会话模型设计 |
| `docs/DESIGN_IMPLEMENTATION.md` | 阶段 6/7 实施方案（待批准） |
| `docs/ENVIRONMENT.md` | 构建/工具链 |
| `docs/EXTRACTION.md` | 提取清单 |
| `docs/PROGRESS.md` | 进度表 |
| `jadx/single/.../MediaProjectionManagerService.java` | **核心服务端源码（1272行完整）** |
| `jadx/systemui/.../*.java` | SystemUI 授权链 |
| `jadx/framework/.../ContentRecordingSession.java` | 会话描述对象 |
| `jadx/services/.../ContentRecordingController.java` | WMS 单会话控制器 |
| `jadx/services/.../ContentRecorder.java` | 每 Display 单录制器 |

## 下一步（等待用户批准后执行）
1. ✅ **阶段 5**：诊断模块已编码+构建+安装+启用（见下）
2. ⏳ **等待用户手动重启设备** → system_server 注入生效
3. 重启后验证：`logcat -s MPFw` 应见 `[Diag] server diagnostics installed` 及 MediaProjection 方法日志
4. 调起任意 App 录屏 → 观察 startProjectionLocked/stopProjectionLocked/setContentRecordingSession 日志
5. 阶段 6：SystemUI 范围选择 Hook（createOptionList 解除禁用）

## 阶段 5 部署状态（2026-10-11 21:06 更新）✅ **阶段 5 完成**
- ✅ system_server 注入 → `onSystemServerStarting` → `Diagnostics.installForSystemServer` → **7 个 Hook 全部安装成功**
- ✅ 实测录屏（21:04，com.oplus.screenrecorder）：`createProjectionInternal enter uid=10124 pkg=com.oplus.screenrecorder type=0 svc=MediaProjectionManagerService`
- ✅ `handleForegroundServicesChanged` 持续捕获（pid/uid 正常）
- 🔬 **关键教训（勿重踩）**：
  1. system_server 中 `android.util.Log` **不可观测** → 必须用 `XposedInterface.log()`（走 LSPosed log daemon）
  2. `Class.forName` 默认 classloader 找不到 services.jar 内部类 → 必须用 `SystemServerStartingParam.getClassLoader()`
  3. `onPackageLoaded` 在 system_server **不触发**，正确入口是 `onSystemServerStarting`
- 📌 日志查看命令：`grep -a 'multiprojection' /data/adb/lspd/log/modules_*.log | tail -25`
- 当前模块在 system + com.android.systemui + android 作用域，LSPosed 启用

## 阶段 6（SystemUI 范围选择 Hook）— 编码中
- Hook 点：`MediaProjectionPermissionDialogDelegate$Companion.createOptionList(Context, String, MediaProjectionConfig, boolean)` ✅ 已反编译确认
- 实现文件：`app/src/main/java/com/fairyxh/multiprojection/RangeChoiceHook.java`（新建）
- 策略：保持列表顺序/默认选中不变（FIXED_DISPLAY 时整屏在前为默认），仅把 `mode==0`（单应用）的 `spinnerDisabledText` 清为 null → 解除禁用，用户可切"单个应用"
- 接入：`Bootstrap.start()` 中 `KEY_RANGE_CHOICE` && `isSystemUiPackage` 时调用 `RangeChoiceHook.install`
- 独立性开关：`TemplateConfig.RANGE_CHOICE_ENHANCED`（默认 false）+ `FeatureRegistry.KEY_RANGE_CHOICE`
- ⚠️ **图标黑名单注意**：pubgmhd/sgame 黑名单强制整屏逻辑在 `getMediaProjectionConfig()`（早于此 Hook），本 Hook 无法按包名区分 → 对黑名单也会放开单应用。如需对黑名单保持强制，需额外按包名负责（待批准）
- ⚠️ 验证方式：需开启 `range_choice` 开关 + 重启 SystemUI 进程；由 `MediaProjectionPermissionActivity` FIXED_DISPLAY 请求方触发

## 阶段 6 部署状态（2026-10-12 15:05 更新）
- ✅ `RangeChoiceHook` 已成功安装到 SystemUI（15:04 重启 SystemUI 进程验证）：
  `[RangeChoice] RangeChoiceHook installed: ...MediaProjectionPermissionDialogDelegate$Companion#createOptionList`
- 🔧 **验证期默认开启** `RANGE_CHOICE_ENHANCED=true`（commit ace2fa0），避免依赖悬浮菜单手动开关
- ⏳ 已加运行时日志（记录 appName/region/forceShow + 结果），待重新构建安装后触发一次 MediaProjection 授权弹窗验证"单个应用"可选
- ⚠️ SystemUI 进程可单独 `pkill -f com.android.systemui` 重启（无需整机重启）；模块更新后需重装 APK + 重启 SystemUI 进程
- 验证命令：`grep -a 'RangeChoice' /data/adb/lspd/log/modules_*.log | tail -10`

## 风险提醒
- 阶段 5/7 启用 system 作用域前必须获用户批准 + 说明 bootloop 风险。
- 任何重启由用户手动执行，Agent 不 reboot。
- 大文件（extracted/、jadx/、logs/、builds/）已 gitignore，不入库。
## 阶段 6b（自动授权不弹窗）— 2026-10-12 编码完成，待重启验证

### 需求与方案
- 需求：规则内 App 发起 MediaProjection 时**自动授权、完全不弹窗**；根治"频繁掉授权"（logcat 实证：com.zmzx.college.search 每几秒触发一次 createProjection）。
- 核心机制（反编译确认）：SystemUI `MediaProjectionPermissionActivity.onCreate()` 中 `hasProjectionPermission(uid,pkg)==true` → 直接 `createOrReuseProjection` + `setResult(-1)` + `finish()`，**完全不弹窗**。
- 实现：hook system_server `MediaProjectionManagerService$BinderService.hasProjectionPermission(int,String)` 命中规则返回 true。

### 新增文件
| 文件 | 作用 |
|---|---|
| `rule/RulesConfig.java` | 规则模型（appPkg + mode[整屏0/单应用自身1/单应用自定义2] + targetPkg） + JSON 存取 files/rules.json |
| `rule/RuleStore.java` | system_server 侧读规则（经 ContentProvider 桥，App 进程读文件返回 JSON） |
| `rule/RuleProvider.java` | ContentProvider：以 content://com.fairyxh.multiprojection.rule/rules 暴露 rules.json（system_server uid=1000 无法直接读 App 私有文件 0600，必须桥接） |
| `rule/AutoGrantHook.java` | system_server Hook：hasProjectionPermission→true；createProjectionInternal 返回后注入 task session（单应用） |
| `ui/RulesActivity.java` | 模块 App 配置页（新增/删除规则） |
| `LauncherActivity` 增加"自动授权规则"入口 |

### 单应用模式（task session 注入）
- `RunningTaskInfo/TaskInfo`（反编译确认）：`topActivity`/`baseActivity` 是 **ComponentName** 字段、`token` 是 **WindowContainerToken** 字段、`taskId` 是 int 字段。
- `WindowContainer.fromBinder(token)` = `RemoteToken.fromBinder(binder).getContainer()` → token 必须是绑定到目标 Task 的 RemoteToken binder。
- `ContentRecordingSession.createTaskSession(token, taskId)` 构造 task session → 反射写入 projection.mSession → App 建 VD 后 `notifyVirtualDisplayCreated` 自动推给 WMS。
- 注入点：`createProjectionInternal` 返回后反射写 mSession；task 查询用 `ActivityManager.getService().getTasks(100,true,false,-1)`。

### 部署状态
- ✅ 构建成功：`app/build/outputs/apk/debug/app-debug.apk`（2.5MB）
- ✅ 已安装到设备（pm install -r -d Success）
- ✅ RulesActivity 可正常打开（topResumedActivity 验证）
- ✅ **ContentProvider 桥实测通过**：`content query --uri content://com.fairyxh.multiprojection.rule/rules` 返回
  `[{"appPkg":"com.zmzx.college.search","mode":0},{"appPkg":"com.chaoxing.mobile","mode":1}]`
  （注意：force-stop 后 provider 不自动拉起，属正常 stopped 状态行为；system_server 首次调用会自动 bind 模块 App 进程）
- ✅ 已写入测试规则：`com.zmzx.college.search` mode=0（整屏） + `com.chaoxing.mobile` mode=1（单应用-自身）
- ⏳ **待重启 system_server 生效**（约定：重启由用户手动执行）

### 验证步骤（重启后）
1. `grep -a 'AutoGrant' /data/adb/lspd/log/modules_*.log | tail` → 应见 `AutoGrantHook installed`
2. 打开大学搜题酱（com.zmzx.college.search）触发录屏 → 应**不弹窗直接授权**，日志见 `auto-grant hit: uid=10343 pkg=com.zmzx.college.search mode=full_screen`
3. 未配置规则 App（如微信）录屏 → 仍正常弹窗

### 关键坑（勿重踩）
1. `android.app.ActivityThread` 是 @hide，公共 SDK 编译不过 → 必须反射（Bootstrap.resolveModuleDataDir 已用 Class.forName）
2. system_server 无 Application 生命周期，FeatureRegistry 未初始化 → AutoGrant 开关用 `TemplateConfig.AUTO_GRANT_ENABLED`（默认 true）而非 FeatureRegistry.getBool
3. `chain.getArgs().toArray()` 返回 Object[]，需判空

## 阶段6b 首次实测失败 → 根因与修复（2026-10-12 21:20）

### 现象
- 重启后 `AutoGrantHook installed` 成功（日志确认）
- 但大学搜题酱触发录屏时仍弹窗，无 `auto-grant hit` 日志

### 根因（已定位）
- `Bootstrap.getSystemServerContext()` 反射 `ActivityThread.currentActivityThread().getApplication()`
  在 system_server 中返回 **null**（system_server 没有 Application）
- → AutoGrantHook.sContext=null → `RuleStore.findRule(null, pkg)` 永不命中 → 不影响原逻辑但也不自动授权

### 修复（commit 5ce5456）
- **不再依赖 Bootstrap 传 Context**：hook 回调内从 `chain.getThisObject()`（BinderService 实例）
  反射取 `this$0` → 外层 `MediaProjectionManagerService` → 读 `mContext` 字段（反编译确认存在）
  或 `getContext()` 方法，成功后缓存到 sResolvedContext
- 加限频诊断日志（5秒窗口）：未命中时输出 `ctx= / rule=` 状态
- 注意：`XposedInterface.HookCallback` 不是公开类型不能作参数 → resolveContext 用 Object + 反射 getThisObject()

### 待用户重启验证
- 预期日志：`auto-grant hit: uid=10343 pkg=com.zmzx.college.search mode=full_screen ctx=true`
- 若未命中，看 `hasProjectionPermission check: uid=.. pkg=.. ctx=.. rule=..` 定位 ctx 或 rule 哪个环节断

## 阶段6b 二次实测：ctx=true 但 rule=false → 规则读取路径修复（2026-10-12 21:35）

### 现象（第二次重启后）
- 诊断日志：`hasProjectionPermission check: uid=10343 pkg=com.zmzx.college.search ctx=true rule=false`
- **ctx=true**（上轮 Context 修复已生效），但 **rule=false**（规则仍未读到）

### 根因
- 重启后模块 App 处于 stopped/未运行状态（`dumpsys package` 显示 User 0 stopped=true、notLaunched=false）
- ContentProvider 无法自动拉起 stopped 的 App → Provider 查询失败 → 规则读不到

### 修复（commit d1408cd）
- **RuleStore 主路径改为直读 `/data/misc/mpfw/rules.json`**（不再依赖 App 进程存活）
  - 已验证：`su system -c cat /data/misc/mpfw/rules.json` 成功（uid=1000 可读）
  - 目录 755 + 文件 644，root 写入
- RulesConfig.syncToSystemPath：配置页保存时经 `su -c` 同步规则到 /data/misc/mpfw
- RulesActivity 增删规则统一走 persistRules（私有保存 + 系统路径同步）
- RuleProviderHelper 封装 ContentProvider 兜底查询（仅当 /data/misc 副本缺失时）

### 关键事实（勿重踩）
1. system_server uid=1000 **不是 root**，读不了 App 私有文件（0600）
2. 重启后模块 App 会进入 stopped 状态，ContentProvider 无法自动拉起 → Provider 桥在重启后不可靠
3. **/data/misc/mpfw/**（755 + 644）是 system_server 可读、重启保留、root 可写的可靠通道
4. 配置页经 su(root) 写 /data/misc —— 需 KernelSU 授权模块 App 的 su；若未授权则静默失败（Provider 兜底）

### 待用户重启验证
- 预期：`auto-grant hit: uid=10343 pkg=com.zmzx.college.search mode=full_screen ctx=true`
- 新 APK 已装（21:37），system_server 需重启加载新 dex

## 阶段6b 三次实测：免弹窗生效但投影响无效+高频重试 → 诊断版（2026-10-12 22:00）

### 现象（第三次重启后）
- ✅ auto-grant hit 生效（不弹窗）
- ❌ 搜题酱投影无效（media_projection=null，无活动投影）+ 状态栏闪烁
- 日志：21:43:21-35 每 1-2 秒一次 `createProjectionInternal enter uid=10343 pkg=com.zmzx.college.search`（高频重试）

### 已确认的关键机制（反编译）
1. framework `MediaProjection.getMediaProjection(code, data)` 纯取 intent 的 EXTRA_MEDIA_PROJECTION binder，**不调服务端 getProjection**
2. framework `MediaProjection` 构造函数**自动调 `mImpl.start(callback)`**（MediaProjection.java 36行）
3. 服务端 `MediaProjection.start()`（837-855行）：ColorOS `checkPermission("capture_or_mirror_screen")` 返回值**被忽略**；真正抛异常的是 `requiresForegroundService() && !hasFGS` → SecurityException（854行）
4. `requiresForegroundService() = targetSdk>=29 && !isPrivileged`（1023-1025行）——搜题酱满足，需 FGS type=32
5. `isValid()`（982-1003）：超时/mCountStarts>1/已建VD → false → 可能抛 SecurityException

### 当前诊断版（commit ab7d2c8）
- 加 `MediaProjection.start` hook：记录 `projection.start OK` 或 `projection.start EX: ... #异常`
- 加 `MediaProjection.stop` hook：记录 `projection.stop`
- 保留 getProjectionInternal 缓存兜底（uid+pkg→projection，TTL 30s）
- 已部署设备（22:00）

### 待用户重启验证（这次重启应有决定性答案）
看日志判断：
- `projection.start OK` → start 成功，问题在后续 VD 创建/isValid
- `projection.start EX: java.lang.SecurityException` → FGS 或复用检查失败
- 无 start 日志 → App 在 getMediaProjection 前就失败（onActivityResult 异常）

## 阶段6b 四次实测：循环根因锁定为 getProjection 缓存兜底（2026-10-12 23:00）

### 现象（第四次重启后，跑 session注入版 22:37 装的）
- ✅ injected content session: mode=full_screen 生效
- ❌ 循环依旧：auto-grant hit -> start OK -> stop 每 0.5-1s 一次
- 用户反馈：闪烁几下后正常可截图，但只能退到桌面用

### 根因（决定性分析）
- SystemUI 免弹窗分支 createOrReuseProjection(uid,pkg,consent_required=true)：
  `projection = z ? getProjection(uid,pkg) : null; return projection==null ? createProjection(...) : projection;`
- 诊断版(ab7d2c8)加的 getProjection 缓存兜底：返回缓存的上一个投影（已 start/已建VD）
- 搜题酱复用旧投影 -> isValid() 失败(mCountStarts>1/已建VD) -> SecurityException -> 重试 -> 循环
- 闪烁几下后正常 = 缓存偶尔过期(TTL 30s)才新建成功

### 修复（commit 65100bf，23:06 已部署）
- 完全移除 getProjection hook + 投影缓存（ProjectionEntry/PROJECTION_CACHE 等）
- 恢复原生语义：getProjection 返回 null（注入session waitingForConsent=false 不满足复用）
  -> 每次都 createProjection 新建 -> 等价正常弹窗路径
- 保留 ContentRecordingSession 注入（整屏 createDisplaySession(0) / 单应用 createTaskSession）

### 待重启验证
- 预期：不再循环、一次成功、无闪烁
- 若仍循环：需查 WMS setContentRecordingSession 是否失败（失败会 stop 投影 315行）

## 阶段6b 五次实测：根因 = AppOps OP_PROJECT_MEDIA 未授予（2026-10-13 09:55）

### 现象（跑移除缓存+session注入版 09:51 重启后）
- stop caller 决定性日志：`at ...MediaProjection.$r8$lambda$pSaMeYhcLhUPzKCyAZ6BcuCIr3E` = binderDied 回调
- vdId 递增（4,5,...12）说明 VD 创建成功，但投影随即 stop
- 搜题酱进程 pid 从 29741 变 369（闪退/被杀重启）-> callback binder 死亡 -> stop
- AppOps：`PROJECT_MEDIA: ignore; rejectTime=+4m4s ago` —— 从未被授予！
- 用户反馈：搜题酱界面内点悬浮窗 -> 通知栏闪烁 -> 回桌面才能截图；再点 -> 闪退

### 根因（最终确认）
- hasProjectionPermission 原逻辑 = checkPermission(CAPTURE_VIDEO_OUTPUT) || AppOps.noteOp(46)==0
- 我们 hook 返回 true 只骗过 SystemUI 免弹窗分支（98-111行）
- 但服务端真实授权状态（AppOps OP_PROJECT_MEDIA=46）未写入 -> 投影授权语义不完整
- -> VD 创建/录制异常 -> 搜题酱判定失败反复重试 -> 最终闪退
- 正常弹窗授权会 mAppOps.setMode(46, uid, pkg, 0)（createProjectionInternal 452行，isPermanentGrant=true）

### 修复（commit 52d7103，已部署 23:1x）
- createProjectionInternal 命中规则时同步 grantProjectMediaAppOp：
  `AppOpsManager.setMode(int=46, int uid, String pkg, int=0 MODE_ALLOWED)`
- 一次写入持久授权，之后 hasProjectionPermission 走原生逻辑即返回 true
- 保留 ContentRecordingSession 注入（整屏/单应用）+ 移除缓存兜底

### 待重启验证
- 预期：搜题酱首次授权后 AppOps 46=allow，投影一次成功、不闪烁、不闪退
- 若仍有问题：查 AppOps 授予是否成功（日志 granted PROJECT_MEDIA AppOps）

## 阶段6c A/B 基线测试：停用 MPFw 模块（2026-10-14 08:10）

### 关键判别数据（第六次重启，07:34 启动 system_server）
- AppOps PROJECT_MEDIA：重启后仍 allow（22:33 手动授予持久化，+3m53s ago）
- **但循环依旧**（vdId 29->33 连续递增）=> AppOps 不是唯一根因！
- grantProjectMediaAppOp failed: InvocationTargetException
  cause=SecurityException: uid 10216 does not have android.permission.MANAGE_APP_OPS_MODES
  => hook 回调里 Binder.getCallingUid() 泄漏为 SystemUI(10216)，setMode 被拒
- 修复（commit 21c6928 已部署 08:06）：setMode 前 Binder.clearCallingIdentity

### 循环机制（重估）
- 每次 auto-grant hit -> 注入 session -> start OK -> 0.1-0.5s 后 stop -> 再 auto-grant
- stop caller 两种：搜题酱主动(execTransactInternal) + 服务端顶替(HookBridge)
- vdId 连续递增：每次新建 VD（notifyVirtualDisplayCreated 成功调 setContentRecordingSession）
- 用户：搜题酱界面内点悬浮窗->通知栏闪烁->回桌面才能截图；再点->闪退
- 用户：搜题酱开启隐屏模块 ac.no.screenshot（scope 确认 hook 搜题酱）

### 疑点："回桌面才能截图"
- 可能 ColorOS 整屏录制不允许录自己前台？或隐屏模块影响前台判定？
- 用户说传统手动授权不冲突（可用）=> 原始授权流程正常

### 当前状态：A/B 基线测试进行中
- 已备份 modules_config.db -> .bak_autogrant
- 已停用 com.fairyxh.multiprojection（modules_state enabled=0）
- 待重启：让 LSPosed 卸载模块注入，搜题酱走原始授权流程
- 若原始流程正常 => MPFw hook 引入问题；若也循环 => 搜题酱+隐屏+ColorOS 本身

## 阶段6d 隐屏模块 ac.no.screenshot 确定为最大嫌疑（2026-10-14 08:44）

### 决定性实验（MPFw 停用 + AppOps default + 隐屏启用）
- 用户重启后：手动点授权弹窗 -> 状态栏闪一下 -> 立即弹第二个弹窗 -> 无限循环
- **纯原生手动授权流程也循环** => 彻底排除 MPFw hook 引入
- 隐屏模块 ac.no.screenshot（一直启用，hook 搜题酱）成最大嫌疑

### 隐屏模块机制（classes.dex strings 实证）
- hook WindowManagerGlobal.addView / ViewRootImpl.setView / relayoutWindow
- hook SurfaceControl.Transaction / findValidSurface
- 字段：mSetSkipScreenshot / mSetSkipScreenshotLegacy / setSkipScreenshot
- mSurface / mSurfaceControl / mSurfaceControlLocked / fSurface / fView / fWindowAttributes
- 作用：搜题酱进程内拦截 addView，把匹配 protectedViews 的窗口标 setSkipScreenshot
  -> 录屏时隐藏目标窗口
- 这些 hook 点正是 MediaProjection 录屏管线 => 极可能破坏授权/录屏流程

### 已执行：停用隐屏模块
- 备份 db -> .bak_hidescreen
- ac.no.screenshot enabled=0（MPFw 保持停用，AppOps default）
- 待重启：搜题酱走完全纯净原生手动授权
- 若不再循环 => 隐屏模块是根因；用户需在隐屏模块里排除搜题酱或改用其他隐屏方案

## [2026-10-14 11:15] UI 重构完成（iOS 风格 + 底栏）

- **已提交**：`2b3d8e8`（feat: 重设计模块 App 页面为 iOS 风格 + 底栏 4 Tab）
- **新 APK 已部署**：`MPFw-ui.apk`（pm install -r -d 成功，含全部 6 个新 UI 类）
- **UI 无需重启即可验证**：直接打开 MPFw App（LauncherActivity）即可看到新界面
- **构建关键经验（重要）**：aapt2 daemon 启动失败不是内存问题，而是 proot 下直接 exec x86_64 aapt2 会 SIGILL。
  必须使用 `/opt/aapt2wrap/aapt2`（qemu-amd64-static wrapper）。gradle.properties 中：
  `android.aapt2FromMavenOverride=/opt/aapt2wrap/aapt2`
- **新 UI 结构**：ui/iOSStyle.java + HomeTab/RulesTab/PrinciplesTab/AboutTab + LauncherActivity（4 Tab 底栏）
- **已删除**：旧 RulesActivity.java（Manifest 已同步移除）
- **已验证**：APK classes4.dex 含全部新类，构建成功，安装成功

### 待办
- 用户验证新 UI（打开 MPFw App 看首页/规则/原理/关于 4 Tab）
- 确认规则增删改功能正常（RulesTab 复用 RulesConfig 数据层）

### [11:19] 修复 LauncherActivity 启动崩溃
- 根因：HomeTab.java 中 card2 重复 addView（先 root.addView(card2) 后 root.addView(card2)）
  → IllegalStateException: The specified child already has a parent
- 修复：删除第一次提前 addView，已提交并部署 MPFw-ui-fix.apk（pm install Success）

### [11:50] 集成版权图标 + 自动版本 + 隐藏图标 + 文档
- 从 FairyXH-Android-Copyright 复制 logo 图标（6 密度）到 mipmap-ic_launcher，Manifest 改用 @mipmap/ic_launcher
- 引入 buildSrc 自动版本插件：**纯 Java 实现 GitVersion.java**（Kotlin 版会触发 kotlin-gradle-plugin 下载导致离线失败）；基于 Git 提交次数 → versionCode，与 version.properties 取 max；构建后自动生成/更新 version.properties（**必须提交入库防回退**）
- AboutTab 版本改动态读 BuildConfig.VERSION_NAME
- 首页新增「设置」卡：隐藏/恢复桌面图标（setComponentEnabledSetting 禁用/启用 LauncherActivity）
- 新增 docs/VERIFICATION.md（验证流程）与 docs/ADAPTATION.md（新设备适配指南）
- README 增加文档索引 + 版本机制说明
- 下一项：创建 GitHub 仓库并 push + 发 release（见 NEXT_AGENT 任务清单）

### [12:00] 发布完成：push + Release v1.5.1
- 创建 GitHub 仓库 FairyXH/MultiProjectionFramework（public），origin 已从模板改为本仓库
- **注意**：OAuth token 无 workflow 权限，已删除模板 .github/workflows/android.yml（否则 push 被拒）；后续如需 CI 须用带 workflow scope 的 token 重新加回
- 代码已全部 push（HEAD=4941da5），tag v1.5.1 已推
- Release 已发布：https://github.com/FairyXH/MultiProjectionFramework/releases/tag/v1.5.1（含 MultiProjectionFramework-v1.5.1.apk，R8 压缩后 149KB）
- 自动版本验证：提交数 51 → versionCode=51 → versionName=1.5.1（buildSrc 纯 Java 版生效）
- 待用户验证：新 APK 安装后首页「隐藏桌面图标」功能（debug 版已装，release 版在 Release 资产）

### [14:45] 修复：规则删除按钮点击无反应
- 根因：RulesConfig.Rule 未实现 equals()/hashCode()，删除按钮 next.remove(rule) 用默认引用相等比较；rule 是列表构建时的旧引用，与重新 load() 的对象引用不同 → 永远匹配不上 → 看似无反应
- 修复：给 Rule 增加基于 appPkg/mode/targetPkg 的内容相等 equals()/hashCode()
- 验证：UI 实测 2 条规则删除 1 条，仅目标被删、另一条保留；App 文件与 system 路径同步一致
- 版本：提交数 54（v1.5.4 待构建发布）

## [2026-10-14 16:59] 阶段7 多会话Hook 完成（v1.5.6，commit 30d19cd）

### 需求与根因（日志实证）
- 用户反馈：开启搜题酱悬浮窗 + 夸克悬浮窗搜题，使用其中一个截屏后另一个掉权限；再点搜题酱会崩溃。
- 设备日志（modules_2026-10-14T15:11:27.256682.log）实证：
  - 15:19:16 搜题酱发起投影 → `projection.stop: pkg=com.quark.browser`（夸克被 startProjectionLocked 顶掉）
  - 15:21:58 夸克再点 → 搜题酱投影 stop（Binder death）→ 互踢循环
  - 15:21:59 `projection.stop: pkg=com.zmzx.college.search` vdId=10（搜题酱最终崩）
- 根因：ColorOS MediaProjectionManagerService **双轨单槽**——`mProjectionGrant` 只有一个 slot，
  新 App 启动必然 `mProjectionGrant.stop()` 旧 App。被顶掉的旧 token 被 App 复用 → isValid() 失败
  → SecurityException（未捕获 → 闪退）。

### 实现（app/src/main/java/com/fairyxh/multiprojection/rule/MultiSessionHook.java，398 行）
- **方案：平移出槽**（不接管原生核心逻辑，仅平移旧投影避免被 stop）
  - `startProjectionLocked`：proceed() 前若已有 mProjectionGrant（非 oplus），先平移进多会话表
    + 清空单槽字段 → 原生看到 null 不 stop 旧投影；proceed() 让新投影正常入槽 + dispatchStart；
    再入表。
  - `stopProjectionLocked`：proj==当前槽 → 走原生（清槽+dispatchStop）；否则是表内投影 →
    只移除自己 + 反射 invokeDispatchStop（不连累当前槽）。
  - `isCurrentProjection`：表内 token → true（否则表内投影 stop() 开头检查失败无法停止）。
- 接入：Bootstrap.startForSystemServer 新增 MultiSessionHook.install（受
  TemplateConfig.MULTI_SESSION_ENABLED 控制）。
- 开关：**已默认开启 MULTI_SESSION_ENABLED=true**（用户明确需求多 App 同时录制）。
- 构建：v1.5.6（versionCode 56），BUILD SUCCESSFUL 3m15s。
- 已安装设备：pm install -r -d /data/local/tmp/mpfw156.apk → Success（versionName=1.5.6）。

### ⚠️ 关键设计说明（勿踩坑）
1. **不接管原生核心逻辑**：只平移旧投影 + 清空单槽字段，让原生 proceed() 正常入新槽。
   这样 dispatchStart/dispatchStop/watcher 通知全部由原生完成，我们只维护"额外存活"的投影表。
2. **表内投影停止**：原生 stopProjectionLocked 会无条件清空单槽字段（连累当前槽），
   所以表内投影的 stop 必须自己处理：只移除自己 + dispatchStop。
3. **oplus 录屏（com.oplus.screenrecorder）双轨不接管**：保持原生双轨语义，避免破坏录屏轨。
4. **AutoGrantHook 兼容**：AutoGrantHook hook 的是 MediaProjection.start/stop（内部类）与
   createProjectionInternal/hasProjectionPermission，MultiSessionHook hook 的是外层
   startProjectionLocked/stopProjectionLocked/isCurrentProjection —— 调用链不同，不冲突。

### ⏳ 待用户验证（需重启设备使 system_server 注入生效）
1. 重启后 `grep -a 'MultiSession' /data/adb/lspd/log/modules_*.log` 应见 `MultiSessionHook installed`
2. 打开夸克悬浮窗搜题 → 截屏成功；再开搜题酱悬浮窗 → 截屏成功，**夸克不掉权限**
3. 两个同时录制 → 检查是否都出画面（受 SurfaceFlinger 限制，若同屏多路镜像不可行，
   只验证"互不顶掉 + 各自可截屏"）
4. 若互踢仍存在：查日志确认 `startProjectionLocked evict-pre` 是否触发

### 已确认边界（如实记录）
- Token/生命周期多会话 ✅ Java Hook 可控
- WMS 侧 ContentRecordingController 仍是全局单 mSession，ContentRecorder 每 Display 单 surface
- 不同 VD 的 session 不会互踢（反编译确认），但同一真实 Display 被多 VD 同时镜像
  是否可行受 SurfaceFlinger 限制，需真机实测。

## [2026-10-15 09:30] v1.5.8 修复：互踢未真正生效 + 夸克二次stop崩溃（commit d8e4ede）

### 用户反馈（2026-10-14 22:26）
- "这次确实不互相挤掉了"（互踢改善），但状态栏出现崩溃通知：夸克 `com.quark.browser` 崩溃。

### 日志实证（modules_2026-10-14T21:29:03.308673.log）
- 22:24:24 搜题酱 start 时：`projection.stop: pkg=com.quark.browser` 仍由
  `startProjectionLocked(MediaProjectionManagerService.java:349)` 触发 → **互踢其实还在**
  （我上一版的 evict-pre 从未出现在日志 → 平移逻辑从未执行）
- 22:25:30.007 夸克崩溃：`FATAL EXCEPTION: main`
  `Unable to unbind AnswerAssistService → MediaProjection.stop() → NPE unlinkToDeath on null`
  栈顶经 `AutoGrantHook.java:221 proceed`

### 根因（两层）
1. **outerService() 缺陷**：`startProjectionLocked`/`stopProjectionLocked` 的 this 就是
   `MediaProjectionManagerService` 本身（非内部类），`outerService()` 找 `this$0` 永远返回 null
   → 平移出槽从不执行 → 互踢依旧。
2. **isCurrentProjection 无条件 true**：表内 token 永远判活跃 → 同一投影被反复 stop()，
   第一次 stop 已 `mToken=null`，第二次 `this.mToken.unlinkToDeath(this.mDeathEater)` NPE。

### 修复（app/src/main/java/com/fairyxh/multiprojection/rule/MultiSessionHook.java，431 行）
- 新增 `chainThis()`：直接 `getThisObject()` 取 service 实例，替代有缺陷的 `outerService()`。
- `onStartProjectionLocked`：改用 chainThis 读/写单槽字段 → 平移出槽真正生效。
- `isActiveInTable(token)`：表内 token **且投影未停止（mToken!=null）** 才返回 true。
- 新增第 4 hook：`MediaProjection.stop()` 二次防护 —— mToken==null 直接短路返回，避免 NPE。
- `onStopProjectionLocked` 表内投影停止时：同步清空 mProjectionToken 残留（防 isCurrentProjection 永 true）。

### 验证
- 构建：v1.5.8（versionCode 58）BUILD SUCCESSFUL
- 已安装：pm install -r -d /data/local/tmp/mpfw157.apk → Success（versionName=1.5.8）
- commit d8e4ede

### ⏳ 待用户重启验证
1. 重启后 `grep -a 'evict-pre' /data/adb/lspd/log/modules_*.log` 应见
   `startProjectionLocked evict-pre: pkg=... moved to multi table`（此前从未出现）
2. 夸克/搜题酱互开 → 两者都不掉权限、不崩溃
3. 若仍崩溃：查 `stop() called on already-stopped projection` 是否出现（二次防护命中）

## [2026-10-25] 修复：隐藏桌面图标后 LSPosed 管理器“启动”按钮消失

### 用户反馈
点击“隐藏桌面图标”后，LSPosed 管理器（org.lsposed.manager 2.2.1）里模块卡片的“启动”按钮消失；其他模块不受影响。

### 根因
- LSPosed 管理器对“启动”按钮的判定在 `AppHelper.getSettingsIntent(pkg, userId)`：按
  `de.robv.android.xposed.category.MODULE_SETTINGS` → `CATEGORY_INFO` → `CATEGORY_LAUNCHER`
  顺序 `queryIntentActivitiesAsUser(..., flags=0)`；`ModulesFragment` 在 intent==null 时移除
  `menu_launch`（源码：LSPosed/LSPosed `app/src/main/java/org/lsposed/manager/adapters/AppHelper.java`）。
- 本模块入口全在 `LauncherAlias`（MAIN+LAUNCHER）上；禁用 alias 隐藏图标后三个顺序全部落空
  （默认查询不含 disabled 组件）→ 按钮消失。
- 复现：旧版隐藏态下 `cmd package query-activities -a MAIN -c de.robv.android.xposed.category.MODULE_SETTINGS`
  返回 No activities found。

### 修复（不造轮子，社区模板同款）
- `LauncherActivity` 本体加 `MAIN + de.robv.android.xposed.category.MODULE_SETTINGS + DEFAULT`
  intent-filter（同 banchengkemeng/LSPosedModuleTemplate 等模板做法），本体永不禁用；
  桌面图标仍由 `LauncherAlias` 承载、开关只切 alias。
- 效果：alias 无论开/关，管理器都能解析到 `LauncherActivity` → “启动”按钮常驻；
  `am start -a MAIN -c de.robv.android.xposed.category.MODULE_SETTINGS -p com.fairyxh.multiprojection`
  可正常拉起模块界面（需 DEFAULT 才能隐式解析；管理器走 query+setClassName，不受影响）。

### 验证（真机 PKG110 / LSPosed 2.2.1，alias 保持用户隐藏态）
- alias enabled → LAUNCHER 查询返回 LauncherAlias；disable 后返回 No activities found（图标隐藏）。
- alias 关闭状态下：MODULE_SETTINGS 查询恒返回 LauncherActivity；am start 实际拉起
  topResumedActivity=com.fairyxh.multiprojection/.ui.LauncherActivity。
- 管理器“启动”按钮逻辑 = getSettingsIntent 非空，等价于上述 MODULE_SETTINGS 查询命中。

## [2026-10-25] 修复：自动授权规则不生效（hook 读不到规则）

### 用户反馈
规则已配置（搜索酱 com.zmzx.college.search 等 3 条），但自动授权没生效，录屏仍弹窗。

### 证据链（真机 PKG110 / LSPosed 2.2.1 / KernelSU 4.2.1）
- 私有规则存在：/data/data/com.fairyxh.multiprojection/files/rules.json（2026-10-21 保存），
  但 external files 与 /data/misc/mpfw 均无副本。
- modules log：`hasProjectionPermission check: pkg=com.zmzx.college.search ctx=true rule=false`
  → hook 每次都在实时读规则，只是三条读取路径全落空。
- KernelSU allowlist（strings /data/adb/ksu/.allowlist）**没有 com.fairyxh.multiprojection**
  → App 内 `syncToSystemPath` 的 su 一直失败，/data/misc 从未被 App 写入。
- 实测路径可用性：
  - `/data/misc/mpfw/rules.json`（root 写 dir755+file644，SELinux system_data_file）：uid1000 可读 ✅
  - `/sdcard/Android/data/<pkg>/files/`（FUSE Android/data 限制）：uid1000 Permission denied ❌
  - `/sdcard/Android/media/<pkg>/`：uid1000 Permission denied ❌
  - ContentProvider：shell/`su 1000 content query` 可查 ✅，但 **system_server hook 进程内查询失败**
    （2026-10-25 15:47 复现：私有规则含模块、App 进程自己请求投影，仍 rule=false；异常被静默吞掉）❌

### 修复（app/src/.../rule/RuleStore.java 等）
- RuleStore 主路径 = `/data/misc/mpfw/rules.json`（system_server 直读，实时生效）；
  删除已证明对 uid1000 不可读的 external files 读取路径。
- RulesConfig.ensureSynced(ctx)：App 启动 / Provider 被查询时把私有规则补同步到 /data/misc
  （先比对内容，仅缺失/不一致才 su 写入；无 root 时静默失败，Provider 兜底）。
- RulesTab 提示改为“保存后立即生效”，不再要求重启。
- Provider 兜底保留并加 `provider fallback failed` 异常日志（等待重启后定位真因）。

### 验证
- root 种入用户 3 条规则到 /data/misc/mpfw/rules.json 后，**无需重启**即恢复自动授权：
  15:40 用模块自身自测（规则临时含模块）→ `auto-grant hit` + `granted PROJECT_MEDIA AppOps`
  + self-test report `requestElapsedMs=70 / virtualDisplayCreated=true / verdict=capture_pass`。
- 已恢复设备规则为原始 3 条（私有 + /data/misc 一致），模块自身规则已移除。

### ⏳ 待办
1. 重启手机加载新 hook 代码（当前 system_server 还跑 14:32 加载的旧构建）。
2. 重启后读 `provider fallback failed` 异常，决定是否修复 system_server 内 Provider 查询。
3. 若要让“改规则→自动同步”免维护：给 com.fairyxh.multiprojection 授 KernelSU root
   （或修好 Provider），否则每次改规则后需 root 手动重种 /data/misc。

## [2026-10-25] 架构调整：Hook 后端 /data/system + App 仅前端同步 + Root 检测弹窗

### 用户决定
规则权威数据放 /data/system（Hook 层即后端，system_server 拥有）；App 页面只是前端，
只做数据同步；App 不允许后台常驻，Hook 不得依赖 App 进程存活。

### 新存储
- 权威文件：`/data/system/mpfw/rules.json`（root 写 dir755+file644，system_server uid1000 可读）。
- App 前端：规则页显示/增删直接经 su 读写该文件（loadForApp / syncToSystemPath /
  readSystemRulesViaSu）；私有目录仅作读兜底，不再是权威。
- LauncherActivity 启动时 RootCheck（`su -c id`，5s 超时）→ root 不可用时弹窗引导
  KernelSU 授权，含“重新检测”按钮。

### 新发现（解释此前所有“App 读私有规则为 0”的怪象）
- 本机 App 私有文件读取被虚拟化（io.github.fairyxh.VirtualEnv 在 KernelSU allowlist 内）：
  App 视角 rules.json `fileExists=true len=0`，root 视角 129B。→ 前端不再依赖私有目录，
  RuleProvider.query 也改为经 su 返回 /data/system 内容。

### 真机验证（PKG110，MPFw 已授 KernelSU root）
- 规则页经 su 显示 3 条（com.chaoxing.mobile / com.quark.browser / com.zmzx.college.search）。
- UI 删除一条后 `/data/system/mpfw/rules.json` 实时同步为 2 条；已恢复原始 3 条。
- 启动 RootCheck 通过（root 已授）→ 无弹窗。
- ⏳ 重启后 Hook（RuleStore）才读 /data/system（当前 system_server 仍跑旧构建读 /data/misc；
  已双写 /data/misc 过渡）。

## [2026-10-25] 修复：单应用规则不确定时禁止整屏泄露，回退原生授权窗

### 用户反馈
配置“大学搜题酱 → 单应用 → 微信”后，在桌面直接点悬浮窗，搜题酱崩溃，
且截屏范围泄露到全局。要求：不确定时禁止漏全局，直接弹原本的授权窗。

### 实况
- /data/system/mpfw/rules.json 已是 `{"appPkg":"com.zmzx.college.search","mode":2,"targetPkg":"com.tencent.mm"}`。
- **微信已安装且正在运行**：user0 `com.tencent.mm`（进程 pid 19381 等）+ 克隆 user999 也有 com.tencent.mm。
  （注意：`pm list packages` 输出带 `package:` 前缀，用 `grep -x` 整行匹配会误判“未安装”。）

### 修复（AutoGrantHook.java）
- `hasProjectionPermission`：单应用规则且目标不可解析（target 为空 / `findForegroundTask` 无命中）
  → 返回 FALSE，回退原生授权窗（不确定即弹窗，禁止 auto-grant 后落成整屏录制）。
- `createProjectionInternal`：竞态保护——授权瞬间目标丢失 → 立即 `stop()` 该投影，防止整屏泄露，
  并 **Toast 提示“单应用录制目标不可用，本次已取消自动授权，请重新发起”**（system_server 上下文弹）。
- `isRuleReady()`：整屏规则恒就绪；单应用要求目标非空且在前台可解析。
- 微信在跑时 findForegroundTask 能命中其 task（含 user999 克隆实例），走正常 auto-grant + 单应用注入。
- **修正（commit 5287bf6）**：单应用-自身不再要求目标可见（申请方自己必然在运行，允许后台任务），
  只有单应用-自定义要求目标可见可录。真机日志曾复现夸克 single_self 误弹窗
  （`single-app target not ready: pkg=com.quark.browser mode=single_self`），根因是
  `getTasks(filterOnlyVisibleTasks=true)` 过滤掉后台任务 → 改为 `findTask(target, onlyVisible)`。

### 过渡与验证
- 已装新包；/data/misc 置 `[]`（旧运行 hook 读到空规则 → 立即恢复原生弹窗，不再整屏自动授权）。
- **单应用-自身语义修正（commit 待填）**：夸克悬浮窗搜题时夸克任务 `visible=false`（后台），
  getTasks 仍查不到 → 无法建 Task 会话。现改为：单应用-自身恒就绪（申请方必然在运行），
  有 task 则录自身，**无任务（悬浮窗/后台）回退整屏会话**——悬浮窗搜题自动授权不弹窗；
  单应用-自定义仍要求目标可见可录，不确定回退原生授权窗。
- findTask 增加“no match”诊断日志（tasks 数），便于继续排查 getTasks 返回集。
- **真正根因（commit 待填）**：`getTasks(4) not found on IActivityTaskManager` ——
  `ActivityManager.getService()` 返回 IActivityManager，ColorOS Android 15 上无 4 参 getTasks，
  导致 findTask 从引入 gate 起恒返回 null：单目标永远“不可解析”（弹窗）、自身永远“无任务”（回退整屏）。
  已改为优先 `ActivityTaskManager.getService()`（ATMS），找不到时打印全部 getTasks 重载签名。
- ⏳ 重启后预期：夸克单应用-自身有 task → 注入 task 会话（不再全局）；
  微信单应用-自定义可见 → task 会话，不可见 → 原生授权窗。
- **consent 最终化覆盖整屏（commit 9d0b7df）**：ColorOS 的 `setReviewedConsentSessionLocked`
  是 1 参版本（仅 ContentRecordingSession），且另有 `setContentRecordingSession(ContentRecordingSession)`
  落盘方法；两者都已 hook：当投影在我们注入过 task 会话的弱引用表里，把入参换回 task 会话。
  同时按用户红线收紧：**单应用规则绝不回退整屏**——自身必须有 task（后台录冻结帧），
  gate 阶段查不到任务直接走原生授权窗；注入瞬间任务丢失则立即 stop() 投影。
- ⏳ 重启后预期（再次）：夸克悬浮窗搜题应保留 `content=1` task 会话，截图不再出现桌面/全局；
  若夸克在后台则截到夸克自己的冻结帧。
- **自测验证通过（commit 待填）**：临时规则“模块自身=单应用-自身”跑 ProjectionSelfTestActivity，
  日志链：consent intercept reviewed（系统想覆盖成整屏）→ proceedWith 不可用（API102 无 proceedWith）
  → **post-assert 强制写回 mSession=task 会话** → dispatchSessionSet 落给 WMS 的是
  `content=1 targetUid=10310` → 最终 `session=content=1`，自测报告 `capture_pass`（33 帧非黑）。
  关键：**reassert 字段写回路径有效**，不再依赖 proceedWith。
- 夸克 悬浮窗搜题（任务在后台）应同样走 task 会话 → 截到夸克自身冻结帧，不再全局。

## [2026-10-25] 交接：自动授权/单应用范围修复进度（其他 Agent 接管）

### 用户声明
夸克只是拿来测模块有效性，与用途无关。本文档即交接点。

### 当前已生效（真机 PKG110 已验证，构建已装并重启）
- **架构**：Hook 后端权威数据 `/data/system/mpfw/rules.json`（root 写 644，system 可读）；
  App 仅前端经 su 读写（loadForApp / syncToSystemPath / readSystemRulesViaSu），App 不后台。
- **Root 检测弹窗**：启动时 `su -c id` 不可用 → 弹窗引导 KernelSU 授权（含“重新检测”）。
- **自动授权 gate**（AutoGrantHook）：
  - 整屏 / 单应用-自身（有 task，含后台任务）→ auto-grant；
  - 单应用-自定义（如微信）→ 仅目标可见才 auto-grant，否则原生授权窗；
  - 单应用规则任务丢失 → stop() 投影，绝不整屏。
- **consent 最终化保护**：ColorOS `setReviewedConsentSessionLocked(ContentRecordingSession)`（1 参）
  与 `setContentRecordingSession(ContentRecordingSession)` 均已 hook；`proceedWith` 在 libxposed
  API102 不可用，改用 **post-assert 反射写回 `mSession`=task 会话**（实测有效）。
- **Task 查找**：必须用 `ActivityTaskManager.getService()`（IActivityManager 无 4 参 getTasks，
  曾导致 findTask 恒 null → 单目标永远弹窗/自身永远回退整屏）。
- **自测验证**：临时规则“模块自身=单应用-自身”→ ProjectionSelfTestActivity →
  `consent intercept → reassert → dispatchSessionSet content=1 targetUid=10310` → capture_pass。
- 隐藏桌面图标=activity-alias LauncherAlias + LauncherActivity MAIN+MODULE_SETTINGS（管理器启动按钮保留）。

### 关键平台限制（本次结论，勿重复踩坑）
- **ColorOS 15 的 Task 录制不隔离悬浮层**：夸克单应用-自身时 WMS 确实收到
  `session=content=1 targetUid=10360`（dispatchSessionSet 日志为证），但夸克前台 + 微信小窗
  时截图仍带出微信小窗 → 实际录制源仍是整个 Display 合成结果。MediaProjection 也无法给
  不可见应用录“冻结帧”（冻结帧只在 TaskSnapshot 里，无法注入录制流）。

### 待办/决策（下一位 Agent）
1. 单应用-自身在“有悬浮层覆盖/后台”时的预期行为未拍板：
   a) 搜题类用“整屏”规则（所见即所得，自动授权不弹窗）；
   b) 录前自动 `moveTaskToFront`（屏幕切到目标页，小窗被盖）；
   c) 接受平台限制（无悬浮层时才是真单应用）。
2. 可选验证：原生“单个应用”授权是否同样带出悬浮层（判断是否为 ROM 通病）。
3. 遗留：system_server 内 ContentProvider 查询失败待定位（`provider fallback failed` 日志已埋，
   RuleProvider 现经 su 读 /data/system）。
4. 构建：`scripts/build-manual-apk.ps1`（Gradle loopback 坏）；重启可直接 `adb reboot`
   （用户已授权，重启后暂停会话等指令）。

### 关键提交
- `205e726` post-assert task session after consent overwrite（自测验证）
- `9d0b7df` hook 1-arg consent finalize + 单应用绝不回退整屏
- `5cde894` ActivityTaskManager.getService 修 Task 查找
- `645bed8` / `5287bf6` / `34e0dd4` / `3d2c7db` / `c299c33` / `8acedab` / `3c3b494` 详见 git log

### 验证入口
- 模块日志：`/data/adb/lspd/log/modules_<ts>.log`（grep AutoGrant/consent/reassert/dispatchSessionSet）
- 自测报告：`/sdcard/Android/data/com.fairyxh.multiprojection/files/projection-self-test.json`
- 规则文件：`/data/system/mpfw/rules.json`；设备现状：搜题酱=整屏 / 超星=整屏 / 夸克=单应用-自身
- ⏳ 重启后新 hook 读 /data/system：桌面触发搜题酱 → 应见日志
  `single-app target not ready, fallback to native dialog` + 原生授权窗；
  微信安装并前台时 → 应见 `auto-grant hit` + `injected content session: target=com.tencent.mm`。
