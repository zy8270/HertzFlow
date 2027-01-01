package com.rnzhy.powerview

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.background
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.material.icons.filled.Menu
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rnzhy.powerview.ui.theme.CodeColors as C

internal data class HomePanel(val label: String, val page: PanelPage? = null, val did: String = "", val tools: Boolean = false) {
    val id get() = if (tools) "tools" else page?.let { signalHeadlineKey(it.tab) } ?: powerHeadlineKey(did)
}

internal fun homePanels(
    plugs: List<MiDevice>, order: List<String> = emptyList(), slots: Set<Int> = setOf(0, 1),
) = buildList {
    PanelPage.entries.filter { slots.showsPanel(it.tab) }.forEach { add(HomePanel(it.title, it)) }
    add(HomePanel(ui("工具"), tools = true))
    add(HomePanel(ui("电池")))
    plugs.distinctBy { it.did }.filter { it.did.isNotEmpty() }.forEach {
        add(HomePanel(it.name.ifBlank { it.model.ifBlank { ui("插座") } }, did = it.did))
    }
}.sortedBy { panel -> order.indexOf(panel.id).takeIf { it >= 0 } ?: Int.MAX_VALUE }

// 排序时保留暂时隐藏的 SIM 在原列表中的位置。
internal fun List<String>.withHiddenSims(previous: List<String>): List<String> = toMutableList().apply {
    previous.forEachIndexed { index, id ->
        if ((id == signalHeadlineKey(0) || id == signalHeadlineKey(1)) && id !in this)
            add(index.coerceAtMost(size), id)
    }
}

internal fun <T> List<T>.moved(from: Int, to: Int) = toMutableList().apply {
    add(to.coerceIn(indices), removeAt(from))
}.toList()

@Composable
private fun SourceTag(remote: Boolean, transport: String?) {
    val color = when {
        !remote -> C.PowerLine
        transport == null -> C.TextDim
        transport == "离线" -> C.Discharging
        else -> C.Charging
    }
    SmallTag(ui(if (remote) "远端" else "本机"), color)
}

@Composable
internal fun SmallTag(label: String, color: Color) {
    Text(label, color = color, fontSize = 11.sp, maxLines = 1, lineHeight = 13.sp,
        modifier = Modifier.background(color.copy(alpha = .14f), RoundedCornerShape(3.dp))
            .padding(horizontal = 2.dp, vertical = 1.dp))
}

internal fun selectedPanel(panels: List<HomePanel>, signal: Boolean, tab: Int, did: String?): HomePanel {
    val key = if (signal) signalHeadlineKey(tab) else powerHeadlineKey(did)
    return panels.firstOrNull { it.id == key } ?: panels.first { it.id == "battery" }
}

