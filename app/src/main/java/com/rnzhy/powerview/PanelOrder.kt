package com.rnzhy.powerview

enum class SignalPanel(val label: String) {
    CHART("信号曲线"), CONNECTION("网络信息"), SPECTRUM("信道场图"), HOTSPOTS("热点列表"),
    SKY("GNSS 天空图"), INFO("网络信息"), NEIGHBORS("邻区列表")
}

enum class PanelPage(val tab: Int, private val rawTitle: String, val defaults: List<SignalPanel>) {
    SIM1(0, "卡 1", listOf(SignalPanel.CHART, SignalPanel.INFO, SignalPanel.NEIGHBORS)),
    SIM2(1, "卡 2", listOf(SignalPanel.CHART, SignalPanel.INFO, SignalPanel.NEIGHBORS)),
    WIFI(2, "Wi-Fi", listOf(SignalPanel.CHART, SignalPanel.CONNECTION, SignalPanel.SPECTRUM, SignalPanel.HOTSPOTS)),
    LOCATION(3, "定位", listOf(SignalPanel.SKY, SignalPanel.CHART, SignalPanel.INFO));

    val title get() = ui(rawTitle)
    val key get() = "panel_order_$name"

    fun titleFor(panel: SignalPanel) = when {
        this == LOCATION && panel == SignalPanel.CHART -> ui("时速曲线")
        (this == SIM1 || this == SIM2) && panel == SignalPanel.INFO -> ui("网络与服务小区")
        else -> ui(panel.label)
    }

    fun decode(raw: String?): PanelOrder {
        val parts = raw.orEmpty().split(',')
        val saved = parts.drop(1).mapNotNull { id -> defaults.find { it.name == id } }
        return PanelOrder(parts.first() != "manual", (saved + defaults).distinct())
    }

    fun visible(order: PanelOrder, connected: Boolean, inspecting: Boolean, speedKmh: Double?): List<SignalPanel> {
        val panels = when {
            !order.automatic -> order.panels
            this == WIFI && !connected ->
                listOf(SignalPanel.SPECTRUM, SignalPanel.HOTSPOTS, SignalPanel.CHART, SignalPanel.CONNECTION)
            this == LOCATION && speedKmh != null && speedKmh.isFinite() && speedKmh >= 10.0 ->
                listOf(SignalPanel.CHART, SignalPanel.SKY, SignalPanel.INFO)
            else -> defaults
        }
        return if (this == WIFI && !connected && !inspecting) panels - SignalPanel.CONNECTION else panels
    }
}

data class PanelOrder(val automatic: Boolean, val panels: List<SignalPanel>) {
    fun encode() = (if (automatic) "auto," else "manual,") + panels.joinToString(",") { it.name }

    fun move(index: Int, delta: Int): PanelOrder {
        if (index !in panels.indices || index + delta !in panels.indices) return this
        val reordered = panels.toMutableList()
        reordered.add(index + delta, reordered.removeAt(index))
        return PanelOrder(false, reordered)
    }
}
