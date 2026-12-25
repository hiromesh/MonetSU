package com.monetcarlos.monetsu.server.scheduler;

public interface GosPort {
    String PACKAGE_NAME = "com.samsung.android.game.gos";

    int readEnabledState(int userId);

    boolean setEnabledState(int userId, int targetState);

    GosSnapshot inspectDatabase();
}
