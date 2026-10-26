# 环境与构建

## 目标与工具链

- 实机验证：OnePlus PKG110，Android 15 / ColorOS 15，LSPosed/libxposed API 102。
- Windows 构建：JDK 17、Android SDK platform 37.1、build-tools 37.0.0、项目 Gradle Wrapper。
- 应用包名：`com.fairyxh.multiprojection`；作用域：`system` 和 `com.android.systemui`。
- Java 模块，无 NDK/CMake 依赖。`libxposed` API 以 `compileOnly` 链接。

## Release 构建

在仓库根目录运行：

```powershell
pwsh -NoProfile -File scripts/build-release.ps1
```

脚本读取 `D:\Files\Develop\Android\keystore\Key信息.txt` 和 `ZhangKey.jks`，将签名配置仅作为当前构建进程环境变量传给 Gradle；构建结束后移除变量。Gradle 命令固定带 `--console=plain --no-daemon`，完整输出重定向到 `artifacts/release/build.log`，失败时只显示最后 100 行。签名密钥不可提交到仓库。

成功产物：`artifacts/release/MPFw-v<version>.apk` 与同名 `.sha256`。`app/build/outputs/apk/release/app-release.apk` 为 Gradle 原始产物。`GitVersion` 使用 Git 提交次数和 `version.properties` 历史上限决定版本号，因此构建发布包前要先完成提交。

## 本地调试

```powershell
.\gradlew.bat :app:assembleDebug --console=plain --no-daemon *> artifacts/manual/build-debug.log
Get-Content artifacts/manual/build-debug.log -Tail 80
```

如果 Gradle 无法取得依赖，`scripts/build-manual-apk.ps1` 可使用已缓存的 API JAR 和本机 SDK 构建调试安装包；它不启用 release 的 R8 收缩流程，不能代替正式发布验证。

## 目录

| 路径 | 内容 |
|---|---|
| `app/src/main/java/.../rule` | 规则、授权、任务录制、会话与进程保护 |
| `app/src/main/java/.../ui` | 模块 App 与设置界面 |
| `app/src/main/resources/META-INF/xposed` | libxposed 入口、作用域与模块元数据 |
| `docs` | 使用、验证、适配和早期系统分析 |
| `artifacts` | 构建与诊断产物，默认不提交 |
