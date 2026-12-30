package com.rnzhy.powerview

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 采样前台服务。
 *
 * - 使用 `specialUse` 前台服务类型：Android 15 对 `dataSync` 有 6 小时硬上限，
 *   24 小时记录会被中途掐断；
 * - 采样循环只此一处，UI/悬浮窗都从 [PowerRecorder] 读同一份数据；
 * - 电池广播 + 定时双触发，插拔充电器时立即刷新；
 * - 可选 WakeLock 与心跳闹钟，尽量扛住国产 ROM 的后台清理。
 */
class ChargingPowerService : Service() {

    companion object {
        private val CHANNEL_NAME get() = ui("功率记录")
        const val NOTIFICATION_ID = 1001

        // 两个服务在主线程进入前台，共用通知，保留各自的前台服务类型。
        private var active: ChargingPowerService? = null

        internal fun notificationForSignalStart(): Notification? = active?.run {
            buildNotification(formatPower(PowerState.info.value), signal = Prefs.settings.value.recordsSignal(signalTabIndex()))
        }

        const val ACTION_START = "com.rnzhy.powerview.action.START"
        const val ACTION_STOP = "com.rnzhy.powerview.action.STOP"
        /** 通知栏的悬浮窗开关：切换 overlayEnabled。 */
        const val ACTION_TOGGLE_OVERLAY = "com.rnzhy.powerview.action.TOGGLE_OVERLAY"

        /** 采样间隔由设置决定，默认 1s；放电时放宽到 2 倍以省电。 */
        private const val NOTIFY_UPDATE_MS = 2_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, ChargingPowerService::class.java).apply {
                action = ACTION_START
            }
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ChargingPowerService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var stopSimObserver: (() -> Unit)? = null
    private var loopJob: Job? = null
    private val overlay by lazy { PowerOverlay(this) }
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotify = 0L
    private var lastNotificationText = ""

    private val interactive = MutableStateFlow(false)
    private val overlayVisible = combine(
        Prefs.settings, PowerState.appForeground, PowerState.aodActive, interactive, PowerRecorder.running
    ) { settings, foreground, aod, screenOn, running ->
        running && screenOn && settings.overlayEnabled && !foreground && !aod && canDrawOverlays()
    }.distinctUntilChanged()

