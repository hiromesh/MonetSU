package com.monetcarlos.monetsu.server.scheduler;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class SchedulerConfigManager {
    private static final File DEFAULT_FILE = new File("/data/user_de/0/com.android.shell/monetsu-scheduler.json");
    private static final Gson GSON = new GsonBuilder().create();

    private final Path configPath;
    private SchedulerConfig current;

    public SchedulerConfigManager() {
        this(DEFAULT_FILE);
    }

    public SchedulerConfigManager(File file) {
        this.configPath = file.toPath();
        this.current = loadFromDisk();
    }

    public synchronized SchedulerConfig snapshot() {
        return current.copy();
    }

    public synchronized String toJson() {
        return GSON.toJson(current);
    }

    public synchronized SchedulerConfig updateFromJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("配置 JSON 不能为空");
        }
        SchedulerConfig parsed = GSON.fromJson(json, SchedulerConfig.class);
        if (parsed == null) {
            throw new IllegalArgumentException("配置 JSON 解析结果为空");
        }
        parsed.validate();
        writeToDisk(parsed);
        current = parsed.copy();
        return snapshot();
    }

    public static SchedulerConfig parseJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("配置 JSON 不能为空");
        }
        SchedulerConfig parsed = GSON.fromJson(json, SchedulerConfig.class);
        if (parsed == null) {
            throw new IllegalArgumentException("配置 JSON 解析结果为空");
        }
        parsed.validate();
        return parsed;
    }

    public static String serialize(SchedulerConfig config) {
        config.validate();
        return GSON.toJson(config);
    }

    private SchedulerConfig loadFromDisk() {
        if (Files.notExists(configPath)) {
            return new SchedulerConfig();
        }
        try {
            String raw = new String(Files.readAllBytes(configPath), StandardCharsets.UTF_8);
            SchedulerConfig parsed = GSON.fromJson(raw, SchedulerConfig.class);
            if (parsed == null) {
                throw new IllegalStateException("调度配置文件为空: " + configPath);
            }
            parsed.validate();
            return parsed;
        } catch (IOException error) {
            throw new IllegalStateException("读取调度配置失败: " + configPath, error);
        }
    }

    private void writeToDisk(SchedulerConfig config) {
        Path parent = configPath.toAbsolutePath().getParent();
        Path temporary = null;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            temporary = Files.createTempFile(parent, "monetsu-scheduler-", ".tmp");
            Files.write(temporary, GSON.toJson(config).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temporary, configPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
            temporary = null;
        } catch (IOException error) {
            throw new IllegalStateException("保存调度配置失败: " + configPath, error);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                }
            }
        }
    }
}
