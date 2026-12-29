package com.rnzhy.powerview

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 曲线展示长度。记录本身固定保留 24 小时。 */
enum class ChartWindow(val minutes: Int) {
    M1(1), M5(5), M15(15), M30(30), H1(60), H3(180), H6(360), H12(720), H24(1440);

    val millis: Long get() = minutes * 60_000L

    val label: String
        get() = if (minutes >= 60) (if (inEnglish) "${minutes / 60} h" else "${minutes / 60} 小时") else (if (inEnglish) "$minutes min" else "$minutes 分钟")

    val shortLabel: String
        get() = if (minutes >= 60) "${minutes / 60}h" else "${minutes}m"

    companion object {
        fun fromMinutes(minutes: Int): ChartWindow =
            entries.firstOrNull { it.minutes == minutes } ?: M5
    }
}

/**
 * 曲线窗口长度的短标签，双指缩放后可以是任意值（不再是预设档）。
 * 例：45s / 8m / 1h / 1h30m / 24h。
 */
fun formatWindowLabel(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(1L)
    if (totalSec < 60L) return "${totalSec}s"
    val totalMin = totalSec / 60L
    if (totalMin < 60L) return "${totalMin}m"
    val h = totalMin / 60L
    val m = totalMin % 60L
    return if (m == 0L) "${h}h" else "${h}h${m}m"
}

/** 曲线停摆（锁定 / 拖动历史）后自动回到实时的等待时长选项；0 = 不自动恢复。 */
enum class AutoRestore(val minutes: Int, private val rawLabel: String) {
    MIN1(1, "1 分钟"),
    MIN3(3, "3 分钟"),
    MIN5(5, "5 分钟"),
    MIN10(10, "10 分钟"),
    NEVER(0, "不自动恢复"),
    ;

    val label get() = ui(rawLabel)

    companion object {
        val Default = MIN3

        fun fromMinutes(minutes: Int): AutoRestore =
            entries.firstOrNull { it.minutes == minutes } ?: Default
    }
}

enum class ViewMode { CHART, LIST }

/**
 * 可在曲线上勾选的指标。
 *
 * 功率是主曲线**常驻**、不可关闭，所以不在勾选列表里（按钮里也没有它）；
 * 电量顶替了原来功率按钮的位置。勾选集合允许为空——空时曲线只剩功率。
 */
enum class Metric(private val rawLabel: String, val unit: String) {
    POWER("功率", "W"),
    LEVEL("电量", "%"),
    VOLTAGE("电压", "V"),
    CURRENT("电流", "A"),
    TEMPERATURE("温度", "°C"),
    ;

    val label get() = ui(rawLabel)

    companion object {
        /** 勾选按钮的候选集（不含功率）。 */
        val Togglable = entries.filter { it != POWER }

        /** 默认勾选：电量 + 电压 + 电流。 */
        val Default = setOf(LEVEL, VOLTAGE, CURRENT)
    }
}

/** 滑杆使用整数格，避免浮点秒数在保存和显示时产生误差。 */
data class SampleRate(val tenths: Int) {
    init { require(tenths in MIN..MAX) }

    val intervalMs: Long get() = tenths * 100L
    val label: String get() = (if (inEnglish) "${tenths / 10}.${tenths % 10} s" else "${tenths / 10}.${tenths % 10} 秒")

    companion object {
        const val MIN = 1
        const val MAX = 30
        val NORMAL = SampleRate(10)
        val SLOW = SampleRate(20)

        fun fromMs(ms: Long): SampleRate =
            if (ms in 100L..3000L && ms % 100L == 0L) SampleRate((ms / 100L).toInt()) else NORMAL
    }
}

data class SamplingRates(
    val battery: SampleRate = SampleRate.NORMAL,
    val plug: SampleRate = SampleRate.NORMAL,
    val signal: SampleRate = SampleRate.SLOW,
) {
    fun save(write: (String, Long) -> Unit) {
        write(BATTERY, battery.intervalMs)
        write(PLUG, plug.intervalMs)
        write(SIGNAL, signal.intervalMs)
    }

    companion object {
        private const val BATTERY = "battery_sample_ms"
        private const val PLUG = "plug_sample_ms"
        private const val SIGNAL = "signal_sample_ms"

        fun load(read: (String, Long) -> Long): SamplingRates {
            // 旧档位仅控制电池和插座。信号一直按 2 秒采集。
            val legacy = read("sample_rate_ms", SampleRate.NORMAL.intervalMs)
            return SamplingRates(
                SampleRate.fromMs(read(BATTERY, legacy)),
                SampleRate.fromMs(read(PLUG, legacy)),
                SampleRate.fromMs(read(SIGNAL, SampleRate.SLOW.intervalMs)),
            )
        }
    }
}

