# API 参考 — MultiProjection Framework

更新：2026-12-01

模块以 **system_server 与 SystemUI 为宿主**，不向第三方应用注入代码。因此它对外的接口面很小：**一个只读 ContentProvider**，用于把模块 App 的规则列表交给 `system_server`。本文档描述该接口与它承载的 `rules.json` 数据结构。

---

## 1. 接口总览

| 类型 | 标识 | 方向 | 可用性 |
|---|---|---|---|
| ContentProvider | `content://com.fairyxh.multiprojection.rule/rules` | system_server ← 模块 App | 只读 |
| 文件 | `<app files>/rules.json` | 模块 App 自用 | 内部 |
| 文件 | `/data/system/mpfw/rules.json` | system_server 直读（su 同步） | 内部 |

模块**不提供**：

- 广播 Action
- AIDL / Binder 服务
- HTTP 路由
- 可供第三方调用的 Kotlin/Java 公共 SDK

> 原因：模块作用域严格限定 `system` 与 `com.android.systemui`。任何第三方进程都不在注入范围内，暴露 SDK 没有意义且会扩大攻击面。

---

## 2. ContentProvider

### 2.1 声明

```xml
<provider
    android:name=".rule.RuleProvider"
    android:authorities="com.fairyxh.multiprojection.rule"
    android:exported="true"
    android:grantUriPermissions="false" />
```

### 2.2 常量

| 常量 | 值 |
|---|---|
| `AUTHORITY` | `com.fairyxh.multiprojection.rule` |
| `CONTENT_URI` | `content://com.fairyxh.multiprojection.rule/rules` |

### 2.3 `query`

签名沿用 `ContentProvider.query`，但实现只关心 URI 与返回值。

| 参数 | 是否使用 | 说明 |
|---|---|---|
| `uri` | 建议传 `CONTENT_URI` | 当前实现不校验 path，任何 URI 都返回同一份数据 |
| `projection` | 忽略 | 固定返回单列 `json` |
| `selection` | 忽略 | — |
| `selectionArgs` | 忽略 | — |
| `sortOrder` | 忽略 | — |

**返回**：`MatrixCursor`，列名 `json`。

| 列 | 类型 | 行数 | 内容 |
|---|---|---|---|
| `json` | String | 0 或 1 | 规则数组 JSON；文件不存在 / 读取失败 / 解析失败时为 0 行 |

读取顺序（`RuleProvider.query`）：

1. `RulesConfig.readSystemRulesViaSu()` —— 通过 su 读 `/data/system/mpfw/rules.json`；
2. 失败则读模块 App 私有目录的 `files/rules.json`；
3. 两者都不可用 → 返回空 Cursor（不抛异常，保证 system_server 侧调用稳定）。

**示例（调用方视角）**：

```java
Cursor c = resolver.query(
        Uri.parse("content://com.fairyxh.multiprojection.rule/rules"),
        null, null, null, null);
String json = null;
if (c != null) {
    try {
        if (c.moveToFirst()) json = c.getString(c.getColumnIndexOrThrow("json"));
    } finally {
        c.close();
    }
}
```

### 2.4 `getType`

返回固定值：

```text
application/json
```

### 2.5 写操作

`insert` / `update` / `delete` 全部抛出：

```text
UnsupportedOperationException("read-only")
```

**设计约束**：Provider 以 `exported=true` 暴露，但只读且内容仅为「包名 + 枚举 + 延时」——即使被第三方读取，也不泄露用户画面或凭据。写入口只有模块 App 自身的 UI。

---

## 3. `rules.json` 数据结构

### 3.1 Schema

顶层为数组：

```json
[
  {
    "appPkg": "com.example.requester",
    "mode": 2,
    "targetPkg": "com.example.target",
    "autoReturn": 1,
    "autoReturnDelayMs": 300
  }
]
```

| 键 | 类型 | 必填 | 默认 | 约束 |
|---|---|---|---|---|
| `appPkg` | string | 是 | — | 申请授权的包名；为空字符串或缺失的记录被**跳过** |
| `mode` | int | 否 | `0` | `0` 整屏 / `1` 单应用·自身 / `2` 单应用·指定目标 |
| `targetPkg` | string \| null | `mode=2` 时必填 | `null` | 被录制的目标包名 |
| `autoReturn` | int | 否 | `-1` | `-1` 继承全局 / `0` 关闭 / `1` 开启 |
| `autoReturnDelayMs` | int | 否 | `-1` | `≥0` 毫秒；`-1` 继承全局；小于 `-1` 会被钳到 `-1` |

### 3.2 模式常量

```java
MODE_FULL_SCREEN   = 0;  // 整屏
MODE_SINGLE_SELF   = 1;  // 只录申请方自身任务
MODE_SINGLE_TARGET = 2;  // 只录 targetPkg 的任务
AUTO_RETURN_INHERIT = -1;
AUTO_RETURN_OFF     = 0;
AUTO_RETURN_ON      = 1;
```

### 3.3 解析行为

- 编码：UTF-8。
- 解析失败：返回空列表，不抛异常（`RulesConfig.parse`）。
- 未知键：忽略（只读取上述 5 个键）。
- 写入：先写临时文件再 `rename`，保证原子性。

---

## 4. 内部调用链（非公开契约）

便于调试时对照日志：

```text
RulesTab (UI)
  └─ RulesConfig.save(filesDir, rules)
       ├─ files/rules.json                （原子写）
       └─ su cp → /data/system/mpfw/rules.json

system_server
  └─ AutoGrantHook
       ├─ RulesConfig.readSystemRulesViaSu()   （首选）
       └─ RuleProviderHelper.queryJson()       （兜底，走 Provider）
            └─ RuleProvider.query()
```

`/data/system/mpfw/` 副本需要 root。没有 root 时 system_server 只能通过 Provider 取数据，延迟略高但语义一致。

---

## 5. 变更策略

- `rules.json` 的 5 个键是当前稳定契约；新增键必须保持向后兼容（旧版本忽略未知键）。
- Provider authority 与 URI path 视为稳定标识，变更需同步修改 `AndroidManifest.xml`、`RuleProvider.CONTENT_URI` 与 `RuleProviderHelper`。
- 本模块不承诺跨 ROM 的 Hook 点稳定性；那部分不属于 API 契约。
