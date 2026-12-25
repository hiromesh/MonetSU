package com.monetcarlos.monetsu.manager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.monetcarlos.monetsu.manager.diagnostics.CrashLogActivity
import com.monetcarlos.monetsu.manager.diagnostics.Diagnostics
import com.monetcarlos.monetsu.manager.glass.hdrOptionFill
import com.monetcarlos.monetsu.manager.glass.progressiveEdgeBackdrop
import com.monetcarlos.monetsu.manager.starter.ServiceStatusNotification
import com.monetcarlos.monetsu.manager.starter.Starter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
internal fun MainActivity.SettingsContent() {
    val language = remember { AppLanguage.current(this) }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Block {
            Line(
                stringResource(R.string.ms_appearance),
                stringResource(R.string.ms_settings_appearance_hint),
                value = stringResource(appearance.label),
            ) { openSheet(Sheet.APPEARANCE) }
            Rule()
            Line(stringResource(R.string.ms_accent_color), stringResource(R.string.ms_accent_hint)) {
                openSheet(Sheet.ACCENT_COLOR)
            }
            Rule()
            Line(
                stringResource(R.string.ms_language),
                stringResource(R.string.ms_settings_language_hint),
                value = language.displayName(stringResource(R.string.ms_follow_system)),
            ) { openSheet(Sheet.LANGUAGE) }
        }
        Block {
            PreferenceToggle(MonetSUSettings.GLASS_HDR_HIGHLIGHTS, true, R.string.ms_hdr_glass, R.string.ms_hdr_glass_hint, hdr::applyPreferences)
            Rule()
            PreferenceToggle(
                MonetSUSettings.HDR_OPTION_BACKGROUNDS, MonetSUSettings.DEFAULT_HDR_OPTION_BACKGROUNDS,
                R.string.ms_hdr_options, R.string.ms_hdr_options_hint, hdr::applyPreferences,
            )
            if (!hdr.supported()) {
                Label(
                    stringResource(R.string.ms_hdr_unavailable), 13, muted(),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                )
            }
        }
        Block {
            PreferenceToggle(MonetSUSettings.ROOT_DROP_TO_SHELL, false, R.string.ms_root_drop, R.string.ms_root_drop_hint)
            Rule()
            PreferenceToggle(
                ServiceStatusNotification.KEY, ServiceStatusNotification.DEFAULT_ENABLED,
                R.string.ms_service_status_notification, R.string.ms_service_status_notification_hint,
                ::toggleStatusNotification,
            )
            Rule()
            PreferenceToggle(
                MonetSUSettings.HIDE_FROM_RECENTS, false,
                R.string.ms_hide_recents, R.string.ms_hide_recents_hint, ::applyRecentsPreference,
            )
        }
        Block {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Label(stringResource(R.string.ms_live_log_toggle), 17, weight = FontWeight.Medium)
                    Label(stringResource(R.string.ms_settings_live_log_hint), 13, muted())
                }
                Switch(loggingEnabled, stringResource(R.string.ms_live_log_toggle)) { enabled ->
                    Diagnostics.setLoggingEnabled(enabled)
                    loggingEnabled = enabled
                    lifecycleScope.launch(Dispatchers.IO) { Diagnostics.readServiceLog() }
                }
            }
            Rule()
            Line(stringResource(R.string.ms_crash_log), stringResource(R.string.ms_settings_crash_log_hint)) {
                startActivity(Intent(this@SettingsContent, CrashLogActivity::class.java))
            }
            Rule()
            Line(
                stringResource(R.string.ms_clear_cache),
                stringResource(R.string.ms_cache_clear_hint),
                value = cacheSizeLabel(),
            ) { openSheet(Sheet.CLEAR_CACHE) }
        }
        Block {
            Line(
                stringResource(R.string.ms_about),
                stringResource(R.string.ms_settings_about_hint),
                value = BuildConfig.VERSION_NAME,
            ) { openSheet(Sheet.ABOUT) }
            Rule()
            Line(stringResource(R.string.ms_licenses), stringResource(R.string.ms_settings_licenses_hint)) {
                openSheet(Sheet.LICENSES)
            }
        }
    }
}

@Composable
private fun PreferenceToggle(
    key: String,
    default: Boolean,
    @StringRes title: Int,
    @StringRes detail: Int,
    afterChange: (() -> Unit)? = null,
) {
    val prefs = MonetSUSettings.getPreferences()
    var enabled by remember(key) { mutableStateOf(prefs.getBoolean(key, default)) }
    Row(
        Modifier.fillMaxWidth().padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Label(stringResource(title), 17, weight = FontWeight.Medium)
            Label(stringResource(detail), 13, muted())
        }
        Switch(enabled, stringResource(title)) { value ->
            prefs.edit().putBoolean(key, value).apply()
            enabled = value
            afterChange?.invoke()
        }
    }
}

@Composable
private fun MainActivity.cacheSizeLabel(): String {
    if (cacheClearing) return stringResource(R.string.ms_cache_calculating)
    val usage = cacheUsage ?: return stringResource(R.string.ms_cache_calculating)
    return if (usage.complete) Formatter.formatShortFileSize(this, usage.bytes)
    else stringResource(R.string.ms_cache_size_unavailable)
}