/**
 * 展示换算系数。
 *
 * 记录里只存**原始**电流/电压（不校准），双电芯与 mA 单位在渲染时再乘。
 * 这样切换开关只会让整条曲线等比缩放，不会把历史数据污染成 1000 倍，
 * 也就不会出现"关掉 mA 后纵轴被顶爆、其它曲线被压平"的问题。
 */
data class DisplayScale(
    val voltageFactor: Float,
    val currentFactor: Float,
) {
    val powerFactor: Float get() = voltageFactor * currentFactor

    companion object {
        val Identity = DisplayScale(1f, 1f)

        fun of(settings: AppSettings) = DisplayScale(
            voltageFactor = if (settings.dualCell) 2f else 1f,
            currentFactor = if (settings.currentUnitMa) 1000f else 1f,
        )
    }
}

data class AppSettings(
    /** 双电芯：与 base.apk 一致，把电压 ×2。 */
    val dualCell: Boolean = false,
    /** 部分机型把 µA 报成 mA，开启后电流 ×1000。 */
    val currentUnitMa: Boolean = false,
    /** App 内悬浮窗。 */
    val overlayEnabled: Boolean = false,
    /** 悬浮窗位置，按可用宽高比例保存，旋转后仍能贴边。 */
    val overlayXFraction: Float = 0.82f,
    val overlayYFraction: Float = 0.16f,
    /**
     * 曲线窗口长度（毫秒）。双指缩放后可以是任意值，不再受预设档约束；
     * 预设档 [ChartWindow] 只作为选择器里的快捷入口。
     */
    val windowMs: Long = ChartWindow.M5.millis,
    /** 曲线停摆后自动回到实时的等待时长。 */
    val autoRestore: AutoRestore = AutoRestore.Default,
    val viewMode: ViewMode = ViewMode.CHART,
    /** 曲线上勾选的指标。 */
    val metrics: Set<Metric> = Metric.Default,
    /** 极致保活：前台服务 + WakeLock + JobScheduler + 心跳闹钟。 */
    val keepAlive: Boolean = true,
    val recordEnabled: Boolean = true,
    val rates: SamplingRates = SamplingRates(),
    val panelOrders: Map<PanelPage, PanelOrder> = PanelPage.entries.associateWith { it.decode(null) },
    /** 首页是否显示调试日志面板。 */
    val showDebugPanel: Boolean = true,
    /** 列表视图的展示间隔：1 秒 = 每条都展示，其余按时间取整点抽样。 */
    val listIntervalMs: Long = 1_000L,
    /** 用户主动点了“停止”。为 true 时保活机制不再自动拉起服务。 */
    val userStopped: Boolean = false,
    /** 当前曲线数据源："" = 本机电池，否则为插座 did。 */
    val miActiveDid: String = "",
    val signalSelected: Boolean = false,
    // null 表示还没选择过信号源。只在首次选择时默认启用，之后尊重手动停录。
    val recordSignal: Boolean? = null,
    val homeOrder: List<String> = emptyList(),
    val disabledSignals: Set<Int> = emptySet(),
    /**
     * 本机电池是否记录。
     *
     * 冷启动保留上次手动选择。
     * 运行中可以单独关掉，关掉后只停落盘，不影响界面上的实时数字。
     */
    val recordBattery: Boolean = true,
    /**
     * **被用户关掉记录**的插座 did 集合（存"关闭"而不是"开启"，
     * 这样新发现的插座默认就是开启的，不需要额外迁移逻辑）。
     *
     * 停录时保留历史数据，只联网同步通断状态。
     */
    val disabledPlugs: Set<String> = emptySet(),
)

/**
 * 全局设置。用 StateFlow 暴露，Service 与 UI 共用同一份，避免各自读盘、各自轮询。
 */
