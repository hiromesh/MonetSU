package com.monetcarlos.monetsu.server.scheduler;

import android.content.pm.PackageManager;

import java.util.List;

public final class SchedulerController {
    private final SchedulerConfigManager configManager;
    private final GosPort gosPort;
    private final ExecutorPort executorPort;
    private final PackageResolver packageResolver;
    private final ClockPort clock;
    private final int serverUid;

    private SchedulerState state = SchedulerState.IDLE;
    private boolean screenInteractive = true;
    private int activePid = -1;
    private int activeUid = -1;
    private String activePackage;
    private Integer savedGosEnabledState;
    private boolean gosManagedDisabled;
    private Float lastTemperatureC;
    private int thermalStatus;
    private String lastError;
    private long updatedAtMs;
    private Object pendingBoostToken;
    private long boostGeneration;

    public SchedulerController(
            SchedulerConfigManager configManager,
            GosPort gosPort,
            ExecutorPort executorPort,
            PackageResolver packageResolver,
            ClockPort clock,
            int serverUid
    ) {
        this.configManager = configManager;
        this.gosPort = gosPort;
        this.executorPort = executorPort;
        this.packageResolver = packageResolver;
        this.clock = clock;
        this.serverUid = serverUid;
        this.updatedAtMs = clock.nowMs();
    }

    public synchronized void onForegroundChanged(int pid, int uid, boolean foreground) {
        SchedulerConfig config = configManager.snapshot();
        if (foreground) {
            activePid = pid;
            activeUid = uid;
            activePackage = resolvePreferredPackage(uid, config);
            if (!config.enabled || !screenInteractive) {
                updatedAtMs = clock.nowMs();
                return;
            }
            evaluateForegroundLocked(config);
            return;
        }
        boolean matchesActive = (activePid > 0 && pid == activePid && uid == activeUid)
                || (activePid <= 0 && uid == activeUid);
        if (!matchesActive) {
            return;
        }
        clearActiveForegroundLocked();
        if (state == SchedulerState.GAME_ACTIVE
                || state == SchedulerState.THERMAL_GUARD
                || state == SchedulerState.LAUNCH_BOOST) {
            restoreLocked(screenInteractive ? SchedulerState.IDLE : SchedulerState.SCREEN_OFF);
        } else {
            updatedAtMs = clock.nowMs();
        }
    }

    public synchronized void onProcessDied(int pid, int uid) {
        if (pid != activePid || uid != activeUid) {
            return;
        }
        clearActiveForegroundLocked();
        if (state == SchedulerState.GAME_ACTIVE
                || state == SchedulerState.THERMAL_GUARD
                || state == SchedulerState.LAUNCH_BOOST) {
            restoreLocked(screenInteractive ? SchedulerState.IDLE : SchedulerState.SCREEN_OFF);
        } else {
            updatedAtMs = clock.nowMs();
        }
    }

    public synchronized void onScreenInteractiveChanged(boolean interactive) {
        if (screenInteractive == interactive) {
            return;
        }
        screenInteractive = interactive;
        if (!interactive) {
            restoreLocked(SchedulerState.SCREEN_OFF);
            return;
        }
        if (state == SchedulerState.SCREEN_OFF) {
            state = SchedulerState.IDLE;
        }
        SchedulerConfig config = configManager.snapshot();
        if (config.enabled && activeUid > 0) {
            activePackage = resolvePreferredPackage(activeUid, config);
            evaluateForegroundLocked(config);
        } else {
            updatedAtMs = clock.nowMs();
        }
    }

