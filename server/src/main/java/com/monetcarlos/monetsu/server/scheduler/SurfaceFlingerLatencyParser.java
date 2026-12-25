package com.monetcarlos.monetsu.server.scheduler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class SurfaceFlingerLatencyParser {
    private static final float MAX_VALID_DELTA_MS = 2000.0f;

    private SurfaceFlingerLatencyParser() {}

    public static final class ParseResult {
        public final List<Float> newIntervalsMs;
        public final long maxPresentTimeNs;
        public final boolean hasValidRows;

        public ParseResult(List<Float> newIntervalsMs, long maxPresentTimeNs, boolean hasValidRows) {
            this.newIntervalsMs = newIntervalsMs;
            this.maxPresentTimeNs = maxPresentTimeNs;
            this.hasValidRows = hasValidRows;
        }
    }

    public static List<String> selectCandidateLayers(String listOutput, String packageName) {
        if (listOutput == null || listOutput.isBlank() || packageName == null || packageName.isBlank()) {
            return List.of();
        }
        String needle = packageName + "/";
        List<String> blastSurfaceViews = new ArrayList<>();
        List<String> surfaceViews = new ArrayList<>();
        List<String> appWindows = new ArrayList<>();

        String[] lines = listOutput.split("\\r?\\n");
        for (String raw : lines) {
            String line = unwrapLayerLine(raw);
            if (line.isEmpty() || shouldSkipLayer(line) || !containsPackageLayer(line, needle)) {
                continue;
            }
            if (isSurfaceViewBlast(line)) {
                blastSurfaceViews.add(line);
            } else if (isSurfaceView(line)) {
                surfaceViews.add(line);
            } else if (line.startsWith(needle) || line.startsWith("VRI-" + needle)) {
                appWindows.add(0, line);
            } else {
                appWindows.add(line);
            }
        }

        List<String> ordered = new ArrayList<>(blastSurfaceViews.size() + surfaceViews.size() + appWindows.size());
        ordered.addAll(blastSurfaceViews);
        ordered.addAll(surfaceViews);
        ordered.addAll(appWindows);
        return ordered;
    }

    public static ParseResult extractNewFrameIntervals(String latencyOutput, long lastPresentTimeNs) {
        if (latencyOutput == null || latencyOutput.isBlank()) {
            return new ParseResult(List.of(), lastPresentTimeNs, false);
        }
        String[] lines = latencyOutput.split("\\r?\\n");
        List<Long> presentTimes = new ArrayList<>();
        // 首行为屏幕刷新周期（纳秒），后续每行包含三个时间戳字段。
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] cols = line.split("\\s+");
            if (cols.length < 3) {
                continue;
            }
            long actualPresentNs;
            try {
                actualPresentNs = Long.parseLong(cols[1]);
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (actualPresentNs <= 0L || actualPresentNs == Long.MAX_VALUE) {
                continue;
            }
            presentTimes.add(actualPresentNs);
        }

        if (presentTimes.isEmpty()) {
            return new ParseResult(List.of(), lastPresentTimeNs, false);
        }

        Collections.sort(presentTimes);
        long maxPresentNs = presentTimes.get(presentTimes.size() - 1);
        // 首次采集或图层重置时仅记录锚点，避免将历史旧帧误判为当前负载。
        if (lastPresentTimeNs <= 0L || maxPresentNs < lastPresentTimeNs) {
            return new ParseResult(List.of(), maxPresentNs, true);
        }

        List<Float> intervals = new ArrayList<>();
        long previousNs = lastPresentTimeNs;
        for (long currentNs : presentTimes) {
            if (currentNs <= previousNs) {
                continue;
            }
            float deltaMs = (currentNs - previousNs) / 1_000_000.0f;
            if (deltaMs > 0.0f && deltaMs <= MAX_VALID_DELTA_MS) {
                intervals.add(deltaMs);
            }
            previousNs = currentNs;
        }
        return new ParseResult(intervals, maxPresentNs, true);
    }

    public static float summarizeFrameMs(List<Float> intervalsMs) {
        if (intervalsMs == null || intervalsMs.isEmpty()) {
            throw new IllegalArgumentException("帧间隔列表不能为空");
        }
        List<Float> sorted = new ArrayList<>(intervalsMs);
        Collections.sort(sorted);
        int index = ((sorted.size() - 1) * 3) / 4;
        return sorted.get(index);
    }

    public static int layerTier(String layer) {
        if (isSurfaceViewBlast(layer)) {
            return 0;
        }
        if (isSurfaceView(layer)) {
            return 1;
        }
        return 2;
    }

    private static boolean isSurfaceViewBlast(String line) {
        return isSurfaceView(line) && line.contains("(BLAST)");
    }

    private static boolean isSurfaceView(String line) {
        return line.startsWith("SurfaceView[") || line.contains(" SurfaceView[");
    }

    private static String unwrapLayerLine(String raw) {
        String line = raw.trim();
        if (line.startsWith("RequestedLayerState{") && line.endsWith("}")) {
            line = line.substring("RequestedLayerState{".length(), line.length() - 1).trim();
            int cut = line.length();
            String[] suffixes = {" parentId=", " relativeParentId=", " z=", " layerStack="};
            for (String suffix : suffixes) {
                int index = line.indexOf(suffix);
                if (index > 0 && index < cut) {
                    cut = index;
                }
            }
            line = line.substring(0, cut).trim();
        }
        return line;
    }

    private static boolean shouldSkipLayer(String line) {
        return line.startsWith("Background for ")
                || line.startsWith("Bounds for ")
                || line.startsWith("Letterbox")
                || line.startsWith("ImeContainer")
                || line.startsWith("Dim Layer")
                || line.startsWith("BBQWrapper")
                || line.startsWith("Wallpaper")
                || line.startsWith("Task=")
                || line.startsWith("Input Consumer")
                || line.startsWith("ActivityRecord{")
                || line.startsWith("Surface(name=")
                || line.contains("ActivityRecordInputSink ")
                || line.contains("animation-leash");
    }

    private static boolean containsPackageLayer(String line, String needle) {
        int start = 0;
        while (true) {
            int index = line.indexOf(needle, start);
            if (index < 0) {
                return false;
            }
            if (index == 0) {
                return true;
            }
            char prev = line.charAt(index - 1);
            if (prev == '[' || prev == ' ' || prev == '-' || prev == ':') {
                return true;
            }
            start = index + 1;
        }
    }
}
