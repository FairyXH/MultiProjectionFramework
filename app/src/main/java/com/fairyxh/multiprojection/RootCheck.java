package com.fairyxh.multiprojection;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Root 可用性检测（KernelSU/Magisk su）。
 *
 * <p>执行 {@code su -c id}，输出含 uid=0 且进程退出码为 0 视为可用；
 * 5 秒超时防卡死；任何异常视为不可用。仅用于权限提示，不影响系统行为。</p>
 */
public final class RootCheck {
    private static final long TIMEOUT_SECONDS = 5L;

    private RootCheck() {
    }

    /** 当前进程是否具备可用 root（以 su 实际执行结果为准）。 */
    public static boolean isRootAvailable() {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroy();
                return false;
            }
            if (p.exitValue() != 0) return false;
            StringBuilder sb = new StringBuilder(64);
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null && sb.length() < 256) {
                    sb.append(line).append('\n');
                }
            }
            return sb.indexOf("uid=0") >= 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}