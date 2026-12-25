package com.monetcarlos.monetsu.manager

import android.content.pm.ApplicationInfo
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.*
import com.kyant.shapes.RoundedRectangle
import com.monetcarlos.monetsu.manager.glass.*
import com.monetcarlos.monetsu.manager.utils.AppIconCache
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable internal fun ink() = colorResource(R.color.ink)
@Composable internal fun muted() = colorResource(R.color.muted)
@Composable internal fun accent(): Color {
    val custom = AccentPreference.color ?: return colorResource(R.color.link)
    val background = colorResource(R.color.soft)
    return remember(custom, background) { readableColor(custom, background) }
}
@Composable internal fun paper() = colorResource(R.color.surface)
@Composable internal fun canvasColor() = colorResource(R.color.page)
internal val cardShape = RoundedCornerShape(24.dp)
internal val optionShape = RoundedRectangle(14.dp)
private val dialogGroupShape = RoundedRectangle(20.dp)
private val dialogInputShape = RoundedRectangle(12.dp)
private val LocalDialogGroup = staticCompositionLocalOf { false }

@Composable
internal fun Modifier.dialogInputSurface(): Modifier {
    var focused by remember { mutableStateOf(false) }
    val fill = colorResource(R.color.soft)
    val outline = if (focused) accent().copy(alpha = .72f) else ink().copy(alpha = .16f)
    return onFocusChanged { focused = it.isFocused }
        .background(fill, dialogInputShape)
        .border(if (focused) 1.dp else .75.dp, outline, dialogInputShape)
}

@Composable internal fun Label(value: String, size: Int = 16, color: Color = ink(),
    weight: FontWeight = FontWeight.Normal, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE) =
    BasicText(value, modifier, style = TextStyle(color = color, fontSize = size.sp, lineHeight = (size * 1.36f).sp,
        fontWeight = weight), maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
internal fun AppListProgress(modifier: Modifier = Modifier, @StringRes message: Int = R.string.ms_loading_apps) {
    val color = accent()
    val rotation by rememberInfiniteTransition(label = "App list progress").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing)),
        label = "Arc rotation",
    )
    Row(
        modifier.padding(vertical = 4.dp).semantics(mergeDescendants = true) {
            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(Modifier.size(18.dp).padding(2.dp)) {
            val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(color.copy(alpha = .16f), style = stroke)
            drawArc(color, startAngle = rotation - 90f, sweepAngle = 100f, useCenter = false, style = stroke)
        }
        Label(stringResource(message), 14, muted())
    }
}

@Composable internal fun Glyph(name: String, color: Color = ink(), side: Int = 23) {
    val context = LocalContext.current
    val glyph = remember(context,name) { StudioUi.Glyph(context, name, color.toArgb()) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.size(side.dp)) {
        glyph.tint(color.toArgb())
        glyph.drawAt(drawContext.canvas.nativeCanvas, size.width, size.height, rtl)
    }
}

@Composable internal fun Tile(icon: String, color: Color) {
    Box(Modifier.size(36.dp).background(Brush.verticalGradient(listOf(lerp(color, Color.White, .19f),color)),
        RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) { Glyph(icon,Color.White,21) }
}

@Composable
internal fun AppRowIcon(app: ApplicationInfo, placeholderColor: Color) {
    val context = LocalContext.current.applicationContext
    val icon by produceState<ImageBitmap?>(null, app.uid, app.packageName, app.sourceDir) {
        value = withContext(AppIconCache.dispatcher()) {
            runCatching {
                AppIconCache.getOrLoadBitmap(context, app, app.uid / 100000, 120)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        val bitmap = icon
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, modifier = Modifier.fillMaxSize())
        } else {
            Tile("app_grid", placeholderColor)
        }
    }
}

@Composable internal fun Block(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val inDialog = LocalDialogContent.current
    val shape = if (inDialog) dialogGroupShape else cardShape
    val background = if (inDialog) colorResource(R.color.soft) else paper()
    val outline = if (inDialog) {
        Modifier.drawWithContent {
            drawContent()
            drawGlassEdge(shape)
        }
    } else Modifier
    Column(
        modifier.fillMaxWidth().clip(shape).background(background)
            .hdrOptionFill(LocalGlassHdr.current).then(outline),
    ) {
        if (inDialog) {
            CompositionLocalProvider(LocalDialogGroup provides true) { content() }
        } else {
            content()
        }
    }
}

@Composable internal fun Rule() {
    val inDialog = LocalDialogContent.current
    val color = if (inDialog) ink().copy(alpha = .14f) else colorResource(R.color.divider)
    Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(if (inDialog) .8.dp else .6.dp)
        .background(color))
}