@Composable
internal fun PanelSelector(
    panels: List<HomePanel>, selected: HomePanel, scroll: LazyListState, settings: AppSettings,
    live: Map<String, PlugLive>, onPick: (HomePanel) -> Unit,
    onToggleSignal: (Int) -> Unit, onTogglePower: (String?) -> Unit,
) {
    var fromRight by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val starts by SignalService.starts.collectAsState()
    val maxMenu = LocalConfiguration.current.screenHeightDp.dp * 0.55f
    fun choose(panel: HomePanel) {
        expanded = false
        if (selected != panel) onPick(panel)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth
        LaunchedEffect(selected.id, panels, width, expanded) {
            if (expanded) return@LaunchedEffect
            val info = scroll.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == selected.id }
            when {
                item == null -> scroll.scrollToItem(panels.indexOf(selected))
                item.offset < 0 -> scroll.animateScrollBy(item.offset.toFloat())
                item.offset + item.size > info.viewportEndOffset - info.afterContentPadding ->
                    scroll.animateScrollBy((item.offset + item.size + info.afterContentPadding - info.viewportEndOffset).toFloat())
            }
        }
        val rail = C.Panel
        val railHeight = if (selected.tools) 36.dp else 46.dp
        val toggleLabel = if (expanded) ui("收起面板") else ui("展开全部面板")
        Row(Modifier.fillMaxWidth().background(rail, RoundedCornerShape(8.dp)),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.heightIn(min = railHeight)
                .clickable(role = Role.Button, onClickLabel = toggleLabel) { fromRight = false; expanded = !expanded }
                .padding(start = 11.dp, end = 4.dp), contentAlignment = Alignment.Center) {
                Text(ui("面板："), color = C.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
            Box(Modifier.width(1.dp).height(20.dp).background(C.Border))
            LazyRow(
                Modifier.weight(1f).excludePanelSwipe().drawWithContent {
                    drawContent()
                    val fade = minOf(24.dp.toPx(), size.width / 3)
                    if (fade <= 0f) return@drawWithContent
                    if (scroll.canScrollBackward) drawRect(
                        Brush.horizontalGradient(listOf(rail, rail.copy(alpha = 0f)), 0f, fade),
                        size = Size(fade, size.height))
                    if (scroll.canScrollForward) drawRect(
                        Brush.horizontalGradient(listOf(rail.copy(alpha = 0f), rail), size.width - fade, size.width),
                        topLeft = Offset(size.width - fade, 0f), size = Size(fade, size.height))
                }, state = scroll, contentPadding = PaddingValues(horizontal = 4.dp),
            ) {
                itemsIndexed(panels, key = { _, panel -> panel.id }) { index, panel ->
                    val active = panel == selected
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (index > 0) Box(Modifier.width(1.dp).height(16.dp).background(C.Border))
                        Box(Modifier.widthIn(max = width * 0.5f).heightIn(min = railHeight)
                            .selectable(active, role = Role.Tab) { choose(panel) }, contentAlignment = Alignment.Center) {
                            Text(panel.label, color = motionColor(if (active) C.PowerLine else C.Text),
                                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(horizontal = if (selected.tools) 9.dp else 13.dp))
                        }
                    }
                }
            }
            Box(Modifier.width(1.dp).height(20.dp).background(C.Border))
            IconButton(onClick = { fromRight = true; expanded = !expanded }, modifier = Modifier.size(if (selected.tools) 36.dp else 42.dp)) {
                Icon(Icons.Filled.ArrowDropDown, toggleLabel,
                    modifier = Modifier.size(24.dp).turnTo(if (expanded) 180f else 0f), tint = C.Text)
            }
        }
        val menuScroll = rememberScrollState()
        val rowHeight = with(LocalDensity.current) { maxOf(42.dp, 34.sp.toDp()) }
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val density = LocalDensity.current
        val menuWidth = remember(panels, density, width, measurer) {
            with(density) {
                fun measure(label: String, size: Int) = measurer.measure(label,
                    androidx.compose.ui.text.TextStyle(fontSize = size.sp), maxLines = 1).size.width.toDp()
                val tag = maxOf(measure(ui("本机"), 11), measure(ui("远端"), 11))
                val pill = maxOf(measure(ui("记录中"), 11), measure(ui("已停止"), 11))
                val name = panels.maxOf { measure(it.label, 14) }.coerceAtMost(138.dp)
                minOf(width, name + tag + pill + 92.dp)
            }
        }
        Box(Modifier.align(if (fromRight) Alignment.CenterEnd else Alignment.CenterStart)
            .width(menuWidth).height(46.dp)) {
            if (expanded) DimBehindPopup()
            DropdownMenu(expanded, { expanded = false }, modifier = Modifier.width(menuWidth).heightIn(max = maxMenu),
                scrollState = menuScroll, containerColor = C.PanelAlt, shape = RoundedCornerShape(10.dp)) {
                SortableRows(panels, menuScroll, rowHeight, idOf = { it.id },
                    isActive = { selected == it }, topInset = 8.dp, horizontalPadding = 10.dp,
                    onOrder = { rows -> Prefs.setHomeOrder(rows.map { it.id }.withHiddenSims(settings.homeOrder)) },
                    interaction = { panel -> Modifier.selectable(selected == panel, role = Role.Tab) { choose(panel) } },
                ) { panel ->
                    val active = selected == panel
                    SourceTag(panel.did.isNotEmpty(), live[panel.did]?.transport)
                    Spacer(Modifier.width(6.dp))
                    Text(panel.label, color = if (active) C.PowerLine else C.Text, fontSize = 14.sp,
                        modifier = Modifier.weight(1f).padding(end = 8.dp), lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (panel.tools) return@SortableRows
                    if (panel.page != null) {
                        val tab = panel.page.tab
                        RecordingPill(tab in starts, { onToggleSignal(tab) })
                    } else {
                        val did = panel.did.takeIf { it.isNotEmpty() }
                        RecordingPill(if (did == null) settings.recordBattery else did !in settings.disabledPlugs,
                            { onTogglePower(did) })
                    }
                }
            }
        }
    }
}


