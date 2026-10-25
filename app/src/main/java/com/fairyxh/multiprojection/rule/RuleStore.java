package com.fairyxh.multiprojection.rule;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 自动授权规则读取（system_server 侧使用，Hook 层即后端）。
 *
 * <p><b>主路径</b>：直读 {@code /data/system/mpfw/rules.json}。
 * /data/system 由 system_server（uid=1000）拥有，system 可读可写；
 * 规则由模块 App（前端）在用户编辑后经 su(root) 同步写入，Hook 每次实时读取，
 * <b>不依赖 App 进程存活</b>（App 不允许后台常驻）。</p>
 *
 * <p><b>兜底路径</b>：ContentProvider（content://com.fairyxh.multiprojection.rule/rules），
 * 仅当 /data/system 副本缺失时使用；查询会拉起模块 App 进程。</p>
 *
 * <p><b>不要用 external files 路径</b>（/sdcard/Android/data/.../files/rules.json）：
 * Android 11+ FUSE 限制非属主 UID 访问 Android/data 子树，实测 uid=1000(system) 读取
 * 该目录返回 Permission denied，system_server 永远读不到 external 副本。</p>
 */
public final class RuleStore {
    /** system_server 可读的全局规则文件（root 写入，system 读取）。 */
    public static final String SYSTEM_RULES_PATH = "/data/system/mpfw/rules.json";
    private static final String TAG = "MPFw-Rules";
    /** 成功来源只记一次，避免每次 hasProjectionPermission 刷日志。 */
    private static volatile boolean sLoadedLogged;
    private static volatile long sLastEmptyLogTs;

    /** 读取规则列表；主路径失败则回退 Provider；全部失败返回空列表（不影响系统行为）。 */
    public static List<RulesConfig.Rule> loadRules(Context context) {
        String json = readRulesFile(SYSTEM_RULES_PATH);
        String source = "file:" + SYSTEM_RULES_PATH;
        if (json == null || json.isEmpty() || "null".equals(json)) {
            json = RuleProviderHelper.loadRulesJson(context);
            source = "provider";
        }
        if (json == null || json.isEmpty() || "null".equals(json)) {
            logEmptyOnce();
            return new ArrayList<>(0);
        }
        List<RulesConfig.Rule> rules = RulesConfig.parse(json);
        if (!rules.isEmpty()) {
            if (!sLoadedLogged) {
                sLoadedLogged = true;
                Log.i(TAG, "rules loaded from " + source + " (" + rules.size() + ")");
            }
        } else {
            logEmptyOnce();
        }
        return rules;
    }

    private static void logEmptyOnce() {
        long now = System.currentTimeMillis();
        if (now - sLastEmptyLogTs < 30000L) return;
        sLastEmptyLogTs = now;
        Log.i(TAG, "no rules available (system file missing, provider empty/unavailable)");
    }

    /** 命中规则则返回对应规则，否则 null。 */
    public static RulesConfig.Rule findRule(Context context, String appPkg) {
        if (appPkg == null || appPkg.isEmpty()) return null;
        return RulesConfig.findFor(loadRules(context), appPkg);
    }

    /** 直读指定 JSON 规则文件（system_server 进程 uid=1000 可读）；失败返回 null。 */
    public static String readRulesFile(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || !f.isFile() || f.length() > 64 * 1024) return null;
            byte[] bytes = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, n;
                while (off < bytes.length && (n = in.read(bytes, off, bytes.length - off)) > 0) {
                    off += n;
                }
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 兼容旧调用：直读 /data/system/mpfw/rules.json。 */
    public static String readSystemRulesFile() {
        return readRulesFile(SYSTEM_RULES_PATH);
    }
}