    public synchronized void reportThermal(float temperatureC, int reportedThermalStatus) {
        if (!Float.isFinite(temperatureC)) {
            throw new IllegalArgumentException("温度值必须为有限数值");
        }
        if (reportedThermalStatus < 0) {
            throw new IllegalArgumentException("thermal_status 不能为负数");
        }
        this.lastTemperatureC = temperatureC;
        this.thermalStatus = reportedThermalStatus;
        this.updatedAtMs = clock.nowMs();

        if (state != SchedulerState.GAME_ACTIVE && state != SchedulerState.THERMAL_GUARD) {
            return;
        }
        SchedulerConfig config = configManager.snapshot();
        SchedulerConfig.AppProfile profile = activePackage == null ? null : config.apps.get(activePackage);
        if (profile == null || profile.mode == SchedulerConfig.Mode.OFF) {
            restoreLocked(screenInteractive ? SchedulerState.IDLE : SchedulerState.SCREEN_OFF);
            return;
        }
        if (state == SchedulerState.GAME_ACTIVE
                && (reportedThermalStatus > 0 || temperatureC >= profile.softLimitC)) {
            state = SchedulerState.THERMAL_GUARD;
            applyExecutorProfileLocked(profile, true);
        } else if (state == SchedulerState.THERMAL_GUARD
                && reportedThermalStatus == 0 && temperatureC <= profile.resumeC) {
            state = SchedulerState.GAME_ACTIVE;
            applyExecutorProfileLocked(profile, false);
        }
    }

    public synchronized SchedulerConfig updateConfigFromJson(String json) {
        SchedulerConfig saved = configManager.updateFromJson(json);
        if (!saved.enabled) {
            restoreLocked(screenInteractive ? SchedulerState.IDLE : SchedulerState.SCREEN_OFF);
        } else if (screenInteractive && activeUid > 0) {
            activePackage = resolvePreferredPackage(activeUid, saved);
            evaluateForegroundLocked(saved);
        } else {
            updatedAtMs = clock.nowMs();
        }
        return saved;
    }

    public synchronized String getConfigJson() {
        return configManager.toJson();
    }

    public synchronized void restoreAll() {
        restoreLocked(screenInteractive ? SchedulerState.IDLE : SchedulerState.SCREEN_OFF);
    }

