package com.rnzhy.powerview

import android.Manifest.permission.READ_PHONE_STATE
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun Set<Int>.showsPanel(tab: Int) = tab !in 0..1 || tab in this

internal fun Set<Int>.visibleSignalTab(preferred: Int): Int = when {
    showsPanel(preferred) -> preferred
    0 in this -> 0
    1 in this -> 1
    else -> 2
}

// 订阅是否启用与基站注册状态、电话信号强度无关。
internal object SimPanels {
    private val available = MutableStateFlow(setOf(0, 1))
    val slots = available.asStateFlow()

    @Suppress("MissingPermission", "DEPRECATION")
    fun refresh(context: Context) {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
            available.value = emptySet()
            return
        }
        val manager = context.getSystemService(SubscriptionManager::class.java)
        if (context.allowed(READ_PHONE_STATE) && manager != null) {
            val active = runCatching {
                manager.activeSubscriptionInfoList ?: if (manager.activeSubscriptionInfoCount == 0) emptyList() else null
            }.getOrNull()
            if (active != null) {
                available.value = active.map { it.simSlotIndex }.filter { it in 0..1 }.toSet()
                return
            }
        }
        // 系统未返回订阅列表时，只根据明确的卡槽状态更新，未知状态沿用上次结果。
        val phone = context.getSystemService(TelephonyManager::class.java) ?: return
        val count = runCatching { phone.phoneCount }.getOrNull() ?: return
        val last = available.value
        available.value = (0..1).filter { slot ->
            if (count > 0 && slot >= count) return@filter false
            val state = runCatching {
                when {
                    Build.VERSION.SDK_INT >= 26 -> phone.getSimState(slot)
                    count == 1 -> phone.simState
                    else -> null
                }
            }.getOrNull()
            when (state) {
                TelephonyManager.SIM_STATE_ABSENT -> false
                TelephonyManager.SIM_STATE_READY -> true
                else -> slot in last
            }
        }.toSet()
    }

    @Suppress("DEPRECATION", "MissingPermission")
    fun observe(context: Context): () -> Unit {
        refresh(context)
        val manager = context.getSystemService(SubscriptionManager::class.java) ?: return {}
        val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
            override fun onSubscriptionsChanged() = refresh(context)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) manager.addOnSubscriptionsChangedListener(context.mainExecutor, listener)
            else manager.addOnSubscriptionsChangedListener(listener)
        }.getOrElse { return {} }
        return { runCatching { manager.removeOnSubscriptionsChangedListener(listener) } }
    }
}
