package com.monetcarlos.monetsu.server.scheduler;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class GosSnapshot {
    @SerializedName("captured_at_ms")
    public long capturedAtMs;

    @SerializedName("table_columns")
    public Map<String, List<String>> tableColumns = new LinkedHashMap<>();

    @SerializedName("global")
    public List<Map<String, String>> global = new ArrayList<>();

    @SerializedName("global_feature_flags")
    public List<Map<String, String>> globalFeatureFlags = new ArrayList<>();

    @SerializedName("packages")
    public List<Map<String, String>> packages = new ArrayList<>();

    @SerializedName("feature_flags")
    public List<Map<String, String>> featureFlags = new ArrayList<>();
}
