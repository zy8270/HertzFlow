package com.rnzhy.powerview

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.rnzhy.powerview.ui.theme.CodeColors
import kotlinx.coroutines.launch

/**
 * 小米账号 / 插座管理页。
 *
 * 三步状态机：未登录（登录按钮）→ WebView 授权 → 已登录（设备管理）。
 * 设备管理里可刷新设备、开/关插座、切换「当前曲线」的插座。
 */
@Composable
fun MiAccountScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    androidx.compose.runtime.DisposableEffect(Unit) {
        PowerState.accountOpen.value = true
        onDispose { PowerState.accountOpen.value = false }
    }
    var step by remember { mutableStateOf(if (MiAccount.loggedIn()) Step.MANAGE else Step.LOGGED_OUT) }
    var webUrl by remember { mutableStateOf("") }

    var refreshing by remember { mutableStateOf(false) }
    var refreshMessage by remember { mutableStateOf("") }
    var showLogoutConfirm by remember { mutableStateOf(false) }

    val devices by PlugManager.devices.collectAsState()
    val liveMap by PlugManager.live.collectAsState()
    val switchBusy by PlugManager.switchBusy.collectAsState()

    val settings by Prefs.settings.collectAsState()
    var more by remember { mutableStateOf(false) }
    var detailId by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        if (refreshing) return
        refreshing = true
        refreshMessage = ""
        scope.launch {
            try {
                when (PlugManager.refreshDevices()) {
                    null -> refreshMessage = ui("拉取失败：登录可能已过期，请重新登录")
                    0 -> refreshMessage = ui("账号下没有找到带功率计量的插座")
                    else -> PlugManager.refreshSwitches(PlugManager.devices.value)
                }
            } catch (_: java.io.IOException) {
                refreshMessage = ui("刷新失败，请检查网络后重试")
            } catch (_: org.json.JSONException) {
                refreshMessage = ui("刷新失败，请检查网络后重试")
            } finally {
                refreshing = false
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(step) {
        if (step == Step.MANAGE) {
            if (devices.isEmpty() || devices.any { it.room == null }) refresh()
            else PlugManager.refreshSwitches(devices)
        }
    }

    // WebView 授权期间用返回键退出授权流程
    BackHandler(enabled = step == Step.WEB) { step = Step.LOGGED_OUT }

    Column(
        Modifier
            .fillMaxSize()
            .background(CodeColors.Background)
            // 空白区域也拦截命中，防止下层设置按钮或设备菜单接到触摸。
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .statusBarsPadding(),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (step == Step.MANAGE) {
                Row(Modifier.clip(RoundedCornerShape(7.dp)).clickable(onClick = onClose)
                    .height(44.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, tint = CodeColors.PowerLine)
                    Text(ui("返回"), color = CodeColors.PowerLine, fontSize = 15.sp)
                }
                Spacer(Modifier.weight(1f))
                Box {
                    IconButton(onClick = { more = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.MoreVert, ui("更多操作"), tint = CodeColors.Text, modifier = Modifier.size(20.dp))
                    }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }, containerColor = CodeColors.PanelAlt) {
                        DropdownMenuItem(text = { Text(ui("退出登录"), color = CodeColors.PowerLineDischargeBright) },
                            enabled = !refreshing, onClick = { more = false; showLogoutConfirm = true })
                    }
                }
            } else {
                BackChevronButton(onClick = onClose, modifier = Modifier.size(40.dp))
                Text(ui("小米账号"), color = CodeColors.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        when (step) {
            Step.LOGGED_OUT -> {
                Column(
                    Modifier
                        .fillMaxSize()
                        .enterPanel()
                        .navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                ) {
                    Text(
                        text = ui("登录后自动发现支持功率计量的米家插座。"),
                        color = CodeColors.TextDim,
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            webUrl = MiAccount.buildAuthUrl()
                            step = Step.WEB
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CodeColors.Accent,
                            contentColor = androidx.compose.ui.graphics.Color.White,
                        ),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text(ui("登录小米账号"), fontSize = 14.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = ui("授权基于小米官方 Home Assistant 开放接口，") +
                            ui("密码只提交给小米账号中心，本应用不保存。"),
                        color = CodeColors.Comment,
                        fontSize = 10.sp,
                        lineHeight = 15.sp,
                    )
                }
            }

            Step.WEB -> {
                var exchanged by remember { mutableStateOf(false) }
                var webError by remember { mutableStateOf<String?>(null) }

                // 授权 code 统一入口：WebView 拦截 / 手动粘贴都走这里。
                // 失败时复位 exchanged，允许换新 code 重试。
                fun handleCode(code: String) {
                    if (exchanged) return
                    exchanged = true
                    scope.launch {
                        val ok = MiAccount.exchangeCode(code)
                        if (ok) {
                            step = Step.MANAGE
                            Toast.makeText(context, ui("登录成功"), Toast.LENGTH_SHORT).show()
                        } else {
                            exchanged = false
                            Toast.makeText(context, ui("换取令牌失败，请重新登录再试"), Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                Column(Modifier.fillMaxSize().enterPanel()) {
                    // ---------------- 浏览器兜底行 ----------------
                    // 内置 WebView 在个别机型/页面上渲染不出来，给一条
                    // 「复制链接 → 系统浏览器登录 → 粘贴跳转地址」的完整退路
                    // （与 Home Assistant 官方集成的登录方式一致）
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = ui("页面异常？"),
                            color = CodeColors.TextDim,
                            fontSize = 10.5.sp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = ui("复制登录链接"),
                            color = CodeColors.Constant,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                            as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("url", webUrl))
                                        Toast.makeText(
                                            context,
                                            ui("已复制登录链接，可在系统浏览器打开并登录"),
                                            Toast.LENGTH_LONG,
                                        ).show()
                                    },
                                )
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = ui("粘贴跳转地址登录"),
                            color = CodeColors.Constant,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                            as ClipboardManager
                                        val text = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                                        val code = MiAccount.codeFromRedirect(text)
                                        if (code == null) {
                                            Toast.makeText(
                                                context,
                                                ui("剪贴板里没有 code=。请先在浏览器完成登录，登录后浏览器会跳到一个打不开的 homeassistant.local 地址，复制它的完整网址再回来粘贴"),
                                                Toast.LENGTH_LONG,
                                            ).show()
                                        } else {
                                            handleCode(code)
                                        }
                                    },
                                )
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                    webError?.let {
                        Text(
                            text = (if (inEnglish) "Failed to load: $it" else "加载失败：$it"),
                            color = CodeColors.Discharging,
                            fontSize = 10.5.sp,
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                    }

                    MiOAuthWebView(
                        url = webUrl,
                        modifier = Modifier.weight(1f),
                        onLoadError = { webError = it },
                        onRedirectCode = ::handleCode,
                    )
                }
            }

            Step.MANAGE -> {
                LazyColumn(Modifier.fillMaxSize().enterPanel().navigationBarsPadding().padding(horizontal = 14.dp)) {
                    item {
                        Row(Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(ui("米家设备") + " · " + devices.size, Modifier.weight(1f),
                                fontSize = deviceTitleSize,
                                fontWeight = FontWeight.SemiBold, color = androidx.compose.ui.graphics.Color.White)
                            TextButton(onClick = ::refresh, enabled = !refreshing) {
                                if (refreshing) {
                                    CircularProgressIndicator(Modifier.size(14.dp), color = CodeColors.PowerLine,
                                        strokeWidth = 1.5.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(ui("刷新"), color = CodeColors.PowerLine, fontSize = 15.sp)
                            }
                        }
                    }
                    if (refreshMessage.isNotEmpty()) item {
                        Text(refreshMessage, Modifier.padding(vertical = 8.dp), color = CodeColors.TextDim, fontSize = 12.sp)
                    }
                    itemsIndexed(devices, key = { _, device -> device.did }) { index, device ->
                        if (index > 0) HorizontalDivider(color = CodeColors.Border, thickness = .5.dp)
                        val top = if (index == 0) deviceCorner else 0.dp
                        val bottom = if (index == devices.lastIndex) deviceCorner else 0.dp
                        PlugDeviceRow(
                            modifier = Modifier.clip(RoundedCornerShape(top, top, bottom, bottom)),
                            device = device, live = liveMap[device.did],
                            recording = device.did !in settings.disabledPlugs,
                            isActive = !settings.signalSelected && settings.miActiveDid == device.did,
                            switching = device.did in switchBusy,
                            onSelect = { Prefs.setMiActiveDid(device.did); onClose() },
                            onDetails = { detailId = device.did },
                            onSwitch = { on ->
                                scope.launch {
                                    if (!PlugManager.setSwitch(device.did, on)) {
                                        Toast.makeText(context, ui("开关指令失败"), Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                        )
                    }
                    if (devices.isNotEmpty()) item { PlugInstructions() }
                }
            }
        }
    }

    devices.firstOrNull { it.did == detailId }?.let { device ->
        val live = liveMap[device.did]
        val details = listOfNotNull(
            device.model.takeIf { it.isNotBlank() && it != device.name },
            live?.let { ui(it.transport) + if (it.rttMs > 0) " · " + it.rttMs + " ms" else "" },
            live?.error?.let(::ui),
        )
        AlertDialog(onDismissRequest = { detailId = null }, containerColor = CodeColors.PanelAlt,
            title = { Text(device.name.ifBlank { ui("插座") }) },
            text = { Text(details.joinToString("\n")) },
            confirmButton = { TextButton(onClick = { detailId = null }) { Text(ui("完成")) } })
    }

    if (showLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirm = false },
            containerColor = CodeColors.PanelAlt,
            title = { Text(ui("退出登录？")) },
            text = { Text(ui("将清除本地保存的账号令牌与设备清单，已记录的插座曲线保留。")) },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutConfirm = false
                    PlugManager.clearDevices()
                    MiAccount.logout()
                    step = Step.LOGGED_OUT
                    refreshMessage = ""
                }) { Text(ui("退出"), color = CodeColors.Discharging) }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutConfirm = false }) { Text(ui("取消")) }
            },
        )
    }
}

