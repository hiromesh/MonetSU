package com.monetcarlos.monetsu.manager.scheduler

import android.os.IBinder
import android.os.Parcel
import com.monetcarlos.monetsu.MonetSUApiConstants
import com.monetcarlos.monetsu.server.ServerConstants
import org.json.JSONObject

internal data class SchedulerStatusView(
    val state: String,
    val isGame: Boolean,
    val activeGamePolicy: GameCorePolicy?,
    val activePackage: String?,
    val activePid: Int,
    val screenInteractive: Boolean,
    val serverUid: Int,
    val nativeExecutorAvailable: Boolean,
    val gosEnabledState: Int?,
    val gosSavedState: Int?,
    val gosManagedDisabled: Boolean,
    val lastTemperatureC: Double?,
    val thermalStatus: Int,
    val lastError: String?,
    val topology: Map<String, String>,
    val telemetry: Map<String, String>,
)

internal enum class GameCorePolicy(val wireName: String) {
    PRIME_TWO_MID("PRIME_TWO_MID"),
    BIG_TWO_MID("BIG_TWO_MID"),
    PRIME_TWO_BIG("PRIME_TWO_BIG"),
    ALL_BIG("ALL_BIG");

    companion object {
        fun fromWire(raw: String?): GameCorePolicy? =
            entries.firstOrNull { it.wireName == raw }
    }
}

internal data class SchedulerConfigView(
    val gamePolicies: Map<String, GameCorePolicy>,
)

internal data class GosDatabaseSummary(
    val globalFields: Map<String, String>,
    val featureStates: Map<String, String>,
    val totalPackages: Int,
    val gamePackages: List<Map<String, String>>,
)

internal object SchedulerBridge {
    fun readStatus(binder: IBinder): SchedulerStatusView {
        val raw = transactString(binder, ServerConstants.BINDER_TRANSACTION_SCHEDULER_STATUS)
        val json = JSONObject(raw)
        val topology = parseStringMap(json.optString("topology_json", ""))
        val telemetry = parseStringMap(json.optString("telemetry_json", ""))
        return SchedulerStatusView(
            state = json.optString("state", "UNKNOWN"),
            isGame = json.optBoolean("is_game", false),
            activeGamePolicy = if (json.isNull("active_game_policy")) null else GameCorePolicy.fromWire(json.optString("active_game_policy")),
            activePackage = if (json.isNull("active_package")) null else json.optString("active_package"),
            activePid = json.optInt("active_pid", -1),
            screenInteractive = json.optBoolean("screen_interactive", true),
            serverUid = json.optInt("server_uid", -1),
            nativeExecutorAvailable = json.optBoolean("native_executor_available", false),
            gosEnabledState = if (json.isNull("gos_enabled_state")) null else json.optInt("gos_enabled_state"),
            gosSavedState = if (json.isNull("gos_saved_state")) null else json.optInt("gos_saved_state"),
            gosManagedDisabled = json.optBoolean("gos_managed_disabled", false),
            lastTemperatureC = if (json.isNull("last_temperature_c")) null else json.optDouble("last_temperature_c"),
            thermalStatus = json.optInt("thermal_status", 0),
            lastError = if (json.isNull("last_error")) null else json.optString("last_error"),
            topology = topology,
            telemetry = telemetry,
        )
    }

    fun inspectGosDatabase(binder: IBinder): GosDatabaseSummary {
        val raw = transactString(binder, ServerConstants.BINDER_TRANSACTION_SCHEDULER_INSPECT_GOS)
        val json = JSONObject(raw)

        val globalFields = LinkedHashMap<String, String>()
        val globalRows = json.optJSONArray("global")
        if (globalRows != null && globalRows.length() > 0) {
            val row = globalRows.getJSONObject(0)
            for (key in listOf("performanceMode", "ipmMode", "ipmTargetTemperature", "siopMode", "allowMoreHeatValue")) {
                if (row.has(key) && !row.isNull(key)) {
                    globalFields[key] = row.getString(key)
                }
            }
        }

        val featureStates = LinkedHashMap<String, String>()
        val flagRows = json.optJSONArray("global_feature_flags")
        if (flagRows != null) {
            for (i in 0 until flagRows.length()) {
                val row = flagRows.getJSONObject(i)
                val name = row.optString("name", "")
                if (name in setOf("ipm", "allow_more_heat", "siop_mode", "dss", "dfs")) {
                    featureStates[name] = row.optString("state", "—")
                }
            }
        }

        val packages = json.optJSONArray("packages")
        val totalPackages = packages?.length() ?: 0
        val gamePackages = ArrayList<Map<String, String>>()
        if (packages != null) {
            for (i in 0 until packages.length()) {
                val row = packages.getJSONObject(i)
                if (row.optString("categoryCode", "") != "game") continue
                val item = LinkedHashMap<String, String>()
                for (key in listOf("pkgName", "appliedDss", "allowMoreHeatValue", "ipmPolicy", "siopModePolicy")) {
                    if (row.has(key) && !row.isNull(key)) {
                        item[key] = row.getString(key)
                    }
                }
                gamePackages.add(item)
            }
        }

        return GosDatabaseSummary(
            globalFields = globalFields,
            featureStates = featureStates,
            totalPackages = totalPackages,
            gamePackages = gamePackages,
        )
    }

    fun readConfig(binder: IBinder): SchedulerConfigView {
        val raw = transactString(binder, ServerConstants.BINDER_TRANSACTION_SCHEDULER_GET_CONFIG)
        return parseConfig(raw)
    }

    fun saveConfig(binder: IBinder, policies: Map<String, GameCorePolicy>): SchedulerConfigView {
        val policyObj = JSONObject()
        for ((pkg, policy) in policies.toSortedMap()) {
            policyObj.put(pkg, policy.wireName)
        }
        val payload = JSONObject()
            .put("version", CONFIG_VERSION)
            .put("game_policies", policyObj)
            .toString()
        val raw = transactString(binder, ServerConstants.BINDER_TRANSACTION_SCHEDULER_SET_CONFIG, payload)
        return parseConfig(raw)
    }

    private fun parseConfig(raw: String): SchedulerConfigView {
        val json = JSONObject(raw)
        val result = LinkedHashMap<String, GameCorePolicy>()
        val policiesObj = json.optJSONObject("game_policies")
        if (policiesObj != null) {
            val keys = policiesObj.keys().asSequence().toList().sorted()
            for (pkg in keys) {
                val policy = GameCorePolicy.fromWire(policiesObj.optString(pkg, "")) ?: continue
                result[pkg] = policy
            }
        }
        return SchedulerConfigView(result)
    }

    private fun transactString(binder: IBinder, code: Int, payload: String? = null): String {
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            request.writeInterfaceToken(MonetSUApiConstants.BINDER_DESCRIPTOR)
            if (payload != null) {
                request.writeString(payload)
            }
            check(binder.transact(code, request, reply, 0)) { "调度服务事务调用失败: code=$code" }
            reply.readException()
            checkNotNull(reply.readString()) { "调度服务返回空数据: code=$code" }
        } finally {
            reply.recycle()
            request.recycle()
        }
    }

    private const val CONFIG_VERSION = 2

    private fun parseStringMap(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val obj = JSONObject(raw)
        val result = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result[key] = obj.optString(key, "")
        }
        return result
    }
}
