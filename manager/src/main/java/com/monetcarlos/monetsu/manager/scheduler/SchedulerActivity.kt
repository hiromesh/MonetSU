package com.monetcarlos.monetsu.manager.scheduler

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.monetcarlos.monetsu.MonetSU
import com.monetcarlos.monetsu.manager.*
import com.monetcarlos.monetsu.manager.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class InstalledAppEntry(
    val name: String,
    val info: ApplicationInfo,
) {
    val pkg get() = info.packageName
}

class SchedulerActivity : SubpageActivity() {
    private var binder by mutableStateOf<IBinder?>(null)
    private var status by mutableStateOf<SchedulerStatusView?>(null)
    private var gamePackages by mutableStateOf<Set<String>>(emptySet())
    private var gameCorePolicy by mutableStateOf(GameCorePolicy.BIG_TWO_MID)
    private var installedApps by mutableStateOf<List<InstalledAppEntry>>(emptyList())
    private var loadingApps by mutableStateOf(false)
    private var savingGames by mutableStateOf(false)
    private var gamesError by mutableStateOf<String?>(null)
    private var showGamePicker by mutableStateOf(false)
    private var gosSummary by mutableStateOf<GosDatabaseSummary?>(null)
    private var statusError by mutableStateOf<String?>(null)
    private var gosError by mutableStateOf<String?>(null)
    private var inspectingGos by mutableStateOf(false)
    private var refreshTick by mutableIntStateOf(0)