private enum class Step { LOGGED_OUT, WEB, MANAGE }

// ------------------------------------------------------------------ 设备行

private val deviceTitleSize = 17.sp
private val deviceCorner = 10.dp

@Composable
private fun PlugInstructions() {
    Text(
        ui("点设备名打开面板，长按查看详情。右侧电源键控制通断电，停录后打开或刷新列表时更新开关状态。"),
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp)
            .background(CodeColors.Panel, RoundedCornerShape(deviceCorner))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        color = CodeColors.TextDim, fontSize = 12.sp, lineHeight = 18.sp,
    )
}

internal fun plugRowReading(live: PlugLive?, recording: Boolean): String? {
    if (!recording) return null
    if (live == null || live.transport == "离线") return "—"
    val watts = live.reading?.displayPowerW()?.takeIf { it.isFinite() } ?: return "—"
    return String.format(java.util.Locale.US, "%.1f W", watts)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlugDeviceRow(
    modifier: Modifier,
    device: MiDevice, live: PlugLive?, recording: Boolean, isActive: Boolean, switching: Boolean,
    onSelect: () -> Unit, onDetails: () -> Unit, onSwitch: (Boolean) -> Unit,
) {
    val tint = when (live?.transport) {
        "LAN" -> CodeColors.Charging
        "云端" -> CodeColors.PowerLine
        "离线" -> CodeColors.PowerLineDischargeBright
        else -> CodeColors.TextDim
    }
    Row(modifier.fillMaxWidth().background(if (isActive) CodeColors.PowerLine.copy(alpha = .09f) else CodeColors.Panel),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp)
            .semantics { selected = isActive }
            .combinedClickable(onClickLabel = ui("选为曲线"), onClick = onSelect,
                onLongClickLabel = ui("详情"), onLongClick = onDetails)
            .padding(start = 10.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 9.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(device.name.ifBlank { device.model.ifBlank { ui("插座") } },
                        modifier = Modifier.weight(1f, fill = false),
                        color = if (isActive) CodeColors.PowerLine else CodeColors.Text,
                        fontSize = deviceTitleSize, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(6.dp))
                    SmallTag(ui(if (live?.transport == "LAN") "局域网" else live?.transport ?: "连接中"), tint)
                }
                if (!device.room.isNullOrBlank()) {
                    Text(device.room, Modifier.padding(top = 2.dp), color = CodeColors.TextDim,
                        fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            plugRowReading(live, recording)?.let { reading ->
                Text(reading, modifier = Modifier.padding(start = 8.dp).widthIn(min = 66.dp),
                    color = CodeColors.Text, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            PlugSwitchButton(on = live?.switchOn, switching = switching, onToggle = onSwitch, buttonSize = 34.dp)
        }
    }
}

// ------------------------------------------------------------------ OAuth WebView

/**
 * 授权 WebView：拦截 redirect_uri 上的 ?code= 交给上层。
 *
 * 登录页容易踩的坑一次配齐：
 * - 默认 WebView UA 带 `; wv)` 标记，部分登录页会降级/拒绝渲染，换成普通 Chrome UA；
 * - 深色 App 主题会触发系统 Force Dark 把白底登录页反色成一片黑，API 29+ 显式关闭；
 * - 登录页有跨域/混合内容资源，放行避免整页加载不出来；
 * - 必须挂 WebChromeClient，部分现代页面缺它不渲染；
 * - 第三方 Cookie 打开（账号体系会跳多个域名）。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun MiOAuthWebView(
    url: String,
    modifier: Modifier = Modifier,
    onLoadError: (String) -> Unit = {},
    onRedirectCode: (String) -> Unit = {},
) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val main = WebView(ctx)
            main.apply {
                // TODO(诊断临时)：远程调试登录页，定位黑屏后移除
                WebView.setWebContentsDebuggingEnabled(true)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                settings.javaScriptCanOpenWindowsAutomatically = true
                settings.userAgentString =
                    "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}; ${Build.MODEL})" +
                    " AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    isForceDarkAllowed = false
                }
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                setBackgroundColor(Color.WHITE)

                // 登录页（扫码登录等）会 window.open 弹新窗口：WebView 默认不支持
                // 多窗口，页面会卡死/黑屏。必须打开支持，并把弹窗 URL 塞回主 WebView。
                settings.setSupportMultipleWindows(true)
                webChromeClient = object : WebChromeClient() {
                    override fun onCreateWindow(
                        view: WebView?,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: android.os.Message?,
                    ): Boolean {
                        if (resultMsg == null) return false
                        val popup = WebView(view?.context ?: ctx)
                        popup.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                v: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val target = request?.url?.toString() ?: return false
                                main.loadUrl(target)   // 弹窗内容回到主 WebView 打开
                                return true
                            }
                        }
                        (resultMsg.obj as? WebView.WebViewTransport)?.webView = popup
                        resultMsg.sendToTarget()
                        return true
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val target = request?.url?.toString() ?: return false
                        if (MiAccount.isRedirectUrl(target)) {
                            MiAccount.codeFromRedirect(target)?.let(onRedirectCode)
                            return true
                        }
                        return false
                    }

                    // ----------------------------------------------------------------
                    // 视口修复：部分机型/WebView 上布局视口高度会被引擎算成 0
                    // （100vh、height:100% 全部塌缩成 0px，登录页整页黑屏，
                    // 而 window.innerHeight 与 fixed 定位正常——已在模拟器与真机
                    // 上通过 DevTools 确认）。小米登录页的 html/body/#root 全是
                    // 百分比高度链，一塌全塌。
                    // 对策：注入一张 !important 的像素高度样式表（html 用
                    // innerHeight 显式定高，body/#root 恢复 100% 链），并在页面
                    // 生命周期的多个时机反复执行 + 监听 resize（旋转/软键盘）。
                    // ----------------------------------------------------------------
                    private fun viewportFixJs(): String = """
                        (function(){
                          var apply = function(){
                            var h = window.innerHeight;
                            if (!h || h < 100) return;
                            var st = document.getElementById('pv_viewport_fix');
                            if (!st) {
                              st = document.createElement('style');
                              st.id = 'pv_viewport_fix';
                              document.head.appendChild(st);
                            }
                            st.textContent = 'html{height:' + h + 'px !important;} ' +
                                'body,#root{height:100% !important;min-height:0 !important;}';
                          };
                          apply();
                          setTimeout(apply, 400);
                          setTimeout(apply, 1200);
                          setTimeout(apply, 3000);
                          window.addEventListener('resize', apply);
                        })();
                    """.trimIndent()

                    override fun onPageFinished(view: WebView?, url: String?) {
                        view?.evaluateJavascript(viewportFixJs(), null)
                    }

                    // 部分跳转不会走 shouldOverrideUrlLoading，兜一道
                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                        if (url != null && MiAccount.isRedirectUrl(url)) {
                            MiAccount.codeFromRedirect(url)?.let(onRedirectCode)
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        // 子资源失败不影响整页，只上报主框架错误
                        if (request?.isForMainFrame == true) {
                            onLoadError(error?.description?.toString() ?: ui("网络错误"))
                        }
                    }
                }
                loadUrl(url)
            }
        },
    )
}