    private val previewVisible = PowerState.previewVisible

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON || intent?.action == Intent.ACTION_SCREEN_OFF) {
                interactive.value = intent.action == Intent.ACTION_SCREEN_ON
            } else if (intent?.action == Intent.ACTION_BATTERY_CHANGED && Prefs.settings.value.recordBattery) {
                // 插拔/电量变化时立刻补一次采样，曲线不会等下一个 tick
                scope.launch { sampleOnce() }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        PowerRecorder.init(this)
        // MiAccount 必须初始化：插座云端兜底读值要拿 token，而 tokens() 在
        // 未 init 时会直接抛异常。旧版服务进程（开机自启 / 心跳拉起，从未
        // 打开过界面）因此**云端通道整体不可用**，只有局域网能用；不在家的
        // 场景下就表现为"插座没数据"。
        MiAccount.init(this)
        PlugManager.init(this)
        ensureChannel()
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        interactive.value = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        stopSimObserver = SimPanels.observe(this)
        observeOverlaySetting()
        observeNotificationSource()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // 通知栏「停止」= 一键关闭所有设备的记录 + 临时屏蔽极致保活 + 退出 App。
            stopAllAndExit()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_TOGGLE_OVERLAY) {
            // 服务没在跑（用户停过记录）时通知本来就不存在；万一有个残留的
            // PendingIntent 被点到，不要顺手把服务拉起来——直接结束自己。
            if (!isRunning) {
                stopSelf()
                return START_NOT_STICKY
            }
            // 通知栏里的悬浮窗开关：只改设置，挂/摘由 observeOverlaySetting 的
            // 协程统一处理（它已经在监听 overlayEnabled），这里不重复 addView，
            // 避免在采样线程和主线程各创建一个窗口。
            val enable = !Prefs.settings.value.overlayEnabled
            // 开启前先确认系统授权，否则开了也不会出现悬浮窗（用户只会觉得开关坏了）
            if (enable && !canDrawOverlays()) {
                android.widget.Toast.makeText(
                    this,
                    ui("未授予「显示在其他应用上层」权限，请在 App 内设置里授权"),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            } else {
                Prefs.setOverlayEnabled(enable)
            }
            // 磁贴（如果用户加到控制中心）同步激活/未激活状态
            OverlayTileService.requestUpdate(this)
            // 立刻刷新通知上的按钮文案，不用等下一次采样
            lastNotificationText = ""
            updateNotification(PowerState.info.value)
            return START_STICKY
        }

        isRunning = true
        PowerRecorder.setRunning(true)
        Prefs.setUserStopped(false)
        // 首帧通知也按当前数据源拼（选着插座时不写本机电池的状态）
        startInForeground(buildNotification(formatPower(PowerState.info.value)))
        active = this

        if (loopJob?.isActive != true) {
            loopJob = scope.launch { observeSampling() }
        }

        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 用户从最近任务划掉：多数 ROM 会顺带杀掉进程，这里排一个 1s 后的重启
        if (PowerKeepAlive.shouldBeRunning(this)) {
            PowerKeepAlive.scheduleRestart(this, delayMs = 1_000L)
        }
        PowerRecorder.flush()
        super.onTaskRemoved(rootIntent)
    }

    override fun dump(fd: java.io.FileDescriptor, writer: java.io.PrintWriter, args: Array<out String>) {
        if (args.firstOrNull() == "hf-signal") SignalTrace.dump(args, writer)
        else super.dump(fd, writer, args)
    }

    override fun onDestroy() {
        stopSimObserver?.invoke()
        if (active === this) active = null
        isRunning = false
        PowerRecorder.setRunning(false)
        runCatching { unregisterReceiver(batteryReceiver) }
        loopJob?.cancel()
        previewVisible.value = false
        overlay.detach()
        releaseWakeLock()
        PowerRecorder.flush()
        // 只在"意外死亡"时安排重启；用户主动停止（userStopped）不再拉起
        if (PowerKeepAlive.shouldBeRunning(this)) {
            PowerKeepAlive.scheduleRestart(this, delayMs = 2_000L)
        }
        scope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 采样

    private suspend fun observeSampling() = kotlinx.coroutines.supervisorScope {
        val visible = combine(interactive, PowerState.appForeground, overlayVisible, PowerState.accountOpen) {
                screenOn, foreground, overlay, account ->
            screenOn && ((foreground && !account) || overlay)
        }
        launch {
            visible.distinctUntilChanged().collect {
                previewVisible.value = it
                updateNotification(PowerState.info.value)
            }
        }
        val demand = combine(Prefs.settings, PlugManager.devices, previewVisible) { settings, devices, showing ->
            settings.powerDemand(devices.map { it.did }, showing)
        }.distinctUntilChanged()
        launch {
            demand.map { it.battery }.distinctUntilChanged().collectLatest { enabled ->
                if (enabled) samplingLoop()
            }
        }
        launch {
            combine(Prefs.settings, PlugManager.devices) { settings, devices ->
                devices.filter { it.did !in settings.disabledPlugs }
            }.distinctUntilChanged().collectLatest { PlugManager.sampleDevices(it, recording = true) }
        }
        launch {
            combine(demand, PlugManager.devices) { plan, devices ->
                devices.filter { it.did == plan.previewDid }
            }.distinctUntilChanged().collectLatest { PlugManager.sampleDevices(it, recording = false) }
        }
        launch(Dispatchers.Main.immediate) {
            combine(Prefs.settings, PlugManager.devices, SignalService.recording) { _, _, _ ->
                PowerKeepAlive.shouldBeRunning(this@ChargingPowerService)
            }.distinctUntilChanged().collect { enabled ->
                if (enabled) acquireWakeLockIfNeeded() else releaseWakeLock()
                syncKeepAliveAfterToggle(this@ChargingPowerService)
            }
        }
    }

    private suspend fun samplingLoop() {
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val start = SystemClock.elapsedRealtime()
            sampleOnce()
            // 固定用设置里的间隔（默认 1 秒）。不再按充电/放电区别对待，
            // 否则放电时实际间隔会翻倍，和设置里显示的数值对不上。
            delay((Prefs.settings.value.rates.battery.intervalMs - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(1L))
        }
    }

    private fun sampleOnce(): PowerInfo? {
        val info = BatteryPowerReader.readPowerInfo(this)
        PowerState.update(info)
        if (info == null) return null
        // 本机电池的记录开关：关掉只停落盘，实时数字/悬浮窗照常刷新
        if (Prefs.settings.value.recordBattery) {
            PowerRecorder.add(info)
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotify >= NOTIFY_UPDATE_MS) {
            lastNotify = now
            updateNotification(info)
        }
        return info
    }

    private fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(this)

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay.onConfigurationChanged()
    }

    // 一个主线程收集器独占挂载与摘除。只在窗口可见时订阅读数，切到前台立即取消。
    private fun observeOverlaySetting() {
        scope.launch(Dispatchers.Main.immediate) {
            overlayVisible.collectLatest { visible ->
                if (!visible) return@collectLatest
                try {
                    // 即使采集完全停止，也要让过期的浮窗读数自动失效。
                    val clock = flow {
                        while (true) {
                            emit(Unit)
                            delay(1000L)
                        }
                    }
                    combine(Prefs.settings, PowerState.info, PlugManager.live, SignalService.latest, clock) { settings, info, plugs, frame, _ ->
                        if (settings.signalSelected) {
                            val reading = signalOverlayReading(frame)
                            val signal = reading.copy(unit = signalOverlayUnit(
                                reading.unit, SignalService.isRecording(signalTabIndex()), SignalService.errorFor(signalTabIndex())
                            ))
                            OverlayReading(signal.number, charging = false, plug = false, signal = signal)
                        } else {
                            val source = powerHeadlineKey(settings.miActiveDid)
                            overlayReading(settings, info, plugs, headlinePreferences().getString(source, null))
                        }
                    }
                        .flowOn(Dispatchers.IO)
                        .collect { reading -> overlay.render(reading) }
                } finally {
                    overlay.detach()
                }
            }
        }
    }

    // ---------------------------------------------------------------- 通知

    /**
     * 通知正文跟随「当前数据源」刷新。
     *
     * 采样循环里那次 updateNotification 带的是本机电池数据；选了插座时正文要写
     * 插座名 + 已通电/已断电 + 插座功率，而这些值来自 PlugManager（由插座采样
     * 循环更新，与本服务的采样循环无关）。所以额外观察设置里的 activeDid 和
     * 插座 live 快照，任何一边变化都重算一次正文（文案相同则不会真的 notify）。
     */
    private fun observeNotificationSource() {
        scope.launch {
            AppLanguage.english.collect {
                ensureChannel()
                updateNotification(PowerState.info.value)
            }
        }
        // 停录后悬浮窗继续读实时值，但不写文件，也不请求定位坐标。
        scope.launch {
            combine(Prefs.settings, overlayVisible, SignalService.recording) { s, overlay, recording ->
                s.signalSelected && overlay && !recording
            }.distinctUntilChanged().collectLatest { preview ->
                if (preview) signalFrames(false, allowSpeed = false).collect { }
            }
        }
        scope.launch {
            SignalService.starts.collect { updateNotification(PowerState.info.value) }
        }
        scope.launch {
            SignalService.latest.collectLatest {
                if (Prefs.settings.value.signalSelected) {
                    updateNotification(PowerState.info.value)
                }
            }
        }
        scope.launch {
            // 三路都只是"触发器"：设备切换、插座读数更新、设备清单刷新，
            // 任一变化就按当前状态重算正文（updateNotification 内部去重）。
            kotlinx.coroutines.flow.combine(
                Prefs.settings,
                PlugManager.live,
                PlugManager.devices,
            ) { _, _, _ -> Unit }
                .collectLatest { updateNotification(PowerState.info.value) }
        }
    }

    private fun startInForeground(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    // 保留升级用户已配置的通知权限和静音设置。
    private val powerChannelId by lazy {
        val legacy = packageName.substringAfterLast('.') + "_foreground"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            getSystemService(NotificationManager::class.java).getNotificationChannel(legacy) != null
        ) legacy else "hertzflow_foreground"
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            powerChannelId,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = ui("持续记录充电功率曲线")
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    @Synchronized
    private fun updateNotification(info: PowerInfo?) {
        if (!isRunning || Prefs.settings.value.userStopped) return
        val signal = SignalService.isRecording(signalTabIndex())
        val text = formatPower(info)
        // 悬浮窗按钮的文案随开关状态变化，也要算进"是否需要重发"的判断里，
        // 否则从 App 里开关悬浮窗后，通知上的按钮会一直停在旧文案。
        val key = "${selectedRecording()}|$inEnglish|$text|${Prefs.settings.value.signalSelected}|${Prefs.settings.value.overlayEnabled}|$signal|${SignalService.coordinates}"
        if (key == lastNotificationText) return
        lastNotificationText = key
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(text, signal))
    }

    private fun buildNotification(contentText: String, signal: Boolean = SignalService.isRecording(signalTabIndex())): Notification {
        val title = if (!Prefs.settings.value.signalSelected && !selectedRecording()) ui("功率预览")
            else notificationTitle(Prefs.settings.value.signalSelected, signal, SignalService.coordinates)
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val overlayPi = PendingIntent.getService(
            this,
            2,
            Intent(this, ChargingPowerService::class.java).apply { action = ACTION_TOGGLE_OVERLAY },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // 动作文案写"点了会怎样"，比只写"悬浮窗"更好判断当前状态
        val overlayLabel = if (Prefs.settings.value.overlayEnabled) ui("隐藏悬浮窗") else ui("开启悬浮窗")

        return NotificationCompat.Builder(this, powerChannelId)
            .setSmallIcon(R.drawable.ic_stat_power)
            .setContentTitle(title)
            .setContentText(contentText)
            .setContentIntent(contentPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, overlayLabel, overlayPi)
            .addAction(0, ui("关闭"), MainActivity.closeRequest(this))
            .build()
    }

    private fun selectedRecording(): Boolean {
        val settings = Prefs.settings.value
        if (settings.signalSelected) return SignalService.isRecording(signalTabIndex())
        return if (PlugManager.devices.value.any { it.did == settings.miActiveDid }) {
            Prefs.isPlugRecording(settings.miActiveDid)
        } else settings.recordBattery
    }

    /**
     * 通知栏正文：`设备 + 状态 + 功率`，跟随当前选择的数据源。
     *
     * 例：`本机电池 有线充电 33W`、`热水器 已通电 2003W`。
     *
     * 功率取值有**三级回退**（v2.3.6）：
     * 1. 实时快照 `PlugManager.live`（LAN / 云端刚读到的值）；
     * 2. 该设备记录里最后一条 `lastSample()`；
     * 3. 都没有才写 `--W`。
     *
     * 旧版只用了第 1 级，而首页大数字和悬浮窗早就有第 2 级兜底，于是
     * 「插座离线 / 冷启动首帧还没采到 / spec 拉取失败」时只有通知栏变成
     * `--W`，其它界面照常有数——用户看到的就是"选插座没功率，只有本机电池有"。
     * 通知栏是唯一没有其它界面可参照的地方，兜底必须和它们对齐。
     */
    private fun formatPower(info: PowerInfo?): String {
        if (!previewVisible.value && !selectedRecording()) return ui("预览已暂停")
        if (Prefs.settings.value.signalSelected) {
            val reading = currentSignalReading()
            return reading.notificationText(SignalService.isRecording(signalTabIndex()), SignalService.errorFor(signalTabIndex()))
        }
        val did = Prefs.settings.value.miActiveDid
        val device = if (did.isNotEmpty()) {
            PlugManager.devices.value.firstOrNull { it.did == did }
        } else {
            null
        }
        if (device != null) {
            val live = PlugManager.live.value[device.did]
            val name = device.name.ifEmpty { device.model }.ifEmpty { ui("插座") }
            val livePower = live?.reading?.displayPowerW()
            // 只在实时快照不够用时才碰盘：lastSample() 虽只读 32 字节，但它和
            // 采样线程抢同一把存储锁，通知每 2 秒刷新一次，能省就省。
            val last = if (Prefs.isPlugRecording(did) && (livePower == null || live.switchOn == null)) {
                PlugManager.recorder(device.did).lastSample()
            } else {
                null
            }
            // 开关状态优先用实时快照；读不到时用落盘记录里的 charging 位
            // （插座记录里 charging 就是"开关接通"），避免正文只剩设备名
            val switchOn = live?.switchOn ?: last?.charging
            val state = when (switchOn) {
                true -> ui("已通电")
                false -> ui("已断电")
                null -> ""
            }
            val power = livePower ?: last?.rawPowerW?.takeUnless { it.isNaN() }
            return formatPowerLine(name, state, power)
        }
        // 本机电池（也覆盖"选中的插座已从清单消失"的回退情况）
        val state = info?.label.orEmpty()
        // 兜底用记录里最后一条，但记录存的是**原始**功率，要乘上当前的双电芯 /
        // mA 换算系数才和 PowerInfo.powerW 同口径
        val power = info?.powerW?.toFloat()
            ?: PowerRecorder.latest.value?.powerW(DisplayScale.of(Prefs.settings.value))
        return formatPowerLine(ui("电池"), state, power)
    }

    // ---------------------------------------------------------------- 保活

    private fun acquireWakeLockIfNeeded() {
        if (!Prefs.settings.value.keepAlive) return
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "HertzFlow:sampling",
        ).apply {
            setReferenceCounted(false)
            runCatching { acquire(24L * 60 * 60 * 1000) }
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun stopEverything() {
        isRunning = false
        PowerRecorder.setRunning(false)
        Prefs.setUserStopped(true)
        loopJob?.cancel()
        loopJob = null
        overlay.detach()
        releaseWakeLock()
        PowerKeepAlive.cancelAll(this)
        PowerRecorder.flush()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * 通知栏「停止」的完整动作：一键关闭所有设备的记录 + 临时屏蔽保活 + **退出 App**。
     *
     * 退出用 `removeTask` 把任务从最近任务里摘掉（用户要求"退出app"）；
     * 只停止本次服务，各数据源的记录偏好保持不变。
     */
    private fun stopAllAndExit() {
        Prefs.setUserStopped(true)
        stopService(Intent(this, SignalService::class.java))
        stopEverything()
        // 关掉界面：如果 App 正在前台，把任务栈移除；不在前台时这步是无害的
        runCatching {
            val am = getSystemService(android.app.ActivityManager::class.java)
            am?.appTasks?.forEach { task ->
                if (task.taskInfo.baseIntent.component?.packageName == packageName) {
                    task.finishAndRemoveTask()
                }
            }
        }
    }
}


internal fun notificationTitle(signalSelected: Boolean, recordingSignal: Boolean, coordinates: Boolean) = when {
    !signalSelected -> ui("功率记录中")
    !recordingSignal -> ui("信号预览")
    coordinates -> ui("信号记录中（含定位）")
    else -> ui("信号记录中")
}

internal data class PowerDemand(val battery: Boolean, val previewDid: String?)

internal fun AppSettings.powerDemand(devices: List<String>, visible: Boolean): PowerDemand {
    val preview = visible && !signalSelected
    val selected = miActiveDid.takeIf { it in devices }
    return PowerDemand(
        battery = recordBattery || (preview && selected == null),
        previewDid = selected?.takeIf { preview && it in disabledPlugs },
    )
}
