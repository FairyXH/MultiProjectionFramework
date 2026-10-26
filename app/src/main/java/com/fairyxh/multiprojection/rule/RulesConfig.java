package com.fairyxh.multiprojection.rule;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 自动授权规则模型 + JSON 持久化。
 *
 * <p>规则结构：{@code appPkg}（申请授权的应用包名）、{@code mode}（录制范围模式）、
 * {@code targetPkg}（单应用-自定义模式下的目标可录制包名；自身模式为 null）。</p>
 *
 * <p>模式：{@link #MODE_FULL_SCREEN} 整屏 / {@link #MODE_SINGLE_SELF} 单应用-自身 /
 * {@link #MODE_SINGLE_TARGET} 单应用-自定义目标包名。</p>
 *
 * <p>文件存放在模块 App 的 files 目录（文件名为 {@code rules.json}）；保存时同步写入
 * /data/system/mpfw（su best-effort），system_server 直读该副本实时生效；副本缺失时经
 * ContentProvider 兜底。读写全部使用 UTF-8；解析失败时返回空列表。</p>
 */
public final class RulesConfig {
    /** 整屏录制。 */
    public static final int MODE_FULL_SCREEN = 0;
    /** 单个应用：只录申请方自身（它自己的包名）。 */
    public static final int MODE_SINGLE_SELF = 1;
    /** 单个应用：自定义可录制的目标包名。 */
    public static final int MODE_SINGLE_TARGET = 2;
    public static final int AUTO_RETURN_INHERIT = -1;
    public static final int AUTO_RETURN_OFF = 0;
    public static final int AUTO_RETURN_ON = 1;

    private static final String FILE_NAME = "rules.json";
    private static final String TAG = "MPFw-Rules";

    public static final class Rule {
        /** 申请授权的应用包名（规则命中条件）。 */
        public final String appPkg;
        /** 录制范围模式：MODE_FULL_SCREEN / MODE_SINGLE_SELF / MODE_SINGLE_TARGET。 */
        public final int mode;
        /** 单应用-自定义模式下要录制的目标包名；其他模式为 null。 */
        public final String targetPkg;
        /** Whether a raised single-app target returns to the previous task after capture starts. */
        public final int autoReturn;
        /** Return delay in milliseconds, or -1 to inherit the global default. */
        public final int autoReturnDelayMs;

        public Rule(String appPkg, int mode, String targetPkg) {
            this(appPkg, mode, targetPkg, AUTO_RETURN_INHERIT, -1);
        }

        public Rule(String appPkg, int mode, String targetPkg, int autoReturn) {
            this(appPkg, mode, targetPkg, autoReturn, -1);
        }

        public Rule(String appPkg, int mode, String targetPkg, int autoReturn,
                int autoReturnDelayMs) {
            this.appPkg = appPkg;
            this.mode = mode;
            this.targetPkg = targetPkg;
            this.autoReturn = normalizeAutoReturn(autoReturn);
            this.autoReturnDelayMs = Math.max(-1, autoReturnDelayMs);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Rule)) return false;
            Rule r = (Rule) o;
            return mode == r.mode
                    && autoReturn == r.autoReturn
                    && autoReturnDelayMs == r.autoReturnDelayMs
                    && java.util.Objects.equals(appPkg, r.appPkg)
                    && java.util.Objects.equals(targetPkg, r.targetPkg);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(appPkg, mode, targetPkg, autoReturn, autoReturnDelayMs);
        }

        @Override
        public String toString() {
            return "Rule{" + appPkg + ", mode=" + mode
                    + (targetPkg != null ? ", target=" + targetPkg : "")
                    + ", autoReturn=" + autoReturn
                    + ", delayMs=" + autoReturnDelayMs + "}";
        }
    }

    private RulesConfig() {}

    /** 读取规则列表；文件不存在或解析失败返回空列表。 */
    public static List<Rule> load(File dir) {
        try {
            File f = new File(dir, FILE_NAME);
            if (!f.exists() || !f.isFile()) return new ArrayList<>(0);
            byte[] bytes;
            try (FileInputStream in = new FileInputStream(f)) {
                bytes = new byte[(int) f.length()];
                int off = 0, n;
                while (off < bytes.length && (n = in.read(bytes, off, bytes.length - off)) > 0) {
                    off += n;
                }
            }
            return parse(new String(bytes, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Log.w(TAG, "load rules failed: " + t);
            return new ArrayList<>(0);
        }
    }

    /** 从 JSON 字符串解析规则列表（供 system_server 经 Provider 读取后解析）；异常返回空列表。 */
    public static List<Rule> parse(String json) {
        try {
            if (json == null || json.trim().isEmpty()) return new ArrayList<>(0);
            JSONArray arr = new JSONArray(json);
            List<Rule> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String appPkg = o.optString("appPkg");
                if (appPkg == null || appPkg.isEmpty()) continue;
                int mode = o.optInt("mode", MODE_FULL_SCREEN);
                String target = o.has("targetPkg") && !o.isNull("targetPkg") ? o.getString("targetPkg") : null;
                out.add(new Rule(appPkg, mode, target,
                        o.optInt("autoReturn", AUTO_RETURN_INHERIT),
                        o.optInt("autoReturnDelayMs", -1)));
            }
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "parse rules failed: " + t);
            return new ArrayList<>(0);
        }
    }

    /** 保存规则列表（原子写：先写临时文件再 rename）。 */
    public static boolean save(File dir, List<Rule> rules) {
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                Log.w(TAG, "mkdir failed: " + dir);
                return false;
            }
            String json = toJson(rules);
            File f = new File(dir, FILE_NAME);
            File tmp = new File(dir, FILE_NAME + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            if (f.exists() && !f.delete()) {
                Log.w(TAG, "delete old rules failed: " + f);
            }
            if (!tmp.renameTo(f)) {
                Log.w(TAG, "rename rules failed");
                return false;
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "save rules failed: " + t);
            return false;
        }
    }

    /** 将规则列表转成 JSON 数组字符串。 */
    public static String toJson(List<Rule> rules) {
        JSONArray arr = new JSONArray();
        if (rules != null) {
            for (Rule r : rules) {
                JSONObject o = new JSONObject();
                try {
                    o.put("appPkg", r.appPkg);
                    o.put("mode", r.mode);
                    if (r.targetPkg != null) o.put("targetPkg", r.targetPkg);
                    if (r.autoReturn != AUTO_RETURN_INHERIT) o.put("autoReturn", r.autoReturn);
                    if (r.autoReturnDelayMs >= 0) o.put("autoReturnDelayMs", r.autoReturnDelayMs);
                } catch (Throwable ignored) {
                }
                arr.put(o);
            }
        }
        return arr.toString();
    }

    /** 查找申请方对应的规则；无则返回 null。 */
    public static Rule findFor(List<Rule> rules, String appPkg) {
        if (rules == null || appPkg == null) return null;
        for (Rule r : rules) {
            if (appPkg.equals(r.appPkg)) return r;
        }
        return null;
    }

    /**
     * 将规则 JSON 同步到 system_server 可读的全局路径（root 写入）。
     *
     * <p>模块 App 自身无权限写 /data/system/mpfw/，必须经 su(root) 执行。
     * 若设备未授权 App 的 su 调用，此同步静默失败（规则仍保存在 App 私有目录，
     * 经 ContentProvider 兜底读取，查询会拉起 App 进程）。</p>
     */
    public static boolean syncToSystemPath(String rulesJson) {
        try {
            if (rulesJson == null) return false;
            Process p = Runtime.getRuntime().exec(new String[]{
                    "su", "-c",
                    "mkdir -p /data/system/mpfw && chmod 755 /data/system/mpfw && "
                            + "printf '%s' '" + rulesJson.replace("'", "'\\''")
                            + "' > /data/system/mpfw/rules.json.tmp && "
                            + "chmod 644 /data/system/mpfw/rules.json.tmp && "
                            + "mv /data/system/mpfw/rules.json.tmp /data/system/mpfw/rules.json"
            });
            if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroy();
                return false;
            }
            int code = p.exitValue();
            if (code != 0) {
                Log.w(TAG, "syncToSystemPath su failed: " + code);
            }
            return code == 0;
        } catch (Throwable t) {
            Log.w(TAG, "syncToSystemPath failed: " + t);
            return false;
        }
    }

    /**
     * App 前端读取规则：优先读本地私有缓存；不可读/为空时经 su 读后端权威文件
     * /data/system/mpfw/rules.json（Hook 后端存储，App 进程无权限直读 system_data_file，
     * 必须经 su）。前端只做同步，后端文件是唯一权威数据。
     */
    public static List<Rule> loadForApp(Context ctx) {
        String json = readSystemRulesViaSu();
        if (json != null && !json.isEmpty() && !"null".equals(json)) return parse(json);
        return ctx == null ? new ArrayList<>(0) : load(ctx.getFilesDir());
    }

    /** 经 su(root) 读取 /data/system/mpfw/rules.json；失败返回 null。 */
    public static String readSystemRulesViaSu() {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "cat " + RuleStore.SYSTEM_RULES_PATH});
            if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroy();
                return null;
            }
            if (p.exitValue() != 0) return null;
            StringBuilder sb = new StringBuilder();
            try (java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line);
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        } catch (Throwable t) {
            Log.w(TAG, "readSystemRulesViaSu failed: " + t);
            return null;
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) { }
            }
        }
    }

    /** 单应用规则的实际录制目标包名：自身=appPkg，自定义=targetPkg（可为 null）。 */
    public static String effectiveTargetPkg(Rule rule) {
        if (rule == null) return null;
        if (rule.mode == MODE_SINGLE_TARGET) return rule.targetPkg;
        return rule.appPkg;
    }

    private static int normalizeAutoReturn(int value) {
        return value == AUTO_RETURN_ON || value == AUTO_RETURN_OFF
                ? value : AUTO_RETURN_INHERIT;
    }
}
