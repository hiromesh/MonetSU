package com.monetcarlos.monetsu.server.scheduler;

public interface ExecutorPort {
    boolean isAvailable();

    void applyLaunchBoost(int pid, int uid);

    void applyGame(int pid, int uid, String packageName, SchedulerConfig.GameCorePolicy corePolicy);

    void restoreAll();

    default void reportFrame(int pid, float frameMs) {
    }

    default void reportThermal(float tempC, int thermalStatus) {
    }

    default void reportThermalStatus(int thermalStatus) {
    }

    default String queryTopologyJson() {
        return null;
    }

    default String queryTelemetryJson() {
        return null;
    }

    default void close() {
    }

    ExecutorPort UNAVAILABLE = new ExecutorPort() {
        @Override
        public boolean isAvailable() {
            return false;
        }

        @Override
        public void applyLaunchBoost(int pid, int uid) {
            throw new IllegalStateException("原生调度执行器尚未连接");
        }

        @Override
        public void applyGame(int pid, int uid, String packageName, SchedulerConfig.GameCorePolicy corePolicy) {
            throw new IllegalStateException("原生调度执行器尚未连接");
        }

        @Override
        public void restoreAll() {
        }
    };
}