object Prefs {
    /** 双指缩放的窗口长度上下限：最短 30 秒，最长 24 小时（= 记录保留上限）。 */
    const val MIN_WINDOW_MS = 30_000L
    const val MAX_WINDOW_MS = 24 * 60 * 60_000L

    private const val NAME = "hertzflow_prefs"
    private const val KEY_DUAL_CELL = "dual_cell"
    private const val KEY_UNIT_MA = "current_unit_ma"
    private const val KEY_OVERLAY = "overlay_enabled"
    private const val KEY_OVERLAY_DISABLED_AT = "overlay_disabled_at_ms"
    private const val KEY_OVERLAY_X = "overlay_x"
    private const val KEY_OVERLAY_Y = "overlay_y"
    private const val KEY_WINDOW = "chart_window_minutes"
    private const val KEY_WINDOW_MS = "chart_window_ms"
    private const val KEY_AUTO_RESTORE = "auto_restore_minutes"
    private const val KEY_VIEW = "view_mode"
    private const val KEY_METRICS = "chart_metrics"
    private const val KEY_KEEP_ALIVE = "keep_alive"
    private const val KEY_RECORD = "record_enabled"
    private const val KEY_SHOW_DEBUG = "show_debug_panel"
    private const val KEY_LIST_INTERVAL = "list_interval_ms"
    private const val KEY_USER_STOPPED = "user_stopped"
    private const val KEY_MI_ACTIVE = "mi_active_did"
    private const val KEY_SIGNAL_SELECTED = "signal_selected"
    private const val KEY_DISABLED_SIGNALS = "disabled_signal_tabs"
    private const val KEY_RECORD_SIGNAL = "record_signal"
    private const val KEY_RECORD_BATTERY = "record_battery"
    private const val KEY_DISABLED_PLUGS = "disabled_plugs"

