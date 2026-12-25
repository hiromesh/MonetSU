package com.monetcarlos.monetsu.server.scheduler;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;

public final class SchedulerStatus {
    private static final Gson GSON = new GsonBuilder().create();

    @SerializedName("state")
    public SchedulerState state;

    @SerializedName("is_game")
    public boolean isGame;

    @SerializedName("active_game_policy")
    public SchedulerConfig.GameCorePolicy activeGamePolicy;

    @SerializedName("active_package")
    public String activePackage;

    @SerializedName("active_pid")
    public int activePid;

    @SerializedName("active_uid")
    public int activeUid;

    @SerializedName("screen_interactive")
    public boolean screenInteractive;

    @SerializedName("server_uid")
    public int serverUid;

    @SerializedName("native_executor_available")
    public boolean nativeExecutorAvailable;

    @SerializedName("topology_json")
    public String topologyJson;

    @SerializedName("telemetry_json")
    public String telemetryJson;

    @SerializedName("gos_enabled_state")
    public Integer gosEnabledState;

    @SerializedName("gos_saved_state")
    public Integer gosSavedState;

    @SerializedName("gos_managed_disabled")
    public boolean gosManagedDisabled;

    @SerializedName("last_temperature_c")
    public Float lastTemperatureC;

    @SerializedName("thermal_status")
    public int thermalStatus;

    @SerializedName("last_error")
    public String lastError;

    @SerializedName("updated_at_ms")
    public long updatedAtMs;

    public String toJson() {
        return GSON.toJson(this);
    }
}
