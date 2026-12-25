package com.monetcarlos.monetsu.manager.freeze

import android.os.Bundle
import android.os.IBinder
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.lifecycleScope
import com.monetcarlos.monetsu.MonetSU
import com.monetcarlos.monetsu.manager.*
import com.monetcarlos.monetsu.manager.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

private enum class Scope(@param:StringRes val label: Int) {
    USER(R.string.ms_freeze_scope_user), SYSTEM(R.string.ms_scope_system), ALL(R.string.ms_scope_all)
}

private enum class Status(@param:StringRes val label: Int) {
    AVAILABLE(R.string.ms_freeze_available), FROZEN(R.string.ms_freeze_frozen)
}

class FreezeAppsActivity : SubpageActivity() {
    private var binder by mutableStateOf<IBinder?>(null)
    private val connected = MonetSU.OnBinderReceivedListener { binder = MonetSU.getBinder() }
    private val disconnected = MonetSU.OnBinderDeadListener { binder = null }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MonetSU.addBinderReceivedListenerSticky(connected)
        MonetSU.addBinderDeadListener(disconnected)
        showSubpage {
            FreezePage()
        }
    }

    override fun onDestroy() {
        MonetSU.removeBinderReceivedListener(connected)
        MonetSU.removeBinderDeadListener(disconnected)
        super.onDestroy()
    }

    @Composable
    private fun FreezePage() {
        var apps by remember { mutableStateOf(emptyList<FreezeApp>()) }
        var scope by remember { mutableStateOf(Scope.USER) }
        var status by remember { mutableStateOf(Status.AVAILABLE) }
        var showStatusFilter by remember { mutableStateOf(false) }
        var search by remember { mutableStateOf("") }
        var selected by remember { mutableStateOf(emptySet<String>()) }
        var pending by remember { mutableStateOf<List<FreezeApp>?>(null) }
        var loading by remember { mutableStateOf(false) }
        var working by remember { mutableStateOf(false) }
        var refresh by remember { mutableIntStateOf(0) }
        var error by remember { mutableStateOf<Int?>(null) }
        val liveBinder = binder
        LaunchedEffect(liveBinder, refresh) {
            pending = null
            showStatusFilter = false
            selected = emptySet()
            error = null
            if (liveBinder == null) {
                apps = emptyList()
                loading = false
                return@LaunchedEffect
            }
            loading = true
            try {
                apps = withContext(Dispatchers.IO) { FreezeManager.list(this@FreezeAppsActivity, liveBinder) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: FreezeServiceOutdated) {
                error = R.string.ms_freeze_restart
            } catch (_: Exception) {
                error = R.string.ms_load_failed
            } finally {
                loading = false
            }
        }
        val filter = search.trim()
        val visible = apps.filter { app ->
            (scope == Scope.ALL || app.system == (scope == Scope.SYSTEM)) &&
                app.frozen == (status == Status.FROZEN) &&
                (app.name.contains(filter, ignoreCase = true) || app.pkg.contains(filter, ignoreCase = true))
        }
        val targets = visible.filter { it.selectable && it.pkg in selected }
        fun change(targets: List<FreezeApp>, freeze: Boolean) {
            if (liveBinder == null || working || targets.isEmpty()) return
            pending = null
            working = true
            lifecycleScope.launch {
                try {
                    val changed = withContext(Dispatchers.IO) {
                        FreezeManager.change(this@FreezeAppsActivity, liveBinder, targets, freeze)
                    }
                    Toast.makeText(this@FreezeAppsActivity,
                        getString(R.string.ms_freeze_result, changed, targets.size - changed), Toast.LENGTH_LONG).show()
                } finally {
                    working = false
                    refresh++
                }
            }
        }

        ScrollViewport { top, bottom ->
            val showBatch = targets.isNotEmpty() && !working && !loading && liveBinder != null && error == null
            Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(top = top + 18.dp, bottom = if (showBatch) 12.dp else bottom),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PageBackButton(::returnToParent)
                            Spacer(Modifier.width(14.dp))
                            Label(stringResource(R.string.ms_freeze_apps), 26, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (liveBinder != null && !working) {
                                RefreshIconButton { if (!loading) refresh++ }
                            }
                        }
                    }
                    if (liveBinder == null || error != null) {
                        item { Label(stringResource(if (liveBinder == null) R.string.ms_stopped else checkNotNull(error)), 15, muted()) }
                    } else {
                        item {
                            AppSearchField(search) {
                                search = it
                                selected = emptySet()
                            }
                        }
                        item {
                            SegmentedOptions(Scope.entries, scope, { stringResource(it.label) }) { option ->
                                if (option != scope) {
                                    scope = option
                                    selected = emptySet()
                                }
                            }
                        }
                        item {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                                StatusFilterButton(
                                    label = stringResource(status.label),
                                    active = status == Status.FROZEN,
                                    description = stringResource(R.string.ms_freeze_status),
                                ) { showStatusFilter = true }
                            }
                        }
                        if (working || loading) {
                            item {
                                AppListProgress(message = if (working) R.string.ms_freeze_working else R.string.ms_loading_apps)
                            }
                        } else if (visible.isEmpty()) {
                            item {
                                Label(stringResource(R.string.ms_search_empty), 15, muted())
                            }
                        }
                        if (!loading) items(visible, key = { it.pkg }) { app ->
                            val checked = app.pkg in selected
                            Block {
                                Row(
                                    Modifier.fillMaxWidth().clip(cardShape).toggleable(
                                        checked, enabled = app.selectable && !working, role = Role.Checkbox,
                                    ) { checkedNow ->
                                        selected = if (checkedNow) selected + app.pkg else selected - app.pkg
                                    }.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    AppRowIcon(app.info, accent())
                                    Column(Modifier.weight(1f)) {
                                        Label(app.name, 17, weight = FontWeight.Medium)
                                        Label(app.pkg, 12, muted())
                                        if (!app.selectable) Label(stringResource(R.string.ms_freeze_unavailable), 12, muted())
                                    }
                                    if (app.selectable) {
                                        FreezeSelectionIndicator(checked)
                                    }
                                }
                            }
                        }
                    }
                }
                if (showBatch) {
                    val freeze = status == Status.AVAILABLE
                    Action(
                        stringResource(if (freeze) R.string.ms_freeze_selected else R.string.ms_thaw_selected, targets.size),
                        Modifier.fillMaxWidth().padding(bottom = bottom), primary = !freeze, danger = freeze,
                    ) {
                        if (freeze) pending = targets else change(targets, false)
                    }
                }
            }
        }
        if (showStatusFilter) {
            Dialog(onDismissRequest = { showStatusFilter = false }) {
                val entrance = rememberDialogEntrance()
                GlassDialogPanel(Modifier.dialogEntrance(entrance)) {
                    Column(
                        Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(15.dp),
                    ) {
                        Label(stringResource(R.string.ms_freeze_status), 22, weight = FontWeight.Bold)
                        ChoiceOptions(Status.entries, status, { stringResource(it.label) }) { option ->
                            if (option != status) {
                                status = option
                                selected = emptySet()
                            }
                            showStatusFilter = false
                        }
                        Action(stringResource(R.string.ms_close), Modifier.fillMaxWidth()) {
                            showStatusFilter = false
                        }
                    }
                }
            }
        }
        pending?.let { targetsToFreeze ->
            FreezeConfirmation(targetsToFreeze, onDismiss = { pending = null }) {
                change(targetsToFreeze, true)
            }
        }
    }
}