    public synchronized int setGosEnabled(boolean enabled) {
        int targetState = enabled
                ? (savedGosEnabledState != null ? savedGosEnabledState : PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
        boolean updated = gosPort.setEnabledState(0, targetState);
        if (!updated) {
            lastError = "设置 GOS 状态失败: target=" + targetState;
            updatedAtMs = clock.nowMs();
            throw new IllegalStateException(lastError);
        }
        if (enabled) {
            savedGosEnabledState = null;
            gosManagedDisabled = false;
        }
        lastError = null;
        updatedAtMs = clock.nowMs();
        return gosPort.readEnabledState(0);
    }

    public synchronized GosSnapshot inspectGosDatabase() {
        return gosPort.inspectDatabase();
    }

    public synchronized SchedulerStatus statusSnapshot() {
        SchedulerConfig config = configManager.snapshot();
        SchedulerStatus status = new SchedulerStatus();
        status.state = state;
        status.enabled = config.enabled;
        status.activePackage = activePackage;
        status.activePid = activePid;
        status.activeUid = activeUid;
        status.screenInteractive = screenInteractive;
        status.serverUid = serverUid;
        status.nativeExecutorAvailable = executorPort.isAvailable();
        try {
            status.gosEnabledState = gosPort.readEnabledState(0);
        } catch (RuntimeException error) {
            status.gosEnabledState = null;
            lastError = error.getMessage();
        }
        status.gosSavedState = savedGosEnabledState;
        status.gosManagedDisabled = gosManagedDisabled;
        status.lastTemperatureC = lastTemperatureC;
        status.thermalStatus = thermalStatus;
        status.lastError = lastError;
        status.updatedAtMs = updatedAtMs;
        return status;
    }

    private void evaluateForegroundLocked(SchedulerConfig config) {
        cancelBoostLocked();
        String transitionError = null;
        SchedulerConfig.AppProfile profile = activePackage == null ? null : config.apps.get(activePackage);
        if (profile != null && profile.mode != SchedulerConfig.Mode.OFF) {
            transitionError = profile.disableGos ? ensureGosDisabledLocked() : restoreGosIfManagedLocked();
            boolean enterThermalGuard = thermalStatus > 0
                    || (lastTemperatureC != null && lastTemperatureC >= profile.softLimitC);
            state = enterThermalGuard ? SchedulerState.THERMAL_GUARD : SchedulerState.GAME_ACTIVE;
            String execError = applyExecutorProfileLocked(profile, enterThermalGuard);
            if (transitionError == null) {
                transitionError = execError;
            }
            lastError = transitionError;
            updatedAtMs = clock.nowMs();
            return;
        }

        transitionError = restoreGosIfManagedLocked();
        String execError = restoreExecutorLocked();
        if (transitionError == null) {
            transitionError = execError;
        }
        if (config.launchBoostEnabled && executorPort.isAvailable()) {
            state = SchedulerState.LAUNCH_BOOST;
            try {
                executorPort.applyLaunchBoost(activePid, activeUid, config.launchBoostDurationMs);
                long generation = ++boostGeneration;
                pendingBoostToken = clock.schedule(() -> onLaunchBoostExpired(generation), config.launchBoostDurationMs);
            } catch (RuntimeException error) {
                if (transitionError == null) {
                    transitionError = error.getMessage();
                }
                state = SchedulerState.IDLE;
            }
        } else {
            state = SchedulerState.IDLE;
        }
        lastError = transitionError;
        updatedAtMs = clock.nowMs();
    }

    private synchronized void onLaunchBoostExpired(long generation) {
        if (generation != boostGeneration || state != SchedulerState.LAUNCH_BOOST) {
            return;
        }
        pendingBoostToken = null;
        String execError = restoreExecutorLocked();
        if (execError != null) {
            lastError = execError;
        }
        state = screenInteractive ? SchedulerState.IDLE : SchedulerState.SCREEN_OFF;
        updatedAtMs = clock.nowMs();
    }

    private String applyExecutorProfileLocked(SchedulerConfig.AppProfile profile, boolean thermalGuard) {
        if (!executorPort.isAvailable()) {
            return null;
        }
        try {
            executorPort.applyProfile(activePid, activeUid, activePackage, profile, thermalGuard);
            return null;
        } catch (RuntimeException error) {
            lastError = error.getMessage();
            return error.getMessage();
        }
    }

    private String restoreExecutorLocked() {
        if (!executorPort.isAvailable()) {
            return null;
        }
        try {
            executorPort.restoreAll();
            return null;
        } catch (RuntimeException error) {
            return error.getMessage();
        }
    }

    private String ensureGosDisabledLocked() {
        if (gosManagedDisabled) {
            return null;
        }
        try {
            int currentState = gosPort.readEnabledState(0);
            if (currentState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) {
                return null;
            }
            boolean disabled = gosPort.setEnabledState(0, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER);
            if (!disabled) {
                return "停用 GOS 失败";
            }
            savedGosEnabledState = currentState;
            gosManagedDisabled = true;
            return null;
        } catch (RuntimeException error) {
            return error.getMessage();
        }
    }

    private String restoreGosIfManagedLocked() {
        if (!gosManagedDisabled || savedGosEnabledState == null) {
            return null;
        }
        try {
            boolean restored = gosPort.setEnabledState(0, savedGosEnabledState);
            if (!restored) {
                return "还原 GOS 状态失败: target=" + savedGosEnabledState;
            }
            savedGosEnabledState = null;
            gosManagedDisabled = false;
            return null;
        } catch (RuntimeException error) {
            return error.getMessage();
        }
    }

    private void restoreLocked(SchedulerState nextState) {
        state = SchedulerState.RESTORE;
        cancelBoostLocked();
        String execError = restoreExecutorLocked();
        String gosError = restoreGosIfManagedLocked();
        lastError = gosError != null ? gosError : execError;
        state = nextState;
        updatedAtMs = clock.nowMs();
    }

    private void cancelBoostLocked() {
        boostGeneration++;
        if (pendingBoostToken != null) {
            clock.cancel(pendingBoostToken);
            pendingBoostToken = null;
        }
    }

    private void clearActiveForegroundLocked() {
        activePid = -1;
        activeUid = -1;
        activePackage = null;
    }

    private String resolvePreferredPackage(int uid, SchedulerConfig config) {
        List<String> packages = packageResolver.packagesForUid(uid);
        if (packages == null || packages.isEmpty()) {
            return null;
        }
        for (String candidate : packages) {
            SchedulerConfig.AppProfile profile = config.apps.get(candidate);
            if (profile != null && profile.mode != SchedulerConfig.Mode.OFF) {
                return candidate;
            }
        }
        return packages.get(0);
    }
}