// 同一套长按、边缘滚动和换位动画用于首页面板、曲线按钮和列表字段。
@Composable
internal fun <T> SortableRows(
    items: List<T>, menuScroll: ScrollState, rowHeight: Dp,
    idOf: (T) -> String, isActive: (T) -> Boolean = { false },
    topInset: Dp = 0.dp, horizontalPadding: Dp = 0.dp,
    onOrder: (List<T>) -> Unit, interaction: (T) -> Modifier,
    content: @Composable RowScope.(T) -> Unit,
) {
    val commit by rememberUpdatedState(onOrder)
    val step = with(LocalDensity.current) { rowHeight.roundToPx().toFloat() }
    val haptic = LocalHapticFeedback.current
    var rows by remember(items, step) { mutableStateOf(items) }
    var dragging by remember(items, step) { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    var finger by remember { mutableFloatStateOf(0f) }
    fun moveBy(delta: Float) {
        val from = rows.indexOfFirst { idOf(it) == dragging }
        if (from < 0) return
        offset += delta
        val to = (from + (offset / step).roundToInt()).coerceIn(rows.indices)
        if (to != from) {
            rows = rows.moved(from, to)
            offset -= (to - from) * step
        }
    }
    LaunchedEffect(dragging, step, items) {
        if (dragging == null) return@LaunchedEffect
        while (dragging != null) {
            val speed = when {
                finger < step * .65f -> -step / 9
                finger > menuScroll.viewportSize - step * .65f -> step / 9
                else -> 0f
            }
            if (speed != 0f) moveBy(menuScroll.scrollBy(speed))
            delay(16)
        }
    }
    rows.forEachIndexed { index, item ->
        val id = idOf(item)
        key(id) {
            val active = isActive(item)
            val lifted = dragging == id
            // 按稳定 ID 保留视觉位置，换位后从上一次的位置滑向新的行号。
            val target = index * step
            val position = remember(step) { Animatable(target) }
            var releasedAt by remember(step) { mutableStateOf<Float?>(null) }
            val lift by animateFloatAsState(if (lifted) 1f else 0f, tween(CONTROL_MS), label = "itemLift")
            LaunchedEffect(target, lifted) {
                if (!lifted) {
                    releasedAt?.let { position.snapTo(it) }
                    releasedAt = null
                    position.animateTo(target, tween(CONTROL_MS))
                }
            }
            val fill = motionColor(when {
                lifted -> Color(0xFF284460)
                active -> C.PowerLine.copy(alpha = .10f)
                else -> Color.Transparent
            })
            Row(Modifier.fillMaxWidth().height(rowHeight).zIndex(if (lifted) 2f else lift)
                .graphicsLayer {
                    translationY = if (lifted) offset else (releasedAt ?: position.value) - target
                    scaleX = 1f + .015f * lift
                    scaleY = 1f + .045f * lift
                    shadowElevation = 8.dp.toPx() * lift
                    shape = RoundedCornerShape(8.dp * lift)
                    clip = lift > 0f
                }
                .background(fill)
                .pointerInput(id, items, step) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = {
                            releasedAt = null
                            offset = 0f
                            finger = rows.indexOf(item) * step + it.y + topInset.toPx() - menuScroll.value
                            dragging = id
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            finger += amount.y
                            moveBy(amount.y)
                        },
                        onDragEnd = {
                            releasedAt = rows.indexOf(item) * step + offset
                            dragging = null
                            commit(rows)
                        },
                        onDragCancel = {
                            if (dragging == id) {
                                releasedAt = rows.indexOf(item) * step + offset
                                dragging = null
                                rows = items
                            }
                        }
                    )
                }
                .then(interaction(item))
                .padding(horizontal = horizontalPadding), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Menu, ui("长按拖动排序"), tint = if (lifted) C.PowerLine else C.TextDim,
                    modifier = Modifier.padding(end = 6.dp).size(18.dp))
                content(item)
            }
        }
    }
}
