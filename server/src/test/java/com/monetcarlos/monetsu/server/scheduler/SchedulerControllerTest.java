package com.monetcarlos.monetsu.server.scheduler;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SchedulerControllerTest {
    private static final String GAME_PKG = "com.aligames.sgzzlb.aligames";
    private static final String NORMAL_PKG = "com.example.reader";
    private static final int STATE_DEFAULT = 0;
    private static final int STATE_DISABLED_USER = 3;

    private Path tempDir;
    private SchedulerConfigManager configManager;
    private MemoryGosPort gosPort;
    private RecordingExecutorPort executorPort;
    private ManualClock clock;
    private Map<Integer, List<String>> uidPackages;
    private SchedulerController controller;

    @Before
    public void setUp() throws IOException {
        Path base = Path.of("build", "test-scheduler-controller");
        Files.createDirectories(base);
        tempDir = Files.createTempDirectory(base, "case-");
        configManager = new SchedulerConfigManager(tempDir.resolve("monetsu-scheduler.json").toFile());
        gosPort = new MemoryGosPort(STATE_DEFAULT);
        executorPort = new RecordingExecutorPort();
        clock = new ManualClock();
        uidPackages = new HashMap<>();
        uidPackages.put(10100, List.of(GAME_PKG));
        uidPackages.put(10200, List.of(NORMAL_PKG));
        controller = new SchedulerController(
                configManager,
                gosPort,
                executorPort,
                uid -> uidPackages.getOrDefault(uid, List.of()),
                clock,
                0
        );
    }

    @After
    public void tearDown() throws IOException {
        if (tempDir != null && Files.exists(tempDir)) {
            try (var stream = Files.list(tempDir)) {
                for (Path child : stream.toList()) {
                    Files.deleteIfExists(child);
                }
            }
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    public void disabledSchedulerDoesNotMutateGosOrExecutor() {
        controller.onForegroundChanged(1001, 10100, true);
        SchedulerStatus status = controller.statusSnapshot();
        assertEquals(SchedulerState.IDLE, status.state);
        assertEquals(STATE_DEFAULT, gosPort.state);
        assertEquals(0, executorPort.applyProfileCalls);
    }

    @Test
    public void gameLifecycleDisablesAndRestoresGosAndExecutor() {
        enableGameProfile(true);
        controller.onForegroundChanged(2001, 10100, true);

        SchedulerStatus active = controller.statusSnapshot();
        assertEquals(SchedulerState.GAME_ACTIVE, active.state);
        assertEquals(GAME_PKG, active.activePackage);
        assertEquals(STATE_DISABLED_USER, gosPort.state);
        assertEquals(Integer.valueOf(STATE_DEFAULT), active.gosSavedState);
        assertTrue(active.gosManagedDisabled);
        assertEquals(1, executorPort.applyProfileCalls);
        assertFalse(executorPort.lastThermalGuard);

        // 非当前前台进程的退出事件不能破坏当前托管状态。
        controller.onForegroundChanged(9999, 10200, false);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);

        controller.onProcessDied(2001, 10100);
        SchedulerStatus restored = controller.statusSnapshot();
        assertEquals(SchedulerState.IDLE, restored.state);
        assertEquals(STATE_DEFAULT, gosPort.state);
        assertNull(restored.gosSavedState);
        assertFalse(restored.gosManagedDisabled);
        assertEquals(1, executorPort.restoreCalls);
    }

    @Test
    public void thermalGuardUsesHysteresisAndSystemThermalStatus() {
        enableGameProfile(false);
        controller.onForegroundChanged(3001, 10100, true);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);

        controller.reportThermal(42.0f, 0);
        assertEquals(SchedulerState.THERMAL_GUARD, controller.statusSnapshot().state);
        assertTrue(executorPort.lastThermalGuard);

        // 温度处于回滞区间内时保持 THERMAL_GUARD。
        controller.reportThermal(40.0f, 0);
        assertEquals(SchedulerState.THERMAL_GUARD, controller.statusSnapshot().state);

        // 降温至恢复阈值以下但系统 Thermal Status 仍大于 0 时继续保持。
        controller.reportThermal(37.0f, 1);
        assertEquals(SchedulerState.THERMAL_GUARD, controller.statusSnapshot().state);

        controller.reportThermal(39.0f, 0);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);
        assertFalse(executorPort.lastThermalGuard);
    }

    @Test
    public void launchBoostExpiresAndScreenOffRestores() {
        SchedulerConfig config = new SchedulerConfig();
        config.enabled = true;
        config.launchBoostEnabled = true;
        config.launchBoostDurationMs = 450;
        controller.updateConfigFromJson(SchedulerConfigManager.serialize(config));

        controller.onForegroundChanged(4001, 10200, true);
        assertEquals(SchedulerState.LAUNCH_BOOST, controller.statusSnapshot().state);
        assertEquals(1, executorPort.launchBoostCalls);

        clock.advance(449);
        assertEquals(SchedulerState.LAUNCH_BOOST, controller.statusSnapshot().state);
        clock.advance(1);
        assertEquals(SchedulerState.IDLE, controller.statusSnapshot().state);
        assertTrue(executorPort.restoreCalls >= 1);

        enableGameProfile(true);
        controller.onForegroundChanged(5001, 10100, true);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);
        assertEquals(STATE_DISABLED_USER, gosPort.state);

        controller.onScreenInteractiveChanged(false);
        assertEquals(SchedulerState.SCREEN_OFF, controller.statusSnapshot().state);
        assertEquals(STATE_DEFAULT, gosPort.state);

        controller.onScreenInteractiveChanged(true);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);
        assertEquals(STATE_DISABLED_USER, gosPort.state);
    }

    @Test
    public void failedGosRestorePreservesSavedStateAndError() {
        enableGameProfile(true);
        controller.onForegroundChanged(6001, 10100, true);
        assertTrue(controller.statusSnapshot().gosManagedDisabled);

        gosPort.failWrites = true;
        controller.restoreAll();
        SchedulerStatus status = controller.statusSnapshot();
        assertTrue(status.gosManagedDisabled);
        assertEquals(Integer.valueOf(STATE_DEFAULT), status.gosSavedState);
        assertNotNull(status.lastError);
    }

    private void enableGameProfile(boolean disableGos) {
        SchedulerConfig config = new SchedulerConfig();
        config.enabled = true;
        SchedulerConfig.AppProfile profile = new SchedulerConfig.AppProfile();
        profile.mode = SchedulerConfig.Mode.PERFORMANCE;
        profile.softLimitC = 42.0f;
        profile.resumeC = 39.0f;
        profile.disableGos = disableGos;
        config.apps.put(GAME_PKG, profile);
        controller.updateConfigFromJson(SchedulerConfigManager.serialize(config));
    }

    private static final class MemoryGosPort implements GosPort {
        int state;
        boolean failWrites;

        MemoryGosPort(int initialState) {
            this.state = initialState;
        }

        @Override
        public int readEnabledState(int userId) {
            return state;
        }

        @Override
        public boolean setEnabledState(int userId, int targetState) {
            if (failWrites) {
                return false;
            }
            state = targetState;
            return true;
        }

        @Override
        public GosSnapshot inspectDatabase() {
            throw new UnsupportedOperationException();
        }
    }

    private static final class RecordingExecutorPort implements ExecutorPort {
        int launchBoostCalls;
        int applyProfileCalls;
        int restoreCalls;
        boolean lastThermalGuard;

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public void applyLaunchBoost(int pid, int uid, int durationMs) {
            launchBoostCalls++;
        }

        @Override
        public void applyProfile(int pid, int uid, String packageName, SchedulerConfig.AppProfile profile, boolean thermalGuard) {
            applyProfileCalls++;
            lastThermalGuard = thermalGuard;
        }

        @Override
        public void restoreAll() {
            restoreCalls++;
        }
    }

    private static final class ManualClock implements ClockPort {
        private long now;
        private final List<Scheduled> tasks = new ArrayList<>();

        @Override
        public long nowMs() {
            return now;
        }

        @Override
        public Object schedule(Runnable task, long delayMs) {
            Scheduled scheduled = new Scheduled(now + delayMs, task);
            tasks.add(scheduled);
            return scheduled;
        }

        @Override
        public void cancel(Object token) {
            tasks.remove(token);
        }

        void advance(long deltaMs) {
            now += deltaMs;
            List<Scheduled> due = new ArrayList<>();
            for (Scheduled item : tasks) {
                if (item.runAt <= now) {
                    due.add(item);
                }
            }
            tasks.removeAll(due);
            for (Scheduled item : due) {
                item.task.run();
            }
        }

        private static final class Scheduled {
            final long runAt;
            final Runnable task;

            Scheduled(long runAt, Runnable task) {
                this.runAt = runAt;
                this.task = task;
            }
        }
    }
}
