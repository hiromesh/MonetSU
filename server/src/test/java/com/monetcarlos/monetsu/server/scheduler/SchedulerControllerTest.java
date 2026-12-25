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
    public void nonGameAppGetsFixedNormalLaunchBoost() {
        controller.onForegroundChanged(1001, 10200, true);
        SchedulerStatus boosting = controller.statusSnapshot();
        assertEquals(SchedulerState.LAUNCH_BOOST, boosting.state);
        assertFalse(boosting.isGame);
        assertEquals(NORMAL_PKG, boosting.activePackage);
        assertEquals(STATE_DEFAULT, gosPort.state);
        assertEquals(1, executorPort.launchBoostCalls);

        clock.advance(SchedulerConfig.NORMAL_BOOST_MS - 1);
        assertEquals(SchedulerState.LAUNCH_BOOST, controller.statusSnapshot().state);
        clock.advance(1);
        assertEquals(SchedulerState.IDLE, controller.statusSnapshot().state);
        assertTrue(executorPort.restoreCalls >= 1);
    }

    @Test
    public void gameLifecycleDisablesAndRestoresGosAndExecutor() {
        markGame(GAME_PKG);
        controller.onForegroundChanged(2001, 10100, true);

        SchedulerStatus active = controller.statusSnapshot();
        assertEquals(SchedulerState.GAME_ACTIVE, active.state);
        assertTrue(active.isGame);
        assertEquals(GAME_PKG, active.activePackage);
        assertEquals(STATE_DISABLED_USER, gosPort.state);
        assertEquals(Integer.valueOf(STATE_DEFAULT), active.gosSavedState);
        assertTrue(active.gosManagedDisabled);
        assertEquals(1, executorPort.applyGameCalls);

        // 非当前前台进程的退出事件不能破坏当前托管状态。
        controller.onForegroundChanged(9999, 10200, false);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);

        controller.onProcessDied(2001, 10100);
        SchedulerStatus restored = controller.statusSnapshot();
        assertEquals(SchedulerState.IDLE, restored.state);
        assertFalse(restored.isGame);
        assertEquals(STATE_DEFAULT, gosPort.state);
        assertNull(restored.gosSavedState);
        assertFalse(restored.gosManagedDisabled);
        assertEquals(1, executorPort.restoreCalls);
    }

    @Test
    public void thermalGuardUsesFixedHysteresisAndSystemThermalStatus() {
        markGame(GAME_PKG);
        controller.onForegroundChanged(3001, 10100, true);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);

        controller.reportThermal(SchedulerConfig.GAME_SOFT_LIMIT_C, 0);
        assertEquals(SchedulerState.THERMAL_GUARD, controller.statusSnapshot().state);

        // 温度处于回滞区间内时保持 THERMAL_GUARD。
        controller.reportThermal(40.0f, 0);
        assertEquals(SchedulerState.THERMAL_GUARD, controller.statusSnapshot().state);

        // 降温至恢复阈值以下但系统 Thermal Status 仍达到 MODERATE（2）时继续保持。
        controller.reportThermal(37.0f, 2);
        assertEquals(SchedulerState.THERMAL_GUARD, controller.statusSnapshot().state);

        controller.reportThermal(SchedulerConfig.GAME_RESUME_C, 1);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);
    }

    @Test
    public void screenOffRestoresAndScreenOnReevaluatesGameRule() {
        markGame(GAME_PKG);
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
    public void updatingGameListReevaluatesActiveForeground() {
        controller.onForegroundChanged(5501, 10100, true);
        assertEquals(SchedulerState.LAUNCH_BOOST, controller.statusSnapshot().state);
        assertFalse(controller.statusSnapshot().isGame);

        markGame(GAME_PKG);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);
        assertTrue(controller.statusSnapshot().isGame);
        assertEquals(STATE_DISABLED_USER, gosPort.state);

        SchedulerConfig cleared = new SchedulerConfig();
        controller.updateConfigFromJson(SchedulerConfigManager.serialize(cleared));
        assertEquals(SchedulerState.LAUNCH_BOOST, controller.statusSnapshot().state);
        assertFalse(controller.statusSnapshot().isGame);
        assertEquals(STATE_DEFAULT, gosPort.state);
    }

    @Test
    public void failedGosRestorePreservesSavedStateAndError() {
        markGame(GAME_PKG);
        controller.onForegroundChanged(6001, 10100, true);
        assertTrue(controller.statusSnapshot().gosManagedDisabled);

        gosPort.failWrites = true;
        controller.restoreAll();
        SchedulerStatus status = controller.statusSnapshot();
        assertTrue(status.gosManagedDisabled);
        assertEquals(Integer.valueOf(STATE_DEFAULT), status.gosSavedState);
        assertNotNull(status.lastError);
    }

    @Test
    public void forwardsTelemetrySamplesAndClosesOnShutdown() {
        markGame(GAME_PKG);
        controller.onForegroundChanged(7001, 10100, true);
        controller.reportFrameSample(7001, 21.7f);
        controller.reportThermal(40.5f, 0);

        SchedulerStatus status = controller.statusSnapshot();
        assertEquals(1, executorPort.frameSamples);
        assertEquals(1, executorPort.thermalReports);
        assertEquals("{\"clusters\":\"4\"}", status.topologyJson);
        assertEquals("{\"uclamp\":\"256\"}", status.telemetryJson);

        controller.shutdown();
        assertTrue(executorPort.closed);
        assertEquals(STATE_DEFAULT, gosPort.state);
        assertTrue(executorPort.restoreCalls >= 1);
    }

    @Test
    public void thermalStatusOnlyAndStateListenerWorkWithoutFakeTemperature() {
        List<SchedulerState> seenStates = new ArrayList<>();
        controller.setStateListener((state, interactive, pid, pkg) -> seenStates.add(state));

        markGame(GAME_PKG);
        controller.onForegroundChanged(8001, 10100, true);
        assertEquals(SchedulerConfig.GameCorePolicy.BIG_TWO_MID, executorPort.lastCorePolicy);

        SchedulerConfig switched = new SchedulerConfig();
        switched.gameCorePolicy = SchedulerConfig.GameCorePolicy.PRIME_TWO_BIG;
        switched.gamePackages.add(GAME_PKG);
        controller.updateConfigFromJson(SchedulerConfigManager.serialize(switched));
        assertEquals(SchedulerConfig.GameCorePolicy.PRIME_TWO_BIG, executorPort.lastCorePolicy);
        assertEquals(SchedulerConfig.GameCorePolicy.PRIME_TWO_BIG, controller.statusSnapshot().gameCorePolicy);

        controller.reportThermalStatus(1);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);

        controller.reportThermalStatus(2);
        SchedulerStatus guarded = controller.statusSnapshot();
        assertEquals(SchedulerState.THERMAL_GUARD, guarded.state);
        assertNull(guarded.lastTemperatureC);
        assertEquals(2, executorPort.thermalStatusReports);

        controller.reportThermalStatus(0);
        assertEquals(SchedulerState.GAME_ACTIVE, controller.statusSnapshot().state);

        controller.onScreenInteractiveChanged(false);
        assertEquals(SchedulerState.SCREEN_OFF, controller.statusSnapshot().state);
        assertTrue(seenStates.contains(SchedulerState.GAME_ACTIVE));
        assertTrue(seenStates.contains(SchedulerState.THERMAL_GUARD));
        assertTrue(seenStates.contains(SchedulerState.SCREEN_OFF));
    }

    private void markGame(String packageName) {
        SchedulerConfig config = new SchedulerConfig();
        config.gamePackages.add(packageName);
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
        int applyGameCalls;
        SchedulerConfig.GameCorePolicy lastCorePolicy;
        int restoreCalls;
        int frameSamples;
        int thermalReports;
        int thermalStatusReports;
        boolean closed;

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public void applyLaunchBoost(int pid, int uid) {
            launchBoostCalls++;
        }

        @Override
        public void applyGame(int pid, int uid, String packageName, SchedulerConfig.GameCorePolicy corePolicy) {
            applyGameCalls++;
            lastCorePolicy = corePolicy;
        }

        @Override
        public void reportFrame(int pid, float frameMs) {
            frameSamples++;
        }

        @Override
        public void reportThermal(float tempC, int thermalStatus) {
            thermalReports++;
        }

        @Override
        public void reportThermalStatus(int thermalStatus) {
            thermalStatusReports++;
        }

        @Override
        public String queryTopologyJson() {
            return "{\"clusters\":\"4\"}";
        }

        @Override
        public String queryTelemetryJson() {
            return "{\"uclamp\":\"256\"}";
        }

        @Override
        public void restoreAll() {
            restoreCalls++;
        }

        @Override
        public void close() {
            closed = true;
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