@Composable
internal fun MainActivity.DetailDialog(page: DetailPage, dialogBackdrop: Backdrop) {
    val current = page.sheet
    val document = page.document
    val detailBack = page.back
    LaunchedEffect(detailBack) { detailBack.enter() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val close = { detailBack.close(if (rtl) -1f else 1f) }
    val surface = paper()
    val scroll = rememberScrollState()
    val backdrop = rememberLayerBackdrop()
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.matchParentSize()
                .drawBehind {
                    val dim = if (page.replacesDialog) 1f else detailBack.entrance
                    val opacity = DIALOG_DIM * dim * if (document != null) 1f else (1f - detailBack.progress)
                    drawRect(Color.Black, alpha = opacity)
                }
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = close)
                .semantics { hideFromAccessibility() }
        )
        Box(
            Modifier.align(Alignment.Center).systemBarsPadding().imePadding().padding(24.dp)
                .widthIn(max = 480.dp).fillMaxWidth().graphicsLayer {
                    val progress = detailBack.progress
                    applyDialogEntrance(detailBack.entrance)
                    translationX = 22.dp.toPx() * detailBack.offset
                    scaleX *= 1f - .08f * progress
                    scaleY = scaleX
                    alpha *= 1f - ((progress - .65f) / .35f).coerceIn(0f, 1f)
                }.dialogGlass(dialogBackdrop).hdrOptionFill(hdr)
                .pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent() }
                }
        ) {
            Column(
                Modifier.fillMaxWidth().layerBackdrop(backdrop).verticalScroll(scroll).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(15.dp),
            ) {
                Label(document ?: stringResource(current.title), 22, weight = FontWeight.Bold)
                when (current) {
                    Sheet.APPEARANCE -> ChoiceOptions(Appearance.entries, appearance, { stringResource(it.label) }) { option ->
                        dismissSheet()
                        if (option != appearance) {
                            appearance = option
                            MonetSUSettings.setNightMode(this@DetailDialog, option.nightMode)
                        }
                    }
                    Sheet.ACCENT_COLOR -> AccentColorOptions(::dismissSheet)
                    Sheet.LANGUAGE -> {
                        val active = AppLanguage.current(this@DetailDialog)
                        ChoiceOptions(AppLanguage.entries, active, { it.displayName(stringResource(R.string.ms_follow_system)) }) { option ->
                            dismissSheet()
                            if (option != active) option.applyTo(this@DetailDialog)
                        }
                    }
                    Sheet.CLEAR_CACHE -> {
                        Label(cacheSizeLabel(), 22, weight = FontWeight.SemiBold)
                        Label(stringResource(R.string.ms_cache_clear_hint), 14, muted())
                        if (!cacheClearing && cacheUsage?.let { it.bytes > 0 || !it.complete } == true) {
                            Action(stringResource(R.string.ms_clear_cache), Modifier.fillMaxWidth(), danger = true, click = ::clearCache)
                        }
                    }
                    Sheet.STOP -> {
                        Label(stringResource(R.string.ms_stop_hint), 15, muted())
                        Action(stringResource(R.string.ms_stop), Modifier.fillMaxWidth(), danger = true, click = ::stopService)
                    }
                    Sheet.COMPUTER -> {
                        Label(stringResource(R.string.ms_computer_details), 15, muted())
                        Label(Starter.adbCommand, 14, accent())
                        Action(stringResource(R.string.ms_copy_command), Modifier.fillMaxWidth(), primary = true) {
                            getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("MonetSU", Starter.adbCommand))
                            toast(getString(R.string.ms_command_copied))
                            dismissSheet()
                        }
                    }
                    Sheet.ROOT -> {
                        Label(stringResource(R.string.ms_root_details), 15, muted())
                        Action(stringResource(R.string.ms_continue_start), Modifier.fillMaxWidth(), primary = true, click = ::startRootService)
                    }
                    Sheet.STARTUP_OPTIONS -> Block { ComputerAndRootRows() }
                    Sheet.ABOUT -> {
                        Image(
                            painterResource(R.drawable.ic_launcher),
                            contentDescription = null,
                            modifier = Modifier.align(Alignment.CenterHorizontally).size(64.dp),
                        )
                        Label("MonetSU  ${BuildConfig.VERSION_NAME}", 17)
                        Label(stringResource(R.string.ms_about_details), 15, muted())
                        Block {
                            val author = stringResource(R.string.app_author)
                            Line(author, stringResource(R.string.ms_about_author_detail)) {
                                openLink("https://www.coolapk.com/u/9021855", author)
                            }
                            Rule()
                            val repository = stringResource(R.string.ms_github)
                            Line(repository, stringResource(R.string.ms_about_github_detail)) {
                                openLink("https://github.com/monetcarlos2026/MonetSU", repository)
                            }
                        }
                    }
                    Sheet.LICENSES -> {
                        if (document == null) {
                            Label(stringResource(R.string.ms_license_intro), 15, muted())
                            listOf("NOTICE", "Apache-2.0", "API-MIT", "AndroidLiquidGlass").forEach { id ->
                                Action(id, Modifier.fillMaxWidth()) { openSheet(Sheet.LICENSES, id) }
                            }
                        } else {
                            Label(remember(document) {
                                assets.open("licenses/$document.txt").bufferedReader().use { it.readText() }
                            }, 13)
                        }
                    }
                }
                Action(stringResource(R.string.ms_close), Modifier.fillMaxWidth(), click = close)
            }
            if (scroll.canScrollBackward) {
                Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(18.dp).progressiveEdgeBackdrop(backdrop, surface))
            }
            if (scroll.canScrollForward) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(18.dp).progressiveEdgeBackdrop(backdrop, surface, bottom = true))
            }
        }
    }
}
