package com.rnzhy.powerview

// 只保留比前后两个定时样本都弱的瞬时低谷，不能跨制式比较，也不改写原始时间。
internal class SignalDips {
    private var previous: SignalFrame? = null
    private val minima = arrayOfNulls<SignalFrame>(2)

    private fun SignalFrame.power(slot: Int): Pair<String, Double>? {
        val values = radios.getOrNull(slot)?.values ?: return null
        val key = primarySignalMetric(slot, values) ?: return null
        return key to values.getValue(key)
    }

    fun observe(frame: SignalFrame) {
        val start = previous ?: return
        if (frame.time <= start.time) return
        for (slot in minima.indices) {
            val base = start.power(slot) ?: continue
            val current = frame.power(slot) ?: continue
            val lowest = minima[slot]?.power(slot) ?: base
            if (current.first == base.first && current.second < lowest.second) minima[slot] = frame
        }
    }

    fun finish(frame: SignalFrame): List<SignalFrame> {
        val result = minima.mapIndexedNotNull { slot, low ->
            val value = low?.power(slot) ?: return@mapIndexedNotNull null
            val end = frame.power(slot) ?: return@mapIndexedNotNull null
            low.takeIf { it.time < frame.time && value.first == end.first && value.second < end.second }
        }.distinctBy { it.time }.sortedBy { it.time }
        minima.fill(null)
        previous = frame
        return result
    }
}
