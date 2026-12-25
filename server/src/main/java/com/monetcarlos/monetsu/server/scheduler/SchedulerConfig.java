package com.monetcarlos.monetsu.server.scheduler;

import com.google.gson.annotations.SerializedName;

import java.util.LinkedHashMap;
import java.util.Map;

public final class SchedulerConfig {
    public static final int LATEST_VERSION = 1;
    public static final int MIN_LAUNCH_BOOST_MS = 100;
    public static final int MAX_LAUNCH_BOOST_MS = 1500;
    public static final float MIN_TEMPERATURE_C = 32.0f;
    public static final float MAX_TEMPERATURE_C = 55.0f;
    public static final float MIN_HYSTERESIS_C = 1.0f;

    public enum Mode {
        OFF,
        POWERSAVE,
        BALANCED,
        PERFORMANCE
    }

    public enum AffinityMode {
        AUTO,
        BIG_PRIME,
        MID,
        PRIME,
        OFF
    }

    public enum BoostPolicy {
        AUTO,
        OFF
    }

    @SerializedName("version")
    public int version = LATEST_VERSION;

    @SerializedName("enabled")
    public boolean enabled = false;

    @SerializedName("launch_boost_enabled")
    public boolean launchBoostEnabled = false;

    @SerializedName("launch_boost_duration_ms")
    public int launchBoostDurationMs = 450;

    @SerializedName("apps")
    public Map<String, AppProfile> apps = new LinkedHashMap<>();

    public static final class AppProfile {
        @SerializedName("mode")
        public Mode mode = Mode.BALANCED;

        @SerializedName("target_fps")
        public int targetFps = 0;

        @SerializedName("soft_limit_c")
        public float softLimitC = 42.0f;

        @SerializedName("resume_c")
        public float resumeC = 39.0f;

        @SerializedName("disable_gos")
        public boolean disableGos = false;

        @SerializedName("affinity_mode")
        public AffinityMode affinityMode = AffinityMode.AUTO;

        @SerializedName("boost_policy")
        public BoostPolicy boostPolicy = BoostPolicy.AUTO;

        public void validate(String packageName) {
            if (packageName == null || packageName.isBlank()) {
                throw new IllegalArgumentException("包名不能为空");
            }
            if (mode == null) {
                throw new IllegalArgumentException(packageName + ": mode 不能为空");
            }
            if (affinityMode == null) {
                throw new IllegalArgumentException(packageName + ": affinity_mode 不能为空");
            }
            if (boostPolicy == null) {
                throw new IllegalArgumentException(packageName + ": boost_policy 不能为空");
            }
            if (targetFps != 0 && targetFps != 30 && targetFps != 60 && targetFps != 90 && targetFps != 120) {
                throw new IllegalArgumentException(packageName + ": 不支持的 target_fps=" + targetFps);
            }
            if (!Float.isFinite(softLimitC) || softLimitC < MIN_TEMPERATURE_C || softLimitC > MAX_TEMPERATURE_C) {
                throw new IllegalArgumentException(packageName + ": soft_limit_c 超出合法范围");
            }
            if (!Float.isFinite(resumeC) || resumeC < MIN_TEMPERATURE_C - 5.0f || resumeC > MAX_TEMPERATURE_C) {
                throw new IllegalArgumentException(packageName + ": resume_c 超出合法范围");
            }
            if (softLimitC - resumeC < MIN_HYSTERESIS_C) {
                throw new IllegalArgumentException(packageName + ": soft_limit_c 与 resume_c 温差必须至少为 1.0°C");
            }
        }

        public AppProfile copy() {
            AppProfile target = new AppProfile();
            target.mode = mode;
            target.targetFps = targetFps;
            target.softLimitC = softLimitC;
            target.resumeC = resumeC;
            target.disableGos = disableGos;
            target.affinityMode = affinityMode;
            target.boostPolicy = boostPolicy;
            return target;
        }
    }

    public void validate() {
        if (version != LATEST_VERSION) {
            throw new IllegalArgumentException("不支持的配置版本: " + version);
        }
        if (launchBoostDurationMs < MIN_LAUNCH_BOOST_MS || launchBoostDurationMs > MAX_LAUNCH_BOOST_MS) {
            throw new IllegalArgumentException("launch_boost_duration_ms 超出合法范围: " + launchBoostDurationMs);
        }
        if (apps == null) {
            throw new IllegalArgumentException("apps 映射不能为空");
        }
        for (Map.Entry<String, AppProfile> entry : apps.entrySet()) {
            if (entry.getValue() == null) {
                throw new IllegalArgumentException(entry.getKey() + ": 规则配置不能为空");
            }
            entry.getValue().validate(entry.getKey());
        }
    }

    public SchedulerConfig copy() {
        SchedulerConfig target = new SchedulerConfig();
        target.version = version;
        target.enabled = enabled;
        target.launchBoostEnabled = launchBoostEnabled;
        target.launchBoostDurationMs = launchBoostDurationMs;
        target.apps = new LinkedHashMap<>();
        for (Map.Entry<String, AppProfile> entry : apps.entrySet()) {
            target.apps.put(entry.getKey(), entry.getValue().copy());
        }
        return target;
    }
}
