package com.monetcarlos.monetsu.server.scheduler;

public interface ExecutorPort {
    boolean isAvailable();

    void applyLaunchBoost(int pid, int uid, int durationMs);

    void applyProfile(int pid, int uid, String packageName, SchedulerConfig.AppProfile profile, boolean thermalGuard);

    void restoreAll();

    ExecutorPort UNAVAILABLE = new ExecutorPort() {
        @Override
        public boolean isAvailable() {
            return false;
        }

        @Override
        public void applyLaunchBoost(int pid, int uid, int durationMs) {
            throw new IllegalStateException("原生调度执行器尚未连接");
        }

        @Override
        public void applyProfile(int pid, int uid, String packageName, SchedulerConfig.AppProfile profile, boolean thermalGuard) {
            throw new IllegalStateException("原生调度执行器尚未连接");
        }

        @Override
        public void restoreAll() {
        }
    };
}
