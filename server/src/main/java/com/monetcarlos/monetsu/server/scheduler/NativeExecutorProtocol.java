package com.monetcarlos.monetsu.server.scheduler;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class NativeExecutorProtocol {
    private NativeExecutorProtocol() {}

    public static String formatBoost(int pid, int uid) {
        if (pid <= 0) {
            throw new IllegalArgumentException("BOOST 参数非法");
        }
        return String.format(Locale.ROOT, "BOOST pid=%d uid=%d", pid, uid);
    }

    public static String formatGame(int pid, int uid, SchedulerConfig.GameCorePolicy corePolicy) {
        if (pid <= 0 || corePolicy == null) {
            throw new IllegalArgumentException("GAME 参数非法");
        }
        return String.format(Locale.ROOT, "GAME pid=%d uid=%d policy=%d", pid, uid, corePolicy.ordinal());
    }

    public static String formatFrame(int pid, float frameMs) {
        if (pid <= 0 || !Float.isFinite(frameMs) || frameMs < 0.0f) {
            throw new IllegalArgumentException("FRAME 参数非法");
        }
        return String.format(Locale.ROOT, "FRAME pid=%d frame_ms=%.3f", pid, frameMs);
    }

    public static String formatThermal(float tempC, int thermalStatus) {
        if (!Float.isFinite(tempC) || thermalStatus < 0) {
            throw new IllegalArgumentException("THERMAL 参数非法");
        }
        return String.format(Locale.ROOT, "THERMAL temp_c=%.1f status=%d", tempC, thermalStatus);
    }

    public static String formatThermalStatus(int thermalStatus) {
        if (thermalStatus < 0) {
            throw new IllegalArgumentException("THERMAL 参数非法");
        }
        return String.format(Locale.ROOT, "THERMAL status=%d", thermalStatus);
    }

    public static Map<String, String> parseOkReply(String line) {
        if (line == null || line.isBlank()) {
            throw new IllegalStateException("原生执行器返回空响应");
        }
        String trimmed = line.trim();
        if (trimmed.startsWith("ERR")) {
            throw new IllegalStateException("原生执行器返回错误: " + trimmed);
        }
        if (!trimmed.equals("OK") && !trimmed.startsWith("OK ")) {
            throw new IllegalStateException("原生执行器响应格式非法: " + trimmed);
        }
        Map<String, String> result = new LinkedHashMap<>();
        if (trimmed.equals("OK")) {
            return result;
        }
        String[] tokens = trimmed.substring(3).split("\\s+");
        for (String token : tokens) {
            int eq = token.indexOf('=');
            if (eq > 0 && eq < token.length() - 1) {
                result.put(token.substring(0, eq), token.substring(eq + 1));
            }
        }
        return result;
    }
}
