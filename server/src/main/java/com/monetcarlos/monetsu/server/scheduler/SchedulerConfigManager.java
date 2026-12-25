package com.monetcarlos.monetsu.server.scheduler;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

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
        SchedulerConfig parsed = parseJson(json);
        writeToDisk(parsed);
        current = parsed.copy();
        return snapshot();
    }

    public static SchedulerConfig parseJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("配置 JSON 不能为空");
        }
        JsonElement rootElement = JsonParser.parseString(json);
        if (!rootElement.isJsonObject()) {
            throw new IllegalArgumentException("配置 JSON 必须为对象");
        }
        JsonObject root = rootElement.getAsJsonObject();
        SchedulerConfig parsed = parseObject(root);
        parsed.validate();
        return parsed;
    }

    public static String serialize(SchedulerConfig config) {
        config.validate();
        return GSON.toJson(config);
    }

    private static SchedulerConfig parseObject(JsonObject root) {
        // 兼容旧版按集合存储的 v2 配置，读入时迁移至逐游戏映射。
        if (!root.has("game_policies") && root.has("game_packages")) {
            SchedulerConfig migrated = new SchedulerConfig();
            if (root.has("version") && !root.get("version").isJsonNull()) {
                migrated.version = root.get("version").getAsInt();
            }
            SchedulerConfig.GameCorePolicy fallbackPolicy = SchedulerConfig.GameCorePolicy.BIG_TWO_MID;
            if (root.has("game_core_policy")) {
                JsonElement policyEl = root.get("game_core_policy");
                if (policyEl.isJsonNull()) {
                    throw new IllegalArgumentException("game_core_policy 不能为空");
                }
                fallbackPolicy = SchedulerConfig.GameCorePolicy.valueOf(policyEl.getAsString());
            }
            JsonElement pkgsEl = root.get("game_packages");
            if (pkgsEl.isJsonNull() || !pkgsEl.isJsonArray()) {
                throw new IllegalArgumentException("game_packages 必须为数组");
            }
            JsonArray pkgs = pkgsEl.getAsJsonArray();
            for (JsonElement item : pkgs) {
                if (item.isJsonNull()) {
                    throw new IllegalArgumentException("游戏包名不能为空");
                }
                migrated.gamePolicies.put(item.getAsString(), fallbackPolicy);
            }
            return migrated;
        }
        SchedulerConfig parsed = GSON.fromJson(root, SchedulerConfig.class);
        if (parsed == null) {
            throw new IllegalArgumentException("配置 JSON 解析结果为空");
        }
        return parsed;
    }

    private SchedulerConfig loadFromDisk() {
        if (Files.notExists(configPath)) {
            return new SchedulerConfig();
        }
        try {
            String raw = new String(Files.readAllBytes(configPath), StandardCharsets.UTF_8);
            return parseJson(raw);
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