    @Volatile
    private var appContext: Context? = null

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        val current = prefs()
        val previousName = ctx.packageName.substringAfterLast('.') + "_prefs"
        val previous = if (current.all.isEmpty()) ctx.getSharedPreferences(previousName, Context.MODE_PRIVATE) else null
        val migrate = previous != null && previous.all.isNotEmpty()
        val loaded = read(if (migrate) requireNotNull(previous) else current)
        if (migrate) save(loaded)
        _settings.value = loaded
        SignalTrace.start(ctx)
    }

    private fun prefs(): android.content.SharedPreferences {
        val ctx = appContext ?: error("Prefs.init() 未调用")
        return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    }

    fun setDualCell(enabled: Boolean) = update { it.copy(dualCell = enabled) }

    fun setCurrentUnitMa(enabled: Boolean) = update { it.copy(currentUnitMa = enabled) }

    fun setOverlayEnabled(enabled: Boolean) {
        // 记录关闭时刻：3 秒内重新开启视为「找回悬浮窗」，位置重置到上半屏中间
        if (_settings.value.overlayEnabled && !enabled) {
            prefs().edit { putLong(KEY_OVERLAY_DISABLED_AT, System.currentTimeMillis()) }
        }
        update { it.copy(overlayEnabled = enabled) }
    }

    /** 悬浮窗最近一次被手动关闭的时刻（毫秒）；从未关闭过返回 0。 */
    fun overlayDisabledAtMs(): Long = prefs().getLong(KEY_OVERLAY_DISABLED_AT, 0L)

    fun setOverlayPosition(xFraction: Float, yFraction: Float) = update {
        it.copy(
            overlayXFraction = xFraction.coerceIn(0f, 1f),
            overlayYFraction = yFraction.coerceIn(0f, 1f),
        )
    }

    fun setWindow(window: ChartWindow) = update { it.copy(windowMs = window.millis) }

    /** 双指缩放后的任意窗口长度，夹在 [MIN_WINDOW_MS] ~ [MAX_WINDOW_MS]。 */
    fun setWindowMs(ms: Long, persist: Boolean = true) = update(persist) {
        it.copy(windowMs = ms.coerceIn(MIN_WINDOW_MS, MAX_WINDOW_MS))
    }

    fun setAutoRestore(mode: AutoRestore) = update { it.copy(autoRestore = mode) }

    fun setViewMode(mode: ViewMode) = update { it.copy(viewMode = mode) }

    /** 功率常驻不可关，勾选集合允许为空（空时曲线只剩功率）。 */
    fun toggleMetric(metric: Metric) = update { current ->
        val next = if (metric in current.metrics) current.metrics - metric else current.metrics + metric
        current.copy(metrics = next)
    }

    fun setKeepAlive(enabled: Boolean) = update { it.copy(keepAlive = enabled) }

    fun setRecordEnabled(enabled: Boolean) = update { it.copy(recordEnabled = enabled) }

    fun setPanelOrder(page: PanelPage, order: PanelOrder) = update {
        it.copy(panelOrders = it.panelOrders + (page to order))
    }

    fun setBatteryRate(rate: SampleRate) = update { it.copy(rates = it.rates.copy(battery = rate)) }
    fun setPlugRate(rate: SampleRate) = update { it.copy(rates = it.rates.copy(plug = rate)) }
    fun setSignalRate(rate: SampleRate) = update { it.copy(rates = it.rates.copy(signal = rate)) }

    fun setShowDebugPanel(show: Boolean) = update { it.copy(showDebugPanel = show) }

    fun setListInterval(intervalMs: Long) = update { it.copy(listIntervalMs = intervalMs) }

    fun setUserStopped(stopped: Boolean) = update { it.copy(userStopped = stopped) }

    /** 切换曲线数据源（"" = 本机电池）。 */
    fun setMiActiveDid(did: String) = update { it.copy(miActiveDid = did, signalSelected = false) }

    fun applyLaunchRecording() = update { it.forNewLaunch() }

    fun selectSignal() = update { it.copy(signalSelected = true, recordSignal = it.recordSignal ?: true) }

    fun setHomeOrder(ids: List<String>) = update { it.copy(homeOrder = ids) }

    fun setSignalRecording(tab: Int, enabled: Boolean) = update { it.withSignalRecording(tab, enabled) }

    /** 本机电池记录开关。 */
    fun setRecordBattery(enabled: Boolean) = update { it.copy(recordBattery = enabled) }

    /** 某台插座是否在记录（默认开启）。 */
    fun isPlugRecording(did: String): Boolean = did !in _settings.value.disabledPlugs

    /** 设置某台插座的记录开关。 */
    fun setPlugRecording(did: String, recording: Boolean) = update { current ->
        val next = if (recording) current.disabledPlugs - did else current.disabledPlugs + did
        current.copy(disabledPlugs = next)
    }

    /** 是否**所有**数据源都被关掉了记录（此时要临时屏蔽极致保活）。 */
    fun allSourcesStopped(): Boolean {
        val s = _settings.value
        return !SignalService.recording.value && !s.recordBattery && s.disabledPlugs.containsAll(PlugManager.devices.value.map { it.did })
    }

    private fun update(persist: Boolean = true, transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        if (next == _settings.value) return
        _settings.value = next
        if (persist) save(next)
    }

    private fun save(next: AppSettings) {
        prefs().edit {
            putBoolean(KEY_DUAL_CELL, next.dualCell)
            putBoolean(KEY_UNIT_MA, next.currentUnitMa)
            putBoolean(KEY_OVERLAY, next.overlayEnabled)
            putFloat(KEY_OVERLAY_X, next.overlayXFraction)
            putFloat(KEY_OVERLAY_Y, next.overlayYFraction)
            putInt(KEY_WINDOW, ChartWindow.entries.minByOrNull {
                kotlin.math.abs(it.millis - next.windowMs)
            }?.minutes ?: ChartWindow.M5.minutes)
            putLong(KEY_WINDOW_MS, next.windowMs)
            putInt(KEY_AUTO_RESTORE, next.autoRestore.minutes)
            putString(KEY_VIEW, next.viewMode.name)
            putStringSet(KEY_METRICS, next.metrics.map { it.name }.toSet())
            putBoolean(KEY_KEEP_ALIVE, next.keepAlive)
            putBoolean(KEY_RECORD, next.recordEnabled)
            next.panelOrders.forEach { (page, order) -> putString(page.key, order.encode()) }
            next.rates.save { key, ms -> putLong(key, ms) }
            putBoolean(KEY_SHOW_DEBUG, next.showDebugPanel)
            putLong(KEY_LIST_INTERVAL, next.listIntervalMs)
            putBoolean(KEY_USER_STOPPED, next.userStopped)
            putString(KEY_MI_ACTIVE, next.miActiveDid)
            putBoolean(KEY_SIGNAL_SELECTED, next.signalSelected)
            putString("home_order", next.homeOrder.joinToString(","))
            putStringSet(KEY_DISABLED_SIGNALS, next.disabledSignals.map { it.toString() }.toSet())
            next.recordSignal?.let { putBoolean(KEY_RECORD_SIGNAL, it) }
            putBoolean(KEY_RECORD_BATTERY, next.recordBattery)
            putStringSet(KEY_DISABLED_PLUGS, next.disabledPlugs)
        }
    }

    private fun read(p: android.content.SharedPreferences): AppSettings {
        val stored = p.getStringSet(KEY_METRICS, null)
            ?.mapNotNull { name -> Metric.entries.firstOrNull { it.name == name } }
            ?.toSet()
            ?.minus(Metric.POWER)   // 功率已改为常驻，不再属于勾选集合
            ?: Metric.Default
        // 旧默认（功率/电压/电流）映射后只剩电压+电流——把电量补上（新特性默认可见）
        val metrics = if (stored == setOf(Metric.VOLTAGE, Metric.CURRENT)) {
            Metric.Default
        } else {
            stored
        }
        // 旧版本只存了预设档（分钟），首次升级时用它当初始值
        val legacyWindowMs = ChartWindow.fromMinutes(
            p.getInt(KEY_WINDOW, ChartWindow.M5.minutes)
        ).millis
        return AppSettings(
            dualCell = p.getBoolean(KEY_DUAL_CELL, false),
            currentUnitMa = p.getBoolean(KEY_UNIT_MA, false),
            overlayEnabled = p.getBoolean(KEY_OVERLAY, false),
            overlayXFraction = p.getFloat(KEY_OVERLAY_X, 0.82f),
            overlayYFraction = p.getFloat(KEY_OVERLAY_Y, 0.16f),
            windowMs = p.getLong(KEY_WINDOW_MS, legacyWindowMs)
                .coerceIn(MIN_WINDOW_MS, MAX_WINDOW_MS),
            autoRestore = AutoRestore.fromMinutes(
                p.getInt(KEY_AUTO_RESTORE, AutoRestore.Default.minutes)
            ),
            viewMode = p.getString(KEY_VIEW, null)
                ?.let { name -> ViewMode.entries.firstOrNull { it.name == name } }
                ?: ViewMode.CHART,
            metrics = metrics,
            keepAlive = p.getBoolean(KEY_KEEP_ALIVE, true),
            recordEnabled = p.getBoolean(KEY_RECORD, true),
            rates = SamplingRates.load(p::getLong),
            panelOrders = PanelPage.entries.associateWith { it.decode(p.getString(it.key, null)) },
            showDebugPanel = p.getBoolean(KEY_SHOW_DEBUG, true),
            userStopped = p.getBoolean(KEY_USER_STOPPED, false),
            miActiveDid = p.getString(KEY_MI_ACTIVE, "") ?: "",
            signalSelected = p.getBoolean(KEY_SIGNAL_SELECTED, false),
            homeOrder = p.getString("home_order", null).orEmpty().split(",").filter { it.isNotBlank() },
            disabledSignals = p.getStringSet(KEY_DISABLED_SIGNALS, null).orEmpty().mapNotNull { it.toIntOrNull() }.toSet(),
            recordSignal = if (p.contains(KEY_RECORD_SIGNAL)) p.getBoolean(KEY_RECORD_SIGNAL, false) else null,
            recordBattery = p.getBoolean(KEY_RECORD_BATTERY, true),
            disabledPlugs = p.getStringSet(KEY_DISABLED_PLUGS, null)?.toSet() ?: emptySet(),
        )
    }
}

internal fun AppSettings.forNewLaunch() = copy(
    signalSelected = true, recordSignal = recordSignal ?: true, userStopped = false
)

internal val signalTabs = (0..3).toSet()

internal fun AppSettings.recordsSignal(tab: Int) =
    recordSignal == true && tab in signalTabs && tab !in disabledSignals

internal fun AppSettings.withSignalRecording(tab: Int, enabled: Boolean): AppSettings {
    require(tab in signalTabs)
    val current = if (recordSignal == true) signalTabs - disabledSignals else emptySet()
    val next = if (enabled) current + tab else current - tab
    return copy(recordSignal = next.isNotEmpty(), disabledSignals = signalTabs - next)
}
