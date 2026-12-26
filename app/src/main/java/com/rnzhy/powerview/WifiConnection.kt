@file:Suppress("DEPRECATION", "MissingPermission")

package com.rnzhy.powerview

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities.*
import android.net.wifi.ScanResult
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build.VERSION.SDK_INT
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

// 本机地址、DNS 及公网查询结果只在前台显示，不随信号采样写入日志。
internal data class WifiConnection(
    val connected: Boolean = false,
    val state: String = "未连接 Wi-Fi",
    val radio: Radio? = null,
    val mac: String? = null,
    val ipv4: String? = null,
    val ipv6: String? = null,
    val gateway: String? = null,
    val gateway6: String? = null,
    val dns: String? = null,
    val privateDns: String? = null,
    val dhcp: String? = null,
    val iface: String? = null,
    val protocol: String? = null,
    val security: String? = null,
    val network: Network? = null,
    val isDefault: Boolean = false,
)

internal fun wifiProtocol(standard: Int, mhz: Int): String? = when (standard) {
    ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4 · 802.11n"
    ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5 · 802.11ac"
    ScanResult.WIFI_STANDARD_11AX -> if (mhz >= 5935) "Wi-Fi 6E · 802.11ax" else "Wi-Fi 6 · 802.11ax"
    ScanResult.WIFI_STANDARD_11BE -> "Wi-Fi 7 · 802.11be"
    ScanResult.WIFI_STANDARD_LEGACY -> "802.11a/b/g"
    else -> null
}

internal fun wifiSecurity(type: Int): String? = when (type) {
    WifiInfo.SECURITY_TYPE_OPEN -> "开放"
    WifiInfo.SECURITY_TYPE_WEP -> "WEP"
    WifiInfo.SECURITY_TYPE_PSK -> "WPA/WPA2-PSK"
    WifiInfo.SECURITY_TYPE_SAE -> "WPA3-SAE"
    WifiInfo.SECURITY_TYPE_OWE -> "OWE"
    WifiInfo.SECURITY_TYPE_EAP -> "企业 EAP"
    WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE -> "WPA3 企业"
    WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> "WPA3 企业 192 位"
    WifiInfo.SECURITY_TYPE_WAPI_PSK -> "WAPI-PSK"
    WifiInfo.SECURITY_TYPE_WAPI_CERT -> "WAPI-CERT"
    WifiInfo.SECURITY_TYPE_PASSPOINT_R1_R2 -> "Passpoint R1/R2"
    WifiInfo.SECURITY_TYPE_PASSPOINT_R3 -> "Passpoint R3"
    else -> null
}

private fun Context.readWifiConnection(): WifiConnection {
    val wifi = getSystemService(WifiManager::class.java)
    if (wifi?.isWifiEnabled != true) return WifiConnection(state = "Wi-Fi 已关闭")
    val cm = getSystemService(ConnectivityManager::class.java) ?: return WifiConnection()
    val info = runCatching { wifi.connectionInfo }.getOrNull()
    val active = cm.activeNetwork
    // VPN 或移动数据可能是默认出口。网关与 DNS 始终从实际 Wi-Fi 接口读取。
    val pair = (listOfNotNull(active) + cm.allNetworks).distinct().firstNotNullOfOrNull { n ->
        val c = cm.getNetworkCapabilities(n)
        if (c != null && c.hasTransport(TRANSPORT_WIFI) && !c.hasTransport(TRANSPORT_VPN)) n to c else null
    }
    if (pair == null && info?.supplicantState != SupplicantState.COMPLETED) return WifiConnection()
    val network = pair?.first
    val caps = pair?.second
    val link = network?.let { cm.getLinkProperties(it) }
    val addresses = link?.linkAddresses.orEmpty()
    val routes = link?.routes.orEmpty().filter { it.isDefaultRoute }.mapNotNull { it.gateway }
    val state = when {
        caps?.hasCapability(NET_CAPABILITY_CAPTIVE_PORTAL) == true -> "需网页登录"
        caps?.hasCapability(NET_CAPABILITY_VALIDATED) == true -> "互联网已验证"
        else -> "互联网未验证"
    }
    val mac = info?.bssid?.takeUnless { it == "02:00:00:00:00:00" }
    return WifiConnection(
        connected = true, state = state, radio = info?.asRadio(), mac = mac,
        ipv4 = addresses.firstOrNull { it.address is Inet4Address }?.let { "${it.address.hostAddress}/${it.prefixLength}" },
        ipv6 = addresses.filter { it.address is Inet6Address }.joinToString("\n") {
            "${it.address.hostAddress?.substringBefore('%')}/${it.prefixLength}"
        }.ifEmpty { null },
        gateway = routes.filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress,
        gateway6 = routes.filterIsInstance<Inet6Address>().firstOrNull()?.hostAddress?.substringBefore('%'),
        dns = link?.dnsServers?.mapNotNull { it.hostAddress?.substringBefore('%') }?.joinToString("  ·  ")?.ifEmpty { null },
        privateDns = if (SDK_INT >= 28 && link?.isPrivateDnsActive == true) link.privateDnsServerName ?: "已启用" else null,
        dhcp = if (SDK_INT >= 30) link?.dhcpServerAddress?.hostAddress else null,
        iface = link?.interfaceName?.let { if (link.mtu > 0) "$it  ·  MTU ${link.mtu}" else it },
        protocol = if (SDK_INT >= 30 && info != null) wifiProtocol(info.wifiStandard, info.frequency) else null,
        security = if (SDK_INT >= 31 && info != null) wifiSecurity(info.currentSecurityType) else null,
        network = network, isDefault = network != null && network == active,
    )
}

@Composable
internal fun rememberWifiConnection(): WifiConnection? {
    val ctx = LocalContext.current
    var connection by remember { mutableStateOf<WifiConnection?>(null) }
    LaunchedEffect(ctx) {
        (ctx as ComponentActivity).lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                connection = withContext(Dispatchers.IO) {
                    try { ctx.readWifiConnection() } catch (_: RuntimeException) {
                        WifiConnection(state = "无法读取连接状态")
                    }
                }
                delay(1000)
            }
        }
    }
    return connection
}

// 仅由明确的点按触发，不传 SSID、BSSID、本机地址或扫描结果。
internal suspend fun Context.queryWifiIsp(target: Network): String = withContext(Dispatchers.IO) {
    val cm = requireNotNull(getSystemService(ConnectivityManager::class.java))
    check(cm.activeNetwork == target)
    val http = URL("https://ipinfo.io/json").openConnection() as HttpsURLConnection
    try {
        http.connectTimeout = 4500
        http.readTimeout = 4500
        http.instanceFollowRedirects = false
        http.useCaches = false
        check(http.responseCode == 200)
        val data = http.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        check(cm.activeNetwork == target)
        val country = data.optString("country").takeIf { it.length == 2 }?.let {
            Locale("", it).getDisplayCountry(Locale.SIMPLIFIED_CHINESE)
        }
        listOfNotNull(data.getString("ip"), country, data.optString("org").ifBlank { null }).joinToString(" · ")
    } finally {
        http.disconnect()
    }
}
