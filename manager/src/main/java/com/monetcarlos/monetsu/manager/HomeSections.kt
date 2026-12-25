package com.monetcarlos.monetsu.manager

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.monetcarlos.monetsu.MonetSUApiConstants
import com.monetcarlos.monetsu.manager.diagnostics.RuntimeLogsActivity
import com.monetcarlos.monetsu.manager.freeze.FreezeAppsActivity
import com.monetcarlos.monetsu.manager.scheduler.SchedulerActivity
import com.monetcarlos.monetsu.manager.shell.ShellTutorialActivity
import kotlinx.coroutines.delay

private const val MILLIS_PER_DAY = 86_400_000L

@Composable
internal fun MainActivity.HomeContent() {
    val active = service
    val running = active != null
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Block {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Label(
                    stringResource(if (running) R.string.ms_running else R.string.ms_stopped),
                    21,
                    weight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    running,
                    stringResource(if (running) R.string.ms_stop_service else R.string.ms_start_service),
                    optimistic = false,
                ) { enable ->
                    openSheet(if (enable) Sheet.STARTUP_OPTIONS else Sheet.STOP)
                }
            }
            ServiceDetails(active)
        }
        Block {
            if (!running) {
                ComputerAndRootRows()
                Rule()
            } else {
                Line(stringResource(R.string.ms_start_methods), stringResource(R.string.ms_start_methods_detail)) {
                    openSheet(Sheet.STARTUP_OPTIONS)
                }
                Rule()
            }
            Line(stringResource(R.string.ms_terminal), stringResource(R.string.ms_terminal_subtitle)) {
                startActivity(Intent(this@HomeContent, ShellTutorialActivity::class.java))
            }
            if (running) {
                Rule()
                Line(stringResource(R.string.ms_scheduler_title), stringResource(R.string.ms_scheduler_entry_hint)) {
                    startActivity(Intent(this@HomeContent, SchedulerActivity::class.java))
                }
                Rule()
                Line(stringResource(R.string.ms_freeze_apps), stringResource(R.string.ms_freeze_home_detail)) {
                    startActivity(Intent(this@HomeContent, FreezeAppsActivity::class.java))
                }
            }
            if (loggingEnabled) {
                Rule()
                Line(stringResource(R.string.ms_live_log)) {
                    startActivity(Intent(this@HomeContent, RuntimeLogsActivity::class.java))
                }
            }
        }
    }
}

@Composable
internal fun MainActivity.ComputerAndRootRows() {
    Line(stringResource(R.string.ms_computer_start), stringResource(R.string.ms_computer_subtitle)) {
        openSheet(Sheet.COMPUTER)
    }
    Rule()
    Line(stringResource(R.string.ms_root_start), stringResource(R.string.ms_root_subtitle)) {
        openSheet(Sheet.ROOT)
    }
}

@Composable
private fun MainActivity.ServiceDetails(active: RunningService?) {
    val official = (application as MonetSUApplication).signatureStatus == AppSignature.MONETCARLOS
    val dark = isSystemInDarkTheme()
    val signatureColor = when {
        official && dark -> Color(0xFF86E0AA)
        official -> Color(0xFF187344)
        dark -> Color(0xFFFFB36B)
        else -> Color(0xFFA34B00)
    }
    val mode = if (active != null) {
        stringResource(R.string.ms_service_mode, active.launchMode)
    } else {
        stringResource(R.string.ms_service_mode_idle)
    }
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Label(stringResource(R.string.ms_app_version, BuildConfig.VERSION_NAME), 14, muted())
        Label(stringResource(R.string.ms_android_version, Build.VERSION.RELEASE, Build.VERSION.SDK_INT), 14, muted())
        val manufacturer = Build.MANUFACTURER
        if (!manufacturer.isNullOrBlank() && !manufacturer.equals(Build.UNKNOWN, ignoreCase = true)) {
            Label(stringResource(R.string.ms_device_manufacturer, manufacturer), 14, muted())
        }
        if (active != null) {
            var days by remember { mutableIntStateOf(daysInUse()) }
            LaunchedEffect(Unit) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (true) {
                        val now = System.currentTimeMillis()
                        days = daysInUse(now)
                        val nextDay = firstInstalledAt + days * MILLIS_PER_DAY
                        delay((nextDay - now).coerceIn(1L, 60_000L))
                    }
                }
            }
            Label(pluralStringResource(R.plurals.ms_days_in_use, days, days), 14, muted())
        }
        Label(mode, 14, muted())
        val api = active?.apiVersion ?: MonetSUApiConstants.SERVER_VERSION
        val apiPatch = active?.apiPatch ?: MonetSUApiConstants.SERVER_PATCH_VERSION
        val apiLabel = if (apiPatch >= 0) "$api.$apiPatch" else api.toString()
        Label(stringResource(R.string.ms_compat_api, apiLabel), 14, muted())
        if (active != null) {
            Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                Column {
                    Label("UID", 12, muted())
                    Label(active.uid.toString(), 16, weight = FontWeight.Medium)
                }
                Column {
                    Label("PID", 12, muted())
                    Label(active.pid?.toString() ?: "—", 16, weight = FontWeight.Medium)
                }
            }
        }
        Label(
            stringResource(if (official) R.string.ms_signature_safe else R.string.ms_signature_third_party),
            14, signatureColor, FontWeight.Medium,
        )
    }
}

private fun MainActivity.daysInUse(now: Long = System.currentTimeMillis()): Int =
    ((now - firstInstalledAt).coerceAtLeast(0L) / MILLIS_PER_DAY + 1).toInt()