@Composable
internal fun <T> FilterOptions(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { option ->
            val active = option == selected
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (active) accent().copy(alpha = .14f) else paper())
                    .selectable(selected = active, role = Role.RadioButton) { onSelect(option) }
                    .heightIn(min = 48.dp).padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Label(label(option), 14, if (active) accent() else ink())
            }
        }
    }
}

@Composable
internal fun <T> SegmentedOptions(
    options: List<T>,
    selection: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    if (options.isEmpty()) return
    val dark = isSystemInDarkTheme()
    val track = lerp(canvasColor(), ink(), if (dark) .10f else .08f)
    val thumb = if (dark) lerp(colorResource(R.color.soft), ink(), .13f) else paper()
    val index = options.indexOf(selection)
    val movingThumb = remember(options) { Animatable(index.coerceAtLeast(0).toFloat()) }
    var dragPosition by remember(options) { mutableStateOf<Float?>(null) }
    var dragFinished by remember(options) { mutableIntStateOf(0) }
    val selectedIndex by rememberUpdatedState(index)
    val select by rememberUpdatedState(onSelect)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    LaunchedEffect(movingThumb, index, dragFinished) {
        dragPosition?.let { movingThumb.snapTo(it) }
        dragPosition = null
        movingThumb.animateTo(index.coerceAtLeast(0).toFloat(), tween(durationMillis = 240))
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .background(track, GlassCapsule)
            .padding(4.dp)
            .selectableGroup()
            .pointerInput(options, rtl) {
                fun moveThumb(x: Float) {
                    val segmentWidth = size.width.toFloat() / options.size
                    val distance = if (rtl) size.width - x else x
                    dragPosition = (distance / segmentWidth - .5f).coerceIn(0f, options.lastIndex.toFloat())
                }
                detectHorizontalDragGestures(
                    onDragStart = { moveThumb(it.x) },
                    onDragCancel = { dragFinished++ },
                    onDragEnd = {
                        val target = dragPosition?.roundToInt()
                        if (target != null && target != selectedIndex) select(options[target])
                        dragFinished++
                    },
                ) { change, _ -> moveThumb(change.position.x) }
            }
    ) {
        if (index >= 0 || dragPosition != null) {
            val segmentWidth = maxWidth / options.size
            Box(Modifier.matchParentSize()) {
                Box(
                    Modifier.offset {
                        IntOffset((segmentWidth.toPx() * (dragPosition ?: movingThumb.value)).roundToInt(), 0)
                    }
                        .width(segmentWidth).fillMaxHeight()
                        .shadow(3.dp, GlassCapsule, clip = false)
                        .background(thumb, GlassCapsule)
                )
            }
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            options.forEachIndexed { optionIndex, option ->
                val selected = optionIndex == index
                val highlighted = (dragPosition?.roundToInt() ?: index) == optionIndex
                Box(
                    Modifier.weight(1f).fillMaxHeight().heightIn(min = 44.dp)
                        .clip(GlassCapsule)
                        .selectable(selected, role = Role.RadioButton) { onSelect(option) }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        label(option),
                        style = TextStyle(
                            color = if (highlighted) accent() else ink(),
                            fontSize = 14.sp,
                            lineHeight = 18.sp,
                            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun StatusFilterButton(
    label: String,
    active: Boolean,
    description: String? = null,
    onClick: () -> Unit,
) {
    val color = if (active) accent() else muted()
    Box(
        Modifier.widthIn(max = 160.dp).heightIn(min = 44.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.background(if (active) color.copy(alpha = .13f) else paper(), CircleShape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Label(label, 13, color, FontWeight.Medium, Modifier.weight(1f, fill = false), lines = 2)
            Glyph("chevron_down", color, 14)
        }
    }
}

@Composable
internal fun <T> ChoiceOptions(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        options.forEach { option ->
            val isSelected = option == selected
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clip(optionShape)
                    .selectable(isSelected, role = Role.RadioButton) { onSelect(option) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Label(label(option), modifier = Modifier.weight(1f))
                if (isSelected) Glyph("check", accent(), 20)
            }
        }
    }
}

@Composable
internal fun Line(
    title: String,
    detail: String = "",
    leading: (@Composable () -> Unit)? = null,
    value: String? = null,
    click: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().clip(optionShape)
            .then(if (click != null) Modifier.clickable(onClick = click) else Modifier)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Label(title,17,weight=FontWeight.Medium)
            if (detail.isNotBlank()) Label(detail,13,muted())
            if (!value.isNullOrBlank()) Label(value, 12, accent(), modifier = Modifier.padding(top = 3.dp))
        }
        if (click != null) Glyph("chevron",colorResource(R.color.chevron),17)
        else Spacer(Modifier.size(17.dp))
    }
}

@Composable internal fun Action(text:String, modifier: Modifier=Modifier, primary:Boolean=false, danger:Boolean=false,
    click:()->Unit) {
    val inDialogGroup = LocalDialogGroup.current
    val soft = colorResource(R.color.soft)
    val background = if (inDialogGroup) soft else paper()
    val back = rememberCanvasBackdrop { drawRect(background) }
    val custom = AccentPreference.color
    val primaryColor = if (custom == null) colorResource(R.color.primary_button)
        else remember(custom) { readableColor(custom, Color.White) }
    val tint = when {
        danger -> Color(0xFFD63C35)
        primary -> primaryColor
        inDialogGroup -> lerp(soft, ink(), if (isSystemInDarkTheme()) .13f else .09f)
        else -> soft
    }
    LiquidButton(click, back, modifier, surfaceColor=tint, contentPadding=12.dp, castShadow=primary) {
        Label(text,16,if(primary || danger) Color.White else accent(),FontWeight.SemiBold,lines=1)
    }
}

@Composable
internal fun Switch(value: Boolean, title: String, optimistic: Boolean = true, toggle: (Boolean) -> Unit) {
    val base = paper()
    val back = rememberCanvasBackdrop { drawRect(base) }
    val current = rememberUpdatedState(value)
    val act = rememberUpdatedState(toggle)
    val view = LocalView.current
    val change = remember(view) { { v:Boolean ->
        if (v != current.value) {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            act.value(v)
        }
    } }
    LiquidToggle({ current.value }, change, back, Modifier.semantics {
        contentDescription = title
        role = Role.Switch
        toggleableState = androidx.compose.ui.state.ToggleableState(value)
        onClick { change(!value); true }
    }, optimistic = optimistic)
}

internal enum class DockTab(val page: Int, val label: Int, val icon: String) {
    HOME(0, R.string.ms_home, "home"),
    TERMINAL(1, R.string.ms_tools_terminal, "code"),
    SETTINGS(2, R.string.ms_settings, "gear"),
}

@Composable internal fun Dock(tab: Int, tabs: List<DockTab>, choose: (Int) -> Unit, back: Backdrop, modifier: Modifier) {
    val selectedTab = rememberUpdatedState(tab)
    val callback = rememberUpdatedState(choose)
    val read = remember(tabs) { { tabs.indexOfFirst { it.page == selectedTab.value }.coerceAtLeast(0) } }
    val write = remember(tabs) { { index: Int -> tabs[index].page.let { if (it != selectedTab.value) callback.value(it) } } }
    val visibleSelection = tabs.any { it.page == tab }
    val normal = ink()
    val selectedColor = if (AccentPreference.color != null) accent()
        else if (isSystemInDarkTheme()) Color(0xFF0091FF) else Color(0xFF0088FF)
    LiquidBottomTabs(read, write, back, tabs.size, modifier, showSelection = visibleSelection) { selection, reflection, lensBlend ->
        val blend = rememberUpdatedState(lensBlend)
        tabs.forEachIndexed { i, item ->
            val strength by remember(selection,i) { derivedStateOf {
                (1f - abs(selection() - i).coerceAtMost(1f)) * (1f - blend.value())
            } }
            val color = if (reflection) selectedColor else lerp(normal, selectedColor, if (visibleSelection) strength else 0f)
            LiquidBottomTab({write(i)},Modifier.semantics(mergeDescendants=true) { selected = tab == item.page },!reflection) {
                Glyph(item.icon,color)
                Label(stringResource(item.label),11,color,FontWeight.Medium,lines=1)
            }
        }
    }
}

@Composable
internal fun PageBackButton(back: () -> Unit) {
    PageHeaderIconButton(stringResource(R.string.ms_back), "back", back, hdrForeground = true)
}

@Composable
internal fun RefreshIconButton(onClick: () -> Unit) {
    PageHeaderIconButton(stringResource(R.string.ms_refresh), "refresh", onClick)
}

@Composable
private fun PageHeaderIconButton(label: String, icon: String, onClick: () -> Unit, hdrForeground: Boolean = false) {
    val surface = canvasColor()
    val backdrop = rememberCanvasBackdrop { drawRect(surface) }
    LiquidIconButton(backdrop, label, isSystemInDarkTheme(), onClick, hdrForeground = hdrForeground) {
        Glyph(icon)
    }
}

@Composable
internal fun Page(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ScrollViewport { top, bottom ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 18.dp, top = top + 18.dp, end = 18.dp, bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            PageBackButton(back)
            Label(title, 32, weight = FontWeight.Bold)
            content()
        }
    }
}