@Composable
private fun FreezeSelectionIndicator(checked: Boolean) {
    val tint = accent()
    val fill by animateColorAsState(if (checked) tint else Color.Transparent, label = "selection fill")
    val outline by animateColorAsState(if (checked) tint else muted().copy(alpha = .58f), label = "selection outline")
    val progress by animateFloatAsState(if (checked) 1f else 0f, label = "selection checkmark")
    Box(
        Modifier.size(24.dp).background(fill, CircleShape).border(1.5.dp, outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.graphicsLayer {
            alpha = progress
            scaleX = .8f + .2f * progress
            scaleY = scaleX
        }) {
            Glyph("check", Color.White, 16)
        }
    }
}

@Composable
private fun FreezeCodeInput(value: String, onValueChange: (String) -> Unit) {
    BasicTextField(
        value, onValueChange,
        Modifier.fillMaxWidth().dialogInputSurface().padding(14.dp),
        textStyle = TextStyle(color = ink(), fontSize = 16.sp),
        cursorBrush = SolidColor(accent()),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        decorationBox = { input ->
            Box {
                if (value.isEmpty()) Label(stringResource(R.string.ms_freeze_code_input), 15, muted())
                input()
            }
        },
    )
}

@Composable
private fun FreezeConfirmation(apps: List<FreezeApp>, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val code = remember(apps) { Random.nextInt(1_000, 10_000).toString() }
    var input by remember(code) { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        val entrance = rememberDialogEntrance()
        GlassDialogPanel(Modifier.dialogEntrance(entrance)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Label(stringResource(R.string.ms_freeze_confirm), 20, weight = FontWeight.SemiBold)
                Column(Modifier.heightIn(max = 112.dp).verticalScroll(rememberScrollState())) {
                    apps.forEach { Label(it.name, 14, muted()) }
                }
                Label(stringResource(R.string.ms_freeze_code, code), 15)
                FreezeCodeInput(input) {
                    input = it.mapNotNull(Char::digitToIntOrNull).take(4).joinToString("")
                }
                if (input == code) {
                    Action(stringResource(R.string.ms_freeze_selected, apps.size), Modifier.fillMaxWidth(), danger = true,
                        click = onConfirm)
                }
                Action(stringResource(R.string.ms_close), Modifier.fillMaxWidth(), click = onDismiss)
            }
        }
    }
}
