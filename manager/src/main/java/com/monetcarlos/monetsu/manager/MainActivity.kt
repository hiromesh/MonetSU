// Modified for MonetSU by MonetCarlos. See NOTICE.
package com.monetcarlos.monetsu.manager

import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.monetcarlos.monetsu.MonetSU
import com.monetcarlos.monetsu.RuntimeLog
import com.monetcarlos.monetsu.manager.diagnostics.CrashLogActivity
import com.monetcarlos.monetsu.manager.diagnostics.Diagnostics
import com.monetcarlos.monetsu.manager.glass.GlassHdr
import com.monetcarlos.monetsu.manager.glass.LocalGlassHdr
import com.monetcarlos.monetsu.manager.starter.ServiceStatusNotification
import com.monetcarlos.monetsu.manager.starter.StartMode
import com.monetcarlos.monetsu.manager.starter.StarterActivity
import com.monetcarlos.monetsu.manager.tools.SHELL_UID
import com.monetcarlos.monetsu.manager.tools.ToolsPanels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class Appearance(@param:StringRes val label: Int, val nightMode: Int) {
    SYSTEM(R.string.ms_follow_system, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
    LIGHT(R.string.ms_light, AppCompatDelegate.MODE_NIGHT_NO),
    DARK(R.string.ms_dark, AppCompatDelegate.MODE_NIGHT_YES);
}

internal enum class Sheet(@param:StringRes val title: Int) {
    APPEARANCE(R.string.ms_appearance),
    ACCENT_COLOR(R.string.ms_accent_color),
    LANGUAGE(R.string.ms_language),
    CLEAR_CACHE(R.string.ms_clear_cache),
    STOP(R.string.ms_stop_service),
    COMPUTER(R.string.ms_computer_start),
    ROOT(R.string.ms_root_start),
    STARTUP_OPTIONS(R.string.ms_start_methods),
    ABOUT(R.string.ms_about),
    LICENSES(R.string.ms_licenses),
}

internal class DetailPage(
    val sheet: Sheet,
    val document: String?,
    val replacesDialog: Boolean,
    val back: BackMotion,
)

internal data class RunningService(
    val uid: Int,
    val pid: Int?,
    val apiVersion: Int,
    val apiPatch: Int,
    val rootDropped: Boolean,
) {
    val launchMode: String
        get() = when (uid) {
            0 -> "Root"
            2000 -> if (rootDropped) "Shell" else "ADB"
            else -> "UID $uid"
        }
}

class MainActivity : LocalizedActivity() {
    internal var tab by mutableIntStateOf(0)
    internal var service by mutableStateOf<RunningService?>(null)
    internal var loggingEnabled by mutableStateOf(true)
    internal var appearance by mutableStateOf(Appearance.SYSTEM)
    internal var cacheUsage by mutableStateOf<AppCache.Scan?>(null)
    internal var cacheClearing by mutableStateOf(false)
    internal var firstInstalledAt = 0L
    internal var detailPage by mutableStateOf<DetailPage?>(null)
    internal val hdr by lazy { GlassHdr(this) }

    private val tools by lazy { ToolsPanels(this, lifecycleScope) }
    private var refreshJob: Job? = null
    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) ServiceStatusNotification.syncFromForeground(this)
        }
    private val connected = MonetSU.OnBinderReceivedListener {
        RuntimeLog.add("Service connected")
        reload()
    }
    private val disconnected = MonetSU.OnBinderDeadListener {
        RuntimeLog.add(RuntimeLog.Level.WARNING, "Service disconnected")
        reload()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        tab = (savedInstanceState?.getInt("tab") ?: 0).coerceIn(0, DockTab.entries.lastIndex)
        val installed = try {
            packageManager.getPackageInfo(packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        val prefs = MonetSUSettings.getPreferences()
        firstInstalledAt = installed?.firstInstallTime ?: 0L
        if (firstInstalledAt <= 0L) {
            firstInstalledAt = prefs.getLong(FIRST_OPENED_AT_KEY, 0L).takeIf { it > 0L }
                ?: System.currentTimeMillis().also { prefs.edit().putLong(FIRST_OPENED_AT_KEY, it).apply() }
        }
        loggingEnabled = Diagnostics.isLoggingEnabled()
        appearance = Appearance.entries.first { it.nightMode == MonetSUSettings.getNightMode() }
        applyRecentsPreference()
        onBackPressedDispatcher.addCallback(this) {
            if (tab != 0) tab = 0 else finish()
        }
        setContentView(ComposeView(this).apply {
            setContent { CompositionLocalProvider(LocalGlassHdr provides hdr) { Screen() } }
        })
        MonetSU.addBinderReceivedListenerSticky(connected)
        MonetSU.addBinderDeadListener(disconnected)
        openDestination(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openDestination(intent)
    }

    override fun onResume() {
        super.onResume()
        hdr.applyPreferences()
        LauncherDestination.publish(this)
        ServiceStatusNotification.syncFromForeground(this)
        reload()
    }

    override fun onStop() {
        hdr.stop()
        super.onStop()
    }

    override fun onDestroy() {
        detailPage?.back?.dispose()
        MonetSU.removeBinderReceivedListener(connected)
        MonetSU.removeBinderDeadListener(disconnected)
        super.onDestroy()
    }

    internal fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    internal fun openSheet(sheet: Sheet, document: String? = null) {
        val previous = detailPage
        previous?.back?.dispose()
        lateinit var page: DetailPage
        val back = BackMotion(animateEntrance = previous == null) {
            if (detailPage === page) dismissSheet()
        }
        page = DetailPage(sheet, document, previous != null, back)
        onBackPressedDispatcher.addCallback(this, back)
        detailPage = page
    }

    internal fun dismissSheet() {
        val current = detailPage ?: return
        current.back.dispose()
        detailPage = null
    }

    internal fun startRootService() {
        dismissSheet()
        startActivity(Intent(this, StarterActivity::class.java)
            .putExtra(StarterActivity.EXTRA_REPLACE_RUNNING, service != null))
    }

    internal fun stopService() {
        dismissSheet()
        runCatching { MonetSU.exit() }.onFailure {
            if (MonetSU.pingBinder()) toast(getString(R.string.ms_stop_failed))
        }
    }

    internal fun applyRecentsPreference() {
        val manager = getSystemService(ActivityManager::class.java) ?: return
        val hidden = MonetSUSettings.getPreferences().getBoolean(MonetSUSettings.HIDE_FROM_RECENTS, false)
        manager.appTasks.forEach { it.setExcludeFromRecents(hidden) }
    }

    internal fun toggleStatusNotification() {
        if (ServiceStatusNotification.enabled() && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ServiceStatusNotification.syncFromForeground(this)
        }
    }

    internal fun clearCache() {
        if (cacheClearing) return
        cacheClearing = true
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { AppCache.scan(this@MainActivity, clear = true) }
                cacheUsage = withContext(Dispatchers.IO) { AppCache.scan(this@MainActivity) }
                if (!result.complete) toast(getString(R.string.ms_cache_clear_failed))
                dismissSheet()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                cacheClearing = false
            }
        }
    }

    internal fun openLink(url: String, label: String) = openWebLink(Uri.parse(url), label)

    private fun openDestination(intent: Intent) {
        if (intent.action == ServiceStatusNotification.ACTION_OPEN_CONTROLS) {
            intent.action = Intent.ACTION_MAIN
            tab = DockTab.HOME.page
            openSheet(Sheet.STARTUP_OPTIONS)
            return
        }
        if (LauncherDestination.resolve(intent) == LauncherDestination.CRASH_LOG) {
            intent.action = Intent.ACTION_MAIN
            startActivity(Intent(this, CrashLogActivity::class.java))
        }
    }

    private fun reload() {
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            service = withContext(Dispatchers.IO) {
                if (!MonetSU.pingBinder()) return@withContext null
                runCatching {
                    val identity = StartMode.readStartupIdentity()
                    RunningService(
                        uid = MonetSU.getUid(),
                        pid = identity?.pid,
                        apiVersion = MonetSU.getVersion(),
                        apiPatch = MonetSU.getServerPatchVersion(),
                        rootDropped = identity?.rootDropped == true,
                    )
                }.getOrNull()
            }
        }
    }

    @Composable
    private fun Screen() {
        val detail = detailPage
        val titles = listOf(R.string.app_name, R.string.ms_tools_terminal, R.string.ms_settings)
        val lists = titles.map { rememberLazyListState() }
        val shellAvailable = service?.uid == SHELL_UID
        LaunchedEffect(tab) {
            if (tab == DockTab.SETTINGS.page && !cacheClearing) {
                cacheUsage = withContext(Dispatchers.IO) { AppCache.scan(this@MainActivity) }
            }
        }
        val dialogBackdrop = rememberLayerBackdrop()
        Box(Modifier.fillMaxSize()) {
            Box(
                if (detail == null) Modifier.fillMaxSize()
                else Modifier.fillMaxSize().layerBackdrop(dialogBackdrop).semantics { hideFromAccessibility() }
            ) {
                ScrollViewport(
                    dock = { backdrop, bottom ->
                        Dock(
                            tab = tab,
                            tabs = DockTab.entries,
                            choose = { tab = it },
                            back = backdrop,
                            modifier = Modifier.align(Alignment.BottomCenter)
                                .padding(bottom = bottom + 12.dp)
                                .widthIn(max = (DockTab.entries.size * 88).dp)
                                .fillMaxWidth(.94f),
                        )
                    }
                ) { top, bottom ->
                    Crossfade(tab, label = "tabs") { page ->
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            state = lists[page],
                            contentPadding = PaddingValues(start = 17.dp, top = top + 18.dp, end = 17.dp, bottom = bottom),
                            verticalArrangement = Arrangement.spacedBy(15.dp),
                        ) {
                            item {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Label(
                                        stringResource(titles[page]), 34,
                                        weight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f),
                                        lines = 1,
                                    )
                                    if (page == 0) RefreshIconButton(::reload)
                                }
                            }
                            when (page) {
                                0 -> item { HomeContent() }
                                1 -> item { tools.Terminal(shellAvailable) }
                                2 -> item { SettingsContent() }
                            }
                        }
                    }
                }
            }
            if (detail != null) key(detail) {
                CompositionLocalProvider(LocalDialogContent provides true) {
                    DetailDialog(detail, dialogBackdrop)
                }
            }
        }
    }

    companion object {
        private const val FIRST_OPENED_AT_KEY = "first_opened_at"
    }
}
