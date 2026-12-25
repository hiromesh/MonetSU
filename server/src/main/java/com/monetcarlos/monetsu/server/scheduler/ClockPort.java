package com.monetcarlos.monetsu.server.scheduler;

import android.os.Handler;
import android.os.SystemClock;

import com.monetcarlos.monetsu.server.ktx.HandlerKt;

public interface ClockPort {
    long nowMs();

    Object schedule(Runnable task, long delayMs);

    void cancel(Object token);

    static ClockPort system() {
        Handler handler = HandlerKt.getWorkerHandler();
        return new ClockPort() {
            @Override
            public long nowMs() {
                return SystemClock.elapsedRealtime();
            }

            @Override
            public Object schedule(Runnable task, long delayMs) {
                handler.postDelayed(task, delayMs);
                return task;
            }

            @Override
            public void cancel(Object token) {
                if (token instanceof Runnable runnable) {
                    handler.removeCallbacks(runnable);
                }
            }
        };
    }
}