    private val connected = MonetSU.OnBinderReceivedListener { binder = MonetSU.getBinder() }
    private val disconnected = MonetSU.OnBinderDeadListener {
        binder = null
        status = null
        gamePackages = emptySet()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MonetSU.addBinderReceivedListenerSticky(connected)
        MonetSU.addBinderDeadListener(disconnected)
        showSubpage { SchedulerPage() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val live = binder
                    if (live != null && live.isBinderAlive) {
                        refreshStatus(live)
                    }
                    delay(1_000L)
                }
            }
        }
    }

    override fun onDestroy() {
        MonetSU.removeBinderReceivedListener(connected)
        MonetSU.removeBinderDeadListener(disconnected)
        super.onDestroy()
    }

    private suspend fun refreshStatus(live: IBinder) {
        try {
            status = withContext(Dispatchers.IO) { SchedulerBridge.readStatus(live) }
            statusError = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            statusError = error.message ?: getString(R.string.ms_load_failed)
        }
    }

    private suspend fun refreshGames(live: IBinder) {
        try {
            val config = withContext(Dispatchers.IO) { SchedulerBridge.readConfig(live) }
            gamePackages = config.gamePackages
            gameCorePolicy = config.gameCorePolicy
            gamesError = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            gamesError = error.message ?: getString(R.string.ms_load_failed)
        }
    }

    private suspend fun loadInstalledApps(currentGames: Set<String>) {
        loadingApps = true
        try {
            installedApps = withContext(Dispatchers.IO) {
                val pm = packageManager
                val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val launchable = pm.queryIntentActivities(launcherIntent, 0)
                    .mapTo(HashSet()) { it.activityInfo.packageName }
                pm.getInstalledApplications(0)
                    .filter { info ->
                        val isSystem = info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                        !isSystem || info.packageName in launchable || info.packageName in currentGames
                    }
                    .map { info ->
                        val label = info.loadLabel(pm).toString()
                        InstalledAppEntry(label, info)
                    }
                    .sortedBy { it.name.lowercase() }
            }
        } finally {
            loadingApps = false
        }
    }

    private fun toggleGamePackage(pkg: String) {
        val next = LinkedHashSet(gamePackages)
        if (!next.add(pkg)) next.remove(pkg)
        persistConfig(next, gameCorePolicy)
    }

    private fun selectCorePolicy(policy: GameCorePolicy) {
        if (policy == gameCorePolicy) return
        persistConfig(gamePackages, policy)
    }

    private fun persistConfig(packages: Set<String>, corePolicy: GameCorePolicy) {
        val live = binder?.takeIf { it.isBinderAlive } ?: return
        if (savingGames) return
        savingGames = true
        gamesError = null
        lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { SchedulerBridge.saveConfig(live, packages, corePolicy) }
                gamePackages = saved.gamePackages
                gameCorePolicy = saved.gameCorePolicy
                refreshStatus(live)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                gamesError = error.message ?: getString(R.string.ms_load_failed)
            } finally {
                savingGames = false
            }
        }
    }

    private fun inspectGos() {
        val live = binder?.takeIf { it.isBinderAlive } ?: return
        if (inspectingGos) return
        inspectingGos = true
        gosError = null
        lifecycleScope.launch {
            try {
                gosSummary = withContext(Dispatchers.IO) { SchedulerBridge.inspectGosDatabase(live) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                gosSummary = null
                gosError = error.message ?: getString(R.string.ms_load_failed)
            } finally {
                inspectingGos = false
            }
        }
    }

    @Composable
    private fun SchedulerPage() {
        val liveBinder = binder
        LaunchedEffect(liveBinder, refreshTick) {
            if (liveBinder != null && liveBinder.isBinderAlive) {
                refreshStatus(liveBinder)
                refreshGames(liveBinder)
                loadInstalledApps(gamePackages)
            }
        }
        ScrollViewport { top, bottom ->
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 18.dp),
                contentPadding = PaddingValues(top = top + 18.dp, bottom = bottom),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        PageBackButton(::returnToParent)
                        Spacer(Modifier.width(14.dp))
                        Label(
                            stringResource(R.string.ms_scheduler_title),
                            26,
                            weight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        if (liveBinder != null) {
                            RefreshIconButton { refreshTick++ }
                        }
                    }
                }
                if (liveBinder == null) {
                    item { Label(stringResource(R.string.ms_stopped), 15, muted()) }
                } else {
                    statusError?.let { errorText ->
                        item {
                            Block {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Label(stringResource(R.string.ms_scheduler_error), 16, weight = FontWeight.SemiBold)
                                    Label(errorText, 14, muted())
                                }
                            }
                        }
                    }
                    status?.let { current ->
                        item { RuntimeCard(current) }
                        item { GamesCard() }
                        if (current.topology.isNotEmpty()) {
                            item { TopologyCard(current.topology) }
                        }
                        if (current.telemetry.isNotEmpty()) {
                            item { TelemetryCard(current.telemetry) }
                        }
                        item { GosCard(current) }
                    }
                }
            }
        }
        if (showGamePicker && liveBinder != null) {
            GamePickerDialog(onDismiss = { showGamePicker = false })
        }
    }

    @Composable
    private fun RuntimeCard(current: SchedulerStatusView) {
        val identityText = if (current.serverUid == 0) "Root (UID 0)" else "Shell (UID ${current.serverUid})"
        val executorText = stringResource(
            if (current.nativeExecutorAvailable) R.string.ms_scheduler_available
            else R.string.ms_scheduler_unavailable
        )
        val ruleText = if (current.activePackage == null) {
            "—"
        } else {
            stringResource(
                if (current.isGame) R.string.ms_scheduler_rule_game
                else R.string.ms_scheduler_rule_normal
            )
        }
        Block {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(stringResource(R.string.ms_scheduler_section_runtime), 17, weight = FontWeight.SemiBold)
                MetricRow(stringResource(R.string.ms_scheduler_state), current.state)
                MetricRow(stringResource(R.string.ms_scheduler_rule), ruleText)
                MetricRow(stringResource(R.string.ms_scheduler_identity), identityText)
                MetricRow(stringResource(R.string.ms_scheduler_executor), executorText)
                MetricRow(
                    stringResource(R.string.ms_scheduler_foreground),
                    current.activePackage?.let { "$it (PID ${current.activePid})" } ?: "—",
                )
                MetricRow(stringResource(R.string.ms_scheduler_thermal_status), current.thermalStatus.toString())
                current.lastTemperatureC?.let { temp ->
                    MetricRow(stringResource(R.string.ms_scheduler_temperature), String.format("%.1f °C", temp))
                }
                current.lastError?.let { err ->
                    Label(err, 13, muted())
                }
            }
        }
    }

    @Composable
    private fun GamesCard() {
        val labelsByPkg = remember(installedApps) { installedApps.associateBy({ it.pkg }, { it.name }) }
        val sortedGames = remember(gamePackages) { gamePackages.sorted() }
        Block {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(stringResource(R.string.ms_scheduler_section_games, sortedGames.size), 17, weight = FontWeight.SemiBold)
                if (sortedGames.isEmpty()) {
                    Label(stringResource(R.string.ms_scheduler_games_empty), 14, muted())
                } else {
                    sortedGames.forEach { pkg ->
                        val label = labelsByPkg[pkg] ?: pkg
                        MetricRow(label, stringResource(R.string.ms_scheduler_rule_game))
                    }
                }
                Rule()
                Label(stringResource(R.string.ms_scheduler_core_policy), 14, muted())
                ChoiceOptions(
                    options = GameCorePolicy.entries,
                    selected = gameCorePolicy,
                    label = { stringResource(corePolicyLabelRes(it)) },
                    onSelect = ::selectCorePolicy,
                )
                gamesError?.let { Label(it, 13, muted()) }
                Action(
                    stringResource(
                        if (savingGames) R.string.ms_scheduler_games_saving
                        else R.string.ms_scheduler_games_manage
                    ),
                    Modifier.fillMaxWidth(),
                ) {
                    showGamePicker = true
                }
            }
        }
    }

    @Composable
    private fun GamePickerDialog(onDismiss: () -> Unit) {
        var search by remember { mutableStateOf("") }
        val filter = search.trim()
        val visible = remember(installedApps, gamePackages, filter) {
            installedApps
                .filter { filter.isEmpty() || it.name.contains(filter, ignoreCase = true) || it.pkg.contains(filter, ignoreCase = true) }
                .sortedWith(compareByDescending<InstalledAppEntry> { it.pkg in gamePackages }.thenBy { it.name.lowercase() })
        }
        Dialog(onDismissRequest = onDismiss) {
            val entrance = rememberDialogEntrance()
            GlassDialogPanel(Modifier.dialogEntrance(entrance)) {
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Label(stringResource(R.string.ms_scheduler_games_manage), 20, weight = FontWeight.Bold)
                    AppSearchField(search) { search = it }
                    gamesError?.let { Label(it, 13, muted()) }
                    if (loadingApps) {
                        AppListProgress(message = R.string.ms_loading_apps)
                    } else if (visible.isEmpty()) {
                        Label(stringResource(R.string.ms_search_empty), 14, muted())
                    } else {
                        LazyColumn(
                            Modifier.fillMaxWidth().heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(visible, key = { it.pkg }) { app ->
                                val isGame = app.pkg in gamePackages
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(cardShape)
                                        .clickable(enabled = !savingGames) { toggleGamePackage(app.pkg) }
                                        .padding(horizontal = 8.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    AppRowIcon(app.info, accent())
                                    Column(Modifier.weight(1f)) {
                                        Label(app.name, 15, weight = FontWeight.Medium)
                                        Label(app.pkg, 12, muted())
                                    }
                                    Label(
                                        stringResource(
                                            if (isGame) R.string.ms_scheduler_rule_game
                                            else R.string.ms_scheduler_rule_normal
                                        ),
                                        13,
                                        if (isGame) accent() else muted(),
                                        weight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                    Action(stringResource(R.string.ms_close), Modifier.fillMaxWidth(), click = onDismiss)
                }
            }
        }
    }

    @Composable
    private fun TopologyCard(topology: Map<String, String>) {
        Block {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(stringResource(R.string.ms_scheduler_section_topology), 17, weight = FontWeight.SemiBold)
                MetricRow(stringResource(R.string.ms_scheduler_clusters), topology["clusters"] ?: "—")
                MetricRow(stringResource(R.string.ms_scheduler_little_mask), topology["little_mask"] ?: "—")
                MetricRow(stringResource(R.string.ms_scheduler_mid_mask), topology["mid_mask"] ?: "—")
                MetricRow(stringResource(R.string.ms_scheduler_prime_mask), topology["prime_mask"] ?: "—")
                MetricRow("CFLM", if (topology["cflm"] == "1") topology["cflm_steps"] ?: "0" else "—")
                MetricRow("sched_boost", flagLabel(topology["boost"]))
                MetricRow("uclamp", flagLabel(topology["uclamp"]))
                MetricRow(stringResource(R.string.ms_scheduler_thermal_nodes), topology["thermal"] ?: "0")
            }
        }
    }

    @Composable
    private fun TelemetryCard(telemetry: Map<String, String>) {
        val cflmRaw = telemetry["cflm_khz"]?.toIntOrNull() ?: -1
        val cflmLabel = if (cflmRaw > 0) "$cflmRaw kHz" else stringResource(R.string.ms_scheduler_released)
        Block {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(stringResource(R.string.ms_scheduler_section_telemetry), 17, weight = FontWeight.SemiBold)
                MetricRow(stringResource(R.string.ms_scheduler_critical_tids), telemetry["tids"] ?: "—")
                MetricRow("uclamp.min", telemetry["uclamp"] ?: "0")
                MetricRow("sched_boost", flagLabel(telemetry["boost"]))
                MetricRow(stringResource(R.string.ms_scheduler_thermal_guard), flagLabel(telemetry["thermal_guard"]))
                MetricRow(stringResource(R.string.ms_scheduler_cflm_cap), cflmLabel)
                MetricRow(stringResource(R.string.ms_scheduler_freq_override), flagLabel(telemetry["override"]))
                MetricRow(stringResource(R.string.ms_scheduler_temperature), "${telemetry["temp_c"] ?: "—"} °C")
                MetricRow(stringResource(R.string.ms_scheduler_util_max), telemetry["util_max"] ?: "—")
                val gpuBusy = telemetry["gpu_busy"]?.toIntOrNull() ?: -1
                MetricRow(stringResource(R.string.ms_scheduler_gpu_busy), if (gpuBusy >= 0) "$gpuBusy%" else "—")
            }
        }
    }

    @Composable
    private fun GosCard(current: SchedulerStatusView) {
        Block {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(stringResource(R.string.ms_scheduler_section_gos), 17, weight = FontWeight.SemiBold)
                MetricRow(stringResource(R.string.ms_scheduler_gos_state), gosStateLabel(current.gosEnabledState))
                MetricRow(
                    stringResource(R.string.ms_scheduler_gos_managed),
                    stringResource(if (current.gosManagedDisabled) R.string.ms_scheduler_yes else R.string.ms_scheduler_no),
                )
                Action(
                    stringResource(
                        if (inspectingGos) R.string.ms_scheduler_gos_loading
                        else R.string.ms_scheduler_gos_inspect
                    ),
                    Modifier.fillMaxWidth(),
                    click = ::inspectGos,
                )
                gosError?.let { Label(it, 13, muted()) }
                gosSummary?.let { summary ->
                    Rule()
                    MetricRow(stringResource(R.string.ms_scheduler_gos_packages), summary.totalPackages.toString())
                    summary.featureStates.forEach { (name, state) ->
                        MetricRow(name, state)
                    }
                    summary.globalFields.forEach { (name, value) ->
                        MetricRow(name, value)
                    }
                    if (summary.gamePackages.isNotEmpty()) {
                        Rule()
                        Label(stringResource(R.string.ms_scheduler_gos_games, summary.gamePackages.size), 14, weight = FontWeight.Medium)
                        summary.gamePackages.forEach { item ->
                            val pkg = item["pkgName"] ?: "—"
                            val dss = item["appliedDss"] ?: "—"
                            val heat = item["allowMoreHeatValue"] ?: "—"
                            Label("$pkg · DSS $dss · heat $heat", 13, muted())
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun MetricRow(label: String, value: String) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(label, 14, muted())
            Label(value, 14, weight = FontWeight.Medium)
        }
    }

    private fun corePolicyLabelRes(policy: GameCorePolicy): Int = when (policy) {
        GameCorePolicy.PRIME_TWO_MID -> R.string.ms_scheduler_policy_prime_two_mid
        GameCorePolicy.BIG_TWO_MID -> R.string.ms_scheduler_policy_big_two_mid
        GameCorePolicy.PRIME_TWO_BIG -> R.string.ms_scheduler_policy_prime_two_big
    }

    @Composable
    private fun flagLabel(raw: String?): String =
        stringResource(if (raw == "1") R.string.ms_scheduler_yes else R.string.ms_scheduler_no)

    @Composable
    private fun gosStateLabel(code: Int?): String = when (code) {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> stringResource(R.string.ms_scheduler_gos_default)
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> stringResource(R.string.ms_scheduler_gos_enabled)
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> stringResource(R.string.ms_scheduler_gos_disabled)
        null -> stringResource(R.string.ms_scheduler_unavailable)
        else -> "code=$code"
    }
}
