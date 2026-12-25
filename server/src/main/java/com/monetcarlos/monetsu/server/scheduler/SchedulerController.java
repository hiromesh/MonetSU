package com.monetcarlos.monetsu.server.scheduler;

import android.content.pm.PackageManager;

import java.util.List;

public final class SchedulerController {
    @FunctionalInterface
    public interface StateListener {
        void onStateChanged(SchedulerState state, boolean screenInteractive, int activePid, String activePackage);
    }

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
    private StateListener stateListener;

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

    public void setStateListener(StateListener listener) {
        SchedulerState snapshotState;
        boolean snapshotInteractive;
        int snapshotPid;
        String snapshotPackage;
        synchronized (this) {
            this.stateListener = listener;
            snapshotState = state;
            snapshotInteractive = screenInteractive;
            snapshotPid = activePid;
            snapshotPackage = activePackage;
        }
        if (listener != null) {
            listener.onStateChanged(snapshotState, snapshotInteractive, snapshotPid, snapshotPackage);
        }
    }

    public synchronized void recordError(String message) {
        this.lastError = message;
        this.updatedAtMs = clock.nowMs();
    }

    public void onForegroundChanged(int pid, int uid, boolean foreground) {
        StateSnapshot notify;
        synchronized (this) {
            SchedulerConfig config = configManager.snapshot();
            if (foreground) {
                activePid = pid;
                activeUid = uid;
                activePackage = resolvePreferredPackage(uid, config);
                if (!screenInteractive) {
                    updatedAtMs = clock.nowMs();
                    return;
                }
                evaluateForegroundLocked(config);
                notify = captureNotifyLocked();
            } else {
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
                notify = captureNotifyLocked();
            }
        }
        dispatchState(notify);
    }

    public void onProcessDied(int pid, int uid) {
        StateSnapshot notify;
        synchronized (this) {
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
            notify = captureNotifyLocked();
        }
        dispatchState(notify);
    }

    public void onScreenInteractiveChanged(boolean interactive) {
        StateSnapshot notify;
        synchronized (this) {
            if (screenInteractive == interactive) {
                return;
            }
            screenInteractive = interactive;
            if (!interactive) {
                restoreLocked(SchedulerState.SCREEN_OFF);
            } else {
                if (state == SchedulerState.SCREEN_OFF) {
                    state = SchedulerState.IDLE;
                }
                SchedulerConfig config = configManager.snapshot();
                if (activeUid > 0) {
                    activePackage = resolvePreferredPackage(activeUid, config);
                    evaluateForegroundLocked(config);
                } else {
                    updatedAtMs = clock.nowMs();
                }
            }
            notify = captureNotifyLocked();
        }
        dispatchState(notify);
    }

    public void reportThermal(float temperatureC, int reportedThermalStatus) {
        if (!Float.isFinite(temperatureC)) {
            throw new IllegalArgumentException("温度值必须为有限数值");
        }
        if (reportedThermalStatus < 0) {
            throw new IllegalArgumentException("thermal_status 不能为负数");
        }
        StateSnapshot notify;
        synchronized (this) {
            this.lastTemperatureC = temperatureC;
            this.thermalStatus = reportedThermalStatus;
            this.updatedAtMs = clock.nowMs();
            if (executorPort.isAvailable()) {
                try {
                    executorPort.reportThermal(temperatureC, reportedThermalStatus);
                } catch (RuntimeException error) {
                    lastError = error.getMessage();
                }
            }
            evaluateThermalTransitionLocked(reportedThermalStatus, temperatureC);
            notify = captureNotifyLocked();
        }
        dispatchState(notify);
    }

    public void reportThermalStatus(int reportedThermalStatus) {
        if (reportedThermalStatus < 0) {
            throw new IllegalArgumentException("thermal_status 不能为负数");
        }
        StateSnapshot notify;
        synchronized (this) {
            this.thermalStatus = reportedThermalStatus;
            this.updatedAtMs = clock.nowMs();
            if (executorPort.isAvailable()) {
                try {
                    if (lastTemperatureC != null) {
                        executorPort.reportThermal(lastTemperatureC, reportedThermalStatus);
                    } else {
                        executorPort.reportThermalStatus(reportedThermalStatus);
                    }
                } catch (RuntimeException error) {
                    lastError = error.getMessage();
                }
            }
            evaluateThermalTransitionLocked(reportedThermalStatus, lastTemperatureC);
            notify = captureNotifyLocked();
        }
        dispatchState(notify);
    }

    private void evaluateThermalTransitionLocked(int reportedThermalStatus, Float temperatureC) {
        if (state != SchedulerState.GAME_ACTIVE && state != SchedulerState.THERMAL_GUARD) {
            return;
        }
        SchedulerConfig config = configManager.snapshot();
        SchedulerConfig.GameCorePolicy policy = activePackage == null ? null : config.gamePolicies.get(activePackage);
        if (policy == null) {
            restoreLocked(screenInteractive ? SchedulerState.IDLE : SchedulerState.SCREEN_OFF);
            return;
        }
        boolean hot = reportedThermalStatus >= SchedulerConfig.GAME_THERMAL_STATUS_TRIGGER
                || (temperatureC != null && temperatureC >= SchedulerConfig.GAME_SOFT_LIMIT_C);
        boolean cooled = reportedThermalStatus < SchedulerConfig.GAME_THERMAL_STATUS_TRIGGER
                && (temperatureC == null || temperatureC <= SchedulerConfig.GAME_RESUME_C);
        if (state == SchedulerState.GAME_ACTIVE && hot) {
            state = SchedulerState.THERMAL_GUARD;
            String execError = applyGameExecutorLocked(policy);
            if (execError != null) {
                lastError = execError;
            }
        } else if (state == SchedulerState.THERMAL_GUARD && cooled) {
            state = SchedulerState.GAME_ACTIVE;
            String execError = applyGameExecutorLocked(policy);
            if (execError != null) {
                lastError = execError;
            }
        }
    }

