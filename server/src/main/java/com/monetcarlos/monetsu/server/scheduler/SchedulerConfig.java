package com.monetcarlos.monetsu.server.scheduler;

import com.google.gson.annotations.SerializedName;

import java.util.LinkedHashMap;
import java.util.Map;

public final class SchedulerConfig {
    public static final int LATEST_VERSION = 2;
    public static final int NORMAL_BOOST_MS = 400;
    public static final float GAME_SOFT_LIMIT_C = 42.0f;
    public static final float GAME_RESUME_C = 39.0f;
    public static final int GAME_THERMAL_STATUS_TRIGGER = 2;

    public enum GameCorePolicy {
        PRIME_TWO_MID,
        BIG_TWO_MID,
        PRIME_TWO_BIG,
        ALL_BIG
    }

    @SerializedName("version")
    public int version = LATEST_VERSION;

    @SerializedName("game_policies")
    public Map<String, GameCorePolicy> gamePolicies = new LinkedHashMap<>();

    public void validate() {
        if (version != LATEST_VERSION) {
            throw new IllegalArgumentException("不支持的配置版本: " + version);
        }
        if (gamePolicies == null) {
            throw new IllegalArgumentException("game_policies 不能为空");
        }
        for (Map.Entry<String, GameCorePolicy> entry : gamePolicies.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                throw new IllegalArgumentException("游戏包名不能为空");
            }
            if (entry.getValue() == null) {
                throw new IllegalArgumentException(entry.getKey() + ": 核心策略不能为空或非法值");
            }
        }
    }

    public SchedulerConfig copy() {
        SchedulerConfig target = new SchedulerConfig();
        target.version = version;
        target.gamePolicies = new LinkedHashMap<>(gamePolicies);
        return target;
    }
}
