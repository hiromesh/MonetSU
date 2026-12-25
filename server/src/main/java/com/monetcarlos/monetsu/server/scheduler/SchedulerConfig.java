package com.monetcarlos.monetsu.server.scheduler;

import com.google.gson.annotations.SerializedName;

import java.util.LinkedHashSet;
import java.util.Set;

public final class SchedulerConfig {
    public static final int LATEST_VERSION = 2;
    public static final int NORMAL_BOOST_MS = 400;
    public static final float GAME_SOFT_LIMIT_C = 42.0f;
    public static final float GAME_RESUME_C = 39.0f;
    public static final int GAME_THERMAL_STATUS_TRIGGER = 2;

    @SerializedName("version")
    public int version = LATEST_VERSION;

    @SerializedName("game_packages")
    public Set<String> gamePackages = new LinkedHashSet<>();

    public void validate() {
        if (version != LATEST_VERSION) {
            throw new IllegalArgumentException("不支持的配置版本: " + version);
        }
        if (gamePackages == null) {
            throw new IllegalArgumentException("game_packages 不能为空");
        }
        for (String packageName : gamePackages) {
            if (packageName == null || packageName.isBlank()) {
                throw new IllegalArgumentException("游戏包名不能为空");
            }
        }
    }

    public SchedulerConfig copy() {
        SchedulerConfig target = new SchedulerConfig();
        target.version = version;
        target.gamePackages = new LinkedHashSet<>(gamePackages);
        return target;
    }
}