    public SchedulerConfig updateConfigFromJson(String json) {
        SchedulerConfig saved;
        StateSnapshot notify;
        synchronized (this) {
            saved = configManager.updateFromJson(json);
            if (screenInteractive && activeUid > 0) {
                activePackage = resolvePreferredPackage(activeUid, saved);
                evaluateForegroundLocked(saved);
            } else {
                updatedAtMs = clock.nowMs();
            }
            notify = captureNotifyLocked();
        }
        dispatchState(notify);
        return saved;
    }

    public synchronized String getConfigJson() {
        return configManager.toJson();
    }

    public synchronized void reportFrameSample(int pid, float frameMs) {
        if (pid <= 0 || !Float.isFinite(frameMs) || frameMs < 0.0f) {
            throw new IllegalArgumentException("帧样本参数非法");
        }
        if (executorPort.isAvailable()) {
            try {
                executorPort.reportFrame(pid, frameMs);
            } catch (RuntimeException error) {
                lastError = error.getMessage();
            }
        }
        updatedAtMs = clock.nowMs();
    }

    public void restoreAll() {
        StateSnapshot notify;
        synchronized (this) {
            restoreLocked(screenInteractive ? SchedulerState.IDLE : SchedulerState.SCREEN_OFF);
            notify = captureNotifyLocked();
        }
        dispatchState(notify);
    }

    public void shutdown() {
        StateSnapshot notify;
        synchronized (this) {
            restoreLocked(screenInteractive ? SchedulerState.IDLE : SchedulerState.SCREEN_OFF);
            executorPort.close();
            notify = captureNotifyLocked();
        }
        dispatchState(notify);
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
        SchedulerConfig.GameCorePolicy activePolicy = activePackage == null ? null : config.gamePolicies.get(activePackage);
        status.state = state;
        status.isGame = activePolicy != null;
        status.activeGamePolicy = activePolicy;
        status.activePackage = activePackage;
        status.activePid = activePid;
        status.activeUid = activeUid;
        status.screenInteractive = screenInteractive;
        status.serverUid = serverUid;
        status.nativeExecutorAvailable = executorPort.isAvailable();
        status.topologyJson = executorPort.queryTopologyJson();
        if (status.nativeExecutorAvailable) {
            try {
                status.telemetryJson = executorPort.queryTelemetryJson();
            } catch (RuntimeException error) {
                status.telemetryJson = null;
                lastError = error.getMessage();
            }
        }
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
        String transitionError;
        SchedulerConfig.GameCorePolicy policy = activePackage == null ? null : config.gamePolicies.get(activePackage);
        if (policy != null) {
            transitionError = ensureGosDisabledLocked();
            boolean enterThermalGuard = thermalStatus >= SchedulerConfig.GAME_THERMAL_STATUS_TRIGGER
                    || (lastTemperatureC != null && lastTemperatureC >= SchedulerConfig.GAME_SOFT_LIMIT_C);
            state = enterThermalGuard ? SchedulerState.THERMAL_GUARD : SchedulerState.GAME_ACTIVE;
            String execError = applyGameExecutorLocked(policy);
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
        if (executorPort.isAvailable()) {
            state = SchedulerState.LAUNCH_BOOST;
            try {
                executorPort.applyLaunchBoost(activePid, activeUid);
                long generation = ++boostGeneration;
                pendingBoostToken = clock.schedule(() -> onLaunchBoostExpired(generation), SchedulerConfig.NORMAL_BOOST_MS);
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

    private void onLaunchBoostExpired(long generation) {
        StateSnapshot notify;
        synchronized (this) {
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
            notify = captureNotifyLocked();
        }
        dispatchState(notify);
    }

    private String applyGameExecutorLocked(SchedulerConfig.GameCorePolicy corePolicy) {
        if (!executorPort.isAvailable()) {
            return null;
        }
        try {
            executorPort.applyGame(activePid, activeUid, activePackage, corePolicy);
            return null;
        } catch (RuntimeException error) {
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
            if (config.gamePolicies.containsKey(candidate)) {
                return candidate;
            }
        }
        return packages.get(0);
    }

    private StateSnapshot captureNotifyLocked() {
        if (stateListener == null) {
            return null;
        }
        return new StateSnapshot(stateListener, state, screenInteractive, activePid, activePackage);
    }

    private static void dispatchState(StateSnapshot snapshot) {
        if (snapshot != null) {
            snapshot.listener.onStateChanged(snapshot.state, snapshot.screenInteractive, snapshot.activePid, snapshot.activePackage);
        }
    }

    private static final class StateSnapshot {
        final StateListener listener;
        final SchedulerState state;
        final boolean screenInteractive;
        final int activePid;
        final String activePackage;

        StateSnapshot(StateListener listener, SchedulerState state, boolean screenInteractive, int activePid, String activePackage) {
            this.listener = listener;
            this.state = state;
            this.screenInteractive = screenInteractive;
            this.activePid = activePid;
            this.activePackage = activePackage;
        }
    }
}
