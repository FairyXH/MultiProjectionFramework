<div align="center">
<h1>MultiProjection Framework</h1>
<p>An LSPosed MediaProjection policy framework: auto-grant screen capture per app and constrain the source to the full screen, the requester's own task, or a chosen app's task.</p>
<img src="https://img.shields.io/badge/platform-LSPosed%20%7C%20libxposed%20102-orange" alt="LSPosed"><img src="https://img.shields.io/badge/Android-15%20%2F%20ColorOS%2015-3DDC84" alt="Android"><img src="https://img.shields.io/badge/minSdk-28-blue" alt="minSdk"><img src="https://img.shields.io/badge/Java-17-ED8B00" alt="Java"><img src="https://img.shields.io/badge/status-release%20paused-red" alt="status">
</div>

<p align="center">
🇨🇳 <a href="./README.md">简体中文</a> | 🇺🇸 <a href="./README.en.md">English</a>
</p>

## Table of Contents

- [Introduction](#introduction)
- [Features](#features)
- [Requirements](#requirements)
- [Installation](#installation)
- [Quick Start](#quick-start)
- [Usage](#usage)
- [How It Works](#how-it-works)
- [API Reference](#api-reference)
- [Configuration](#configuration)
- [Project Structure](#project-structure)
- [FAQ](#faq)
- [Contributing](#contributing)
- [License](#license)

## Introduction

MultiProjection Framework (MPFw) runs inside **system_server** and **SystemUI** and intercepts Android's MediaProjection grant chain:

- apps matching a rule get **auto-granted without the system dialog**;
- the capture source can be pinned to the **full screen**, the **requester's own task**, or a **chosen third-party app's task**;
- projection sessions are isolated per requester so a new capture does not evict an existing one;
- when the target app is not foreground, MPFw can **temporarily raise it** to produce frames and optionally **return** to the previous task afterwards.

Apps matching no rule keep the stock system grant flow; the module does not touch their sessions.

> [!WARNING]
> **Release paused (2026-10-27)**: on the target device, with both Quark and a homework app configured as full-screen rules and taking screenshots alternately, projection sessions accumulate and trip the `system_server` Watchdog. The current commit **must not be shipped as stable**. Reproduction and handoff notes live in [`docs/HANDOFF_2026-10-27.md`](docs/HANDOFF_2026-10-27.md).

## Features

| Capability | Status | Notes |
|---|---|---|
| Rule management | Implemented | Add / edit / delete rules in the module app; app picker supports search |
| Capture range | Implemented | `0` full screen; `1` single app, self; `2` single app, explicit target |
| Auto grant | Implemented | Only rule hits skip the dialog; everything else uses the system flow |
| Background target policy | Implemented | Temporarily raise the target task, or cancel the capture; cancels when the task is gone |
| Auto return | Implemented | Global default plus per-rule override; `0 ms` delay allowed |
| Session isolation | Partial | Token layer done; two apps alternating full-screen still accumulates sessions (release blocker) |
| Process protection | Implemented | Only for rule-matched, granted, actively projecting requesters; released on stop |
| Static frame refresh | Implemented | Periodically rebuilds the task mirror so a still target keeps emitting frames |
| Range-choice enhancement | Implemented | SystemUI dialog offers full-screen / single-app options, device-dependent |

## Requirements

Values below come from `app/build.gradle.kts` and `gradle/libs.versions.toml`:

| Item | Value |
|---|---|
| `minSdk` | 28 |
| `targetSdk` | 37 |
| `compileSdk` | 37 (minor API level 1) |
| AGP | 9.1.1 |
| libxposed API | 102.0.0 (`compileOnly`; supplied by the framework at runtime) |
| Java | 17 (`sourceCompatibility` / `targetCompatibility`) |
| Windows build toolchain | JDK 17, Android SDK 37.1, build-tools 37.0.0 |
| Module metadata | `minApiVersion=102`, `targetApiVersion=102`, `staticScope=true` |

**Runtime prerequisites**:

- Root + **LSPosed** (or Vector 2.2 / LSPatch 1.2, i.e. any framework providing libxposed API 102).
- Scope contains **only** `system` (system_server) and `com.android.systemui`. No third-party app is injected.
- Verified on OnePlus PKG110 / Android 15 / ColorOS 15. Other ROMs must be checked item by item against [`docs/ADAPTATION.md`](docs/ADAPTATION.md).

## Installation

<details>
<summary>Expand: install and enable</summary>

1. Obtain a signed APK. Release builds are produced by `scripts/build-release.ps1` into `artifacts/release/MPFw-v<version>.apk` (releases are paused; build it yourself).
2. Install the APK (package `com.fairyxh.multiprojection`).
3. Open **LSPosed** → Modules → enable **MultiProjection Framework**.
4. Check scope: **System Framework** + **SystemUI**.
5. **Reboot the device manually.** libxposed hook code loads when system_server / SystemUI start; restarting apps is not enough.
6. Open the module app and create your first rule under "Rules".

</details>

> [!WARNING]
> Only add rules for apps that genuinely need silent granting. A rule hit skips the system consent dialog, so the user loses the awareness step for that app's capture.

## Quick Start

```powershell
# Windows release build (reads local keystore env vars, builds, emits SHA-256)
pwsh -NoProfile -File scripts/build-release.ps1

# Local debug build
.\gradlew.bat :app:assembleDebug --console=plain --no-daemon *> artifacts/manual/build-debug.log
Get-Content artifacts/manual/build-debug.log -Tail 80
```

The version comes from `buildSrc/src/main/java/GitVersion.java`, which takes the larger of the Git commit count and the `version.properties` high-water mark — **commit before building a release**. Current `VERSION_CODE=60`.

## Usage

### 1. Create rules

Module app → "Rules" → add:

| Field | Meaning | Values |
|---|---|---|
| Requester app | Package that triggers the rule | Any installed app |
| Capture range | What gets recorded | Full screen / single app, self / single app, explicit target |
| Target app | Only for "single app, explicit target" | Any installed app |
| Auto return | Whether to return after raising the target | Inherit / off / on |
| Return delay | Wait before returning | `>= 0 ms`; `-1` inherits |

Saving writes `rules.json` into the module app's private dir and best-effort mirrors it to `/data/system/mpfw/` (needs su) so `system_server` can read it live.

### 2. Trigger capture

Let the requester start capture normally (`createScreenCaptureIntent` → `MediaProjection`). When a rule matches, the dialog is skipped and the system builds a recording session with the configured range.

### 3. Global settings

The "Settings" tab provides:

- background-target policy (raise temporarily / cancel capture);
- default auto-return value and delay;
- display/theme options.

### 4. When changes take effect

| Change | Activation |
|---|---|
| Rule add / edit / delete | Immediate (system_server re-reads the synced file) |
| Module app UI | Immediate |
| Hook code update / first enable | **Manual device reboot** |

## How It Works

### Module layout (experimental diagram)

```mermaid
graph TD
    A[Module app<br/>com.fairyxh.multiprojection] -->|writes rules.json| B["/data/system/mpfw/rules.json"]
    A -->|exports RuleProvider| C[content://.../rules]
    D[system_server] -->|su direct read| B
    D -->|Provider fallback| C
    D --> D1[AutoGrantHook]
    D --> D2[MultiSessionHook]
    D --> D3[MultiDisplayRecordingHook]
    D --> D4[TaskFrameHeartbeat]
    D --> D5[ProjectionProcessProtection]
    E[SystemUI] --> E1[RangeChoiceHook]
```

### Injection method

- Entry class: `com.fairyxh.multiprojection.ModuleEntry`, extending `io.github.libxposed.api.XposedModule`.
- Entry declaration: `app/src/main/resources/META-INF/xposed/java_init.list`.
- Scope: `META-INF/xposed/scope.list`, only `system` and `com.android.systemui`.
- Metadata: `META-INF/xposed/module.prop` (`minApiVersion=102`, `exceptionMode=protective`, `autoHotReload=false`).
- No `assets/xposed_init` and no classic manifest Xposed markers — discovery is entirely libxposed-modern.

Process filtering happens in `TemplateConfig.shouldHookProcess()`, which explicitly skips satellite processes such as `:push`, `:pushservice`, `:gameservice`, `:anticheat`, and `:sandboxed_process`.

### Permission model

The module **creates no privileged service**. All capability comes from two already-privileged hosts:

| Host | Privilege source | Purpose |
|---|---|---|
| `system_server` (uid 1000) | LSPosed injection | Hook `MediaProjectionManagerService`, `ContentRecordingController`, `ContentRecorder`, `ActivityManagerService` |
| `com.android.systemui` | LSPosed injection | Hook the consent dialog's option builder to restore the single-app choice |

`system_server` runs as uid 1000, **not root**, so it cannot read the module app's private dir (`/data/user/0/...`, mode 0600). Rules are therefore delivered over two channels:

1. `su` copies `rules.json` to `/data/system/mpfw/`, which system_server reads directly;
2. when that copy is unavailable, a read-only exported `ContentProvider` returns the JSON string.

### Key hook points

| Class | Method | Purpose |
|---|---|---|
| `com.android.server.media.projection.MediaProjectionManagerService$BinderService` | `createProjection` / `getProjection` | Skip consent and create the projection for rule hits |
| `MediaProjectionManagerService` | `startProjectionLocked` / `stopProjectionLocked` / `isCurrentProjection` | Session isolation so a new projection does not evict the old one |
| `MediaProjectionManagerService$CallbackDelegate` | `dispatch*` | Filter callbacks per projection instead of broadcasting |
| `com.android.server.wm.ContentRecordingController` | `setContentRecordingSessionLocked` | Replace global single-session semantics |
| `com.android.server.wm.ContentRecorder` | start/stop and frame output | Heartbeat-driven mirror rebuild for still content |
| `android.view.ContentRecordingSession` | constructor / fields | `RECORD_CONTENT_DISPLAY=0` (full screen), `RECORD_CONTENT_TASK=1` (single app) |
| `com.android.server.am.ActivityManagerService` / `ProcessList` | oomAdj paths | Protect the requester process while projecting |
| `MediaProjectionPermissionDialogDelegate$Companion.createOptionList` | return value | Restore the single-app option in SystemUI |

> Class and method names above come from the local decompilation record in `docs/HOOK_POINTS.md` and the `Class.forName` constants in `rule/*.java`. ColorOS private implementations differ from AOSP; re-verify on any other ROM.

### End-to-end call chain

```text
Third-party app: createScreenCaptureIntent()
   ▼
SystemUI: MediaProjectionPermissionActivity (skipped on rule hit)
   ▼
MediaProjectionManagerService$BinderService.createProjection(uid, pkg, type=0)
   ▼
MediaProjection.start(callback) → startProjectionLocked
   ▼
App.createVirtualDisplay(surface) → notifyVirtualDisplayCreated(displayId)
   ▼
ContentRecordingSession (DISPLAY or TASK)
   ▼
WindowManagerService.setContentRecordingSession → ContentRecordingController
   ▼
DisplayContent → ContentRecorder → SurfaceControl / SurfaceFlinger
```

The module's changes concentrate in `MediaProjectionManagerService` (grant and session table) and `ContentRecordingController` (multi-session semantics). `ContentRecorder` remains one mirror Surface per Display, bounded by SurfaceFlinger — the root reason "multiple parallel mirrors of the same Display" cannot be done in pure Java. See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) section 7.

### Process protection

`ProjectionProcessProtection` raises the requester's priority only when three conditions hold: rule matched, granted, actively projecting. It releases as soon as the session stops or the process dies, so no long-lived oomAdj mutation remains.

## API Reference

The module exposes exactly one data interface: a read-only `ContentProvider`. Full contract in [`docs/API.en.md`](docs/API.en.md).

| Item | Value |
|---|---|
| Authority | `com.fairyxh.multiprojection.rule` |
| URI | `content://com.fairyxh.multiprojection.rule/rules` |
| Methods | `query` only; `insert` / `update` / `delete` throw `UnsupportedOperationException` |
| Result | Single column `json`, one row, rule array JSON |
| MIME | `application/json` |

There are **no** broadcast actions and no HTTP routes.

## Configuration

### Rule file `rules.json`

```json
[
  {
    "appPkg": "<requester package>",
    "mode": 0,
    "targetPkg": null,
    "autoReturn": -1,
    "autoReturnDelayMs": -1
  }
]
```

| Key | Type | Values | Notes |
|---|---|---|---|
| `appPkg` | string | package name | Rule match key; empty entries are skipped |
| `mode` | int | `0` / `1` / `2` | Full screen / single app self / single app target |
| `targetPkg` | string? | package name or `null` | Only for `mode=2` |
| `autoReturn` | int | `-1` / `0` / `1` | Inherit / off / on |
| `autoReturnDelayMs` | int | `>=0` or `-1` | Delay in ms; `-1` inherits |

### Module metadata `module.prop`

```properties
id=com.fairyxh.multiprojection
name=MultiProjection Framework
version=v0.1.0
versionCode=1
author=<author>
description=<module description>
minApiVersion=102
targetApiVersion=102
staticScope=true
autoHotReload=false
exceptionMode=protective
```

> [!WARNING]
> Signing keys and passwords live outside the repository in a local keystore directory and are passed to Gradle via `TEMPLATE_KS_PATH` / `TEMPLATE_KS_PASS` / `TEMPLATE_KEY_ALIAS` / `TEMPLATE_KEY_PASS`. **Never commit a keystore, password, or certificate fingerprint.**

## Project Structure

```text
MultiProjectionFramework/
├── app/src/main/
│   ├── java/com/fairyxh/multiprojection/
│   │   ├── ModuleEntry.java              # libxposed entry
│   │   ├── Bootstrap.java                # per-process init
│   │   ├── TemplateConfig.java           # scope / process filter / toggles
│   │   ├── RangeChoiceHook.java          # SystemUI range choice
│   │   ├── Diagnostics.java              # read-only diagnostics
│   │   ├── rule/
│   │   │   ├── AutoGrantHook.java        # auto grant
│   │   │   ├── MultiSessionHook.java     # session table rework
│   │   │   ├── MultiDisplayRecordingHook.java
│   │   │   ├── TaskFrameHeartbeat.java   # static frame heartbeat
│   │   │   ├── ProjectionProcessProtection.java
│   │   │   ├── RuleProvider.java         # read-only ContentProvider
│   │   │   ├── RulesConfig.java          # rule model + JSON
│   │   │   └── CaptureSettings.java
│   │   └── ui/                           # module app UI
│   ├── res/                              # icons and strings
│   └── resources/META-INF/xposed/        # java_init.list / scope.list / module.prop
├── buildSrc/src/main/java/GitVersion.java
├── docs/                                 # architecture, hook points, adaptation, verification, risks
├── scripts/                              # release build, debug build, on-device self test
├── tests/                                # host stubs + Java/doc/tool tests
├── tools/                                # reverse-engineering helpers
├── artifacts/                            # build output (not committed)
└── version.properties
```

## FAQ

**Q: Rules are saved but the consent dialog still appears.**
Check in order: scope includes "System Framework"; the device was **rebooted** after changing hook code; `/data/system/mpfw/rules.json` was written (needs su); the `MPFw` log tag shows no rule parse failure.

**Q: The target app is backgrounded and the capture is black.**
Single-app capture needs the target task in a capturable state. Enable "raise temporarily" and allow enough return delay; the requester's frame timing also matters.

**Q: Two apps recording full screen at once hangs the system.**
Known release blocker, see [`docs/HANDOFF_2026-10-27.md`](docs/HANDOFF_2026-10-27.md). Avoid alternating full-screen rules for now.

**Q: What happens if the target app of a single-app rule is uninstalled?**
That capture fails outright and does **not** fall back to full screen. This is deliberate: never record content the user did not intend to expose.

**Q: Why `minSdk` 28 with `compileSdk` 37?**
`compileSdk` is a build-time requirement (API 37 classes are used); `minSdk=28` matches the Android 9 runtime floor of Vector / LSPatch.

## Contributing

- Read [`docs/ADAPTATION.md`](docs/ADAPTATION.md) first: `MediaProjectionManagerService` and `ContentRecordingController` differ substantially across ROMs.
- Any hook-point change must update `docs/HOOK_POINTS.md` and `docs/ARCHITECTURE.md`.
- Run the Java and documentation tests under `tests/`; `scripts/run-device-self-test.ps1` is the on-device entry point.
- Never commit `artifacts/`, logs, or keystore files.

## License

CC BY-NC-ND 4.0 (see `LICENSE`; SPDX: `CC-BY-NC-ND-4.0`).

The license forbids commercial use and derivative works. Confirm the terms before submitting improvements; the project is distributed as-is with no warranty.

> This project modifies system-level MediaProjection behavior. Use it only on devices you own and in environments you are authorized to test; compliance responsibility for bypassing system capture consent rests with the user.
