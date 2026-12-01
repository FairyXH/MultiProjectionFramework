# API Reference — MultiProjection Framework

Updated: 2026-12-01

The module is hosted by **system_server and SystemUI** and injects nothing into third-party apps. Its external interface is therefore tiny: **one read-only ContentProvider** that hands the module app's rule list to `system_server`. This document describes that interface and the `rules.json` payload it carries.

---

## 1. Interface inventory

| Type | Identifier | Direction | Availability |
|---|---|---|---|
| ContentProvider | `content://com.fairyxh.multiprojection.rule/rules` | system_server ← module app | Read-only |
| File | `<app files>/rules.json` | module app internal | Internal |
| File | `/data/system/mpfw/rules.json` | system_server direct read (su sync) | Internal |

The module provides **no**:

- broadcast actions
- AIDL / Binder services
- HTTP routes
- public Kotlin/Java SDK for third parties

> Rationale: scope is strictly `system` and `com.android.systemui`. No third-party process is injected, so exposing an SDK would add attack surface with no purpose.

---

## 2. ContentProvider

### 2.1 Declaration

```xml
<provider
    android:name=".rule.RuleProvider"
    android:authorities="com.fairyxh.multiprojection.rule"
    android:exported="true"
    android:grantUriPermissions="false" />
```

### 2.2 Constants

| Constant | Value |
|---|---|
| `AUTHORITY` | `com.fairyxh.multiprojection.rule` |
| `CONTENT_URI` | `content://com.fairyxh.multiprojection.rule/rules` |

### 2.3 `query`

Signature follows `ContentProvider.query`, but only the return value matters.

| Parameter | Used | Notes |
|---|---|---|
| `uri` | Recommended: `CONTENT_URI` | The current implementation does not validate the path; every URI returns the same data |
| `projection` | Ignored | Always returns a single `json` column |
| `selection` | Ignored | — |
| `selectionArgs` | Ignored | — |
| `sortOrder` | Ignored | — |

**Returns**: a `MatrixCursor` with column `json`.

| Column | Type | Rows | Content |
|---|---|---|---|
| `json` | String | 0 or 1 | Rule array JSON; 0 rows when the file is missing, unreadable, or unparsable |

Read order (`RuleProvider.query`):

1. `RulesConfig.readSystemRulesViaSu()` — read `/data/system/mpfw/rules.json` via su;
2. otherwise read `files/rules.json` from the module app's private dir;
3. if neither is available, return an empty cursor (never throw, so `system_server` calls stay stable).

**Example (caller side)**:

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

Fixed value:

```text
application/json
```

### 2.5 Write operations

`insert` / `update` / `delete` all throw:

```text
UnsupportedOperationException("read-only")
```

**Design constraint**: the provider is `exported=true`, but read-only and carries only package names, an enum, and delays. Even if a third party reads it, no user imagery or credentials leak. The only write path is the module app's own UI.

---

## 3. `rules.json` structure

### 3.1 Schema

Top level is an array:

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

| Key | Type | Required | Default | Constraints |
|---|---|---|---|---|
| `appPkg` | string | yes | — | Package requesting capture; empty or missing entries are **skipped** |
| `mode` | int | no | `0` | `0` full screen / `1` single app, self / `2` single app, explicit target |
| `targetPkg` | string \| null | when `mode=2` | `null` | Package to record |
| `autoReturn` | int | no | `-1` | `-1` inherit global / `0` off / `1` on |
| `autoReturnDelayMs` | int | no | `-1` | `>=0` milliseconds; `-1` inherits global; values below `-1` are clamped to `-1` |

### 3.2 Mode constants

```java
MODE_FULL_SCREEN   = 0;  // full screen
MODE_SINGLE_SELF   = 1;  // record the requester's own task only
MODE_SINGLE_TARGET = 2;  // record targetPkg's task only
AUTO_RETURN_INHERIT = -1;
AUTO_RETURN_OFF     = 0;
AUTO_RETURN_ON      = 1;
```

### 3.3 Parsing behavior

- Encoding: UTF-8.
- Parse failure: returns an empty list, never throws (`RulesConfig.parse`).
- Unknown keys: ignored (only the five keys above are read).
- Writes: temp file followed by `rename`, so the file is replaced atomically.

---

## 4. Internal call chain (not a public contract)

Useful when matching logs:

```text
RulesTab (UI)
  └─ RulesConfig.save(filesDir, rules)
       ├─ files/rules.json                (atomic write)
       └─ su cp → /data/system/mpfw/rules.json

system_server
  └─ AutoGrantHook
       ├─ RulesConfig.readSystemRulesViaSu()   (preferred)
       └─ RuleProviderHelper.queryJson()       (fallback, via Provider)
            └─ RuleProvider.query()
```

The `/data/system/mpfw/` copy requires root. Without root, `system_server` can only obtain data through the provider — slightly higher latency, identical semantics.

---

## 5. Change policy

- The five `rules.json` keys are the current stable contract. New keys must stay backward compatible (older builds ignore unknown keys).
- The provider authority and URI path are treated as stable identifiers. Changing either requires updating `AndroidManifest.xml`, `RuleProvider.CONTENT_URI`, and `RuleProviderHelper` together.
- No cross-ROM stability is promised for hook points; that surface is not part of the API contract.
