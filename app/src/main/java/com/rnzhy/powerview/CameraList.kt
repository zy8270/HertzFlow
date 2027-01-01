package com.rnzhy.powerview

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import com.rnzhy.powerview.ui.theme.CodeColors as C
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.security.KeyStore
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

internal fun streamLabel(link: String): String? = runCatching {
    val uri = URI(link)
    require(uri.scheme == "rtsp" && !uri.host.isNullOrBlank() && (uri.port == -1 || uri.port in 1..65535))
    uri.host + (if (uri.port > 0) ":" + uri.port else "") + uri.rawPath
}.getOrNull()

private class Cameras(ctx: Context) {
    private val file = AtomicFile(ctx.noBackupFilesDir.resolve("cameras.bin"))
    private val recent = AtomicFile(ctx.noBackupFilesDir.resolve("camera-history.bin"))
    private companion object {
        val access = Mutex()
    }
    private fun key(): SecretKey {
        val alias = "rtsp.links"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
    }
    suspend fun load() = access.withLock { withContext(Dispatchers.IO) { read(file).lines().filter { it.isNotBlank() } } }
    suspend fun save(links: List<String>) = access.withLock {
        withContext(Dispatchers.IO) { write(file, links.joinToString("\n")) }
    }
    // 每批有效地址内没有空行。批次之间用一个空行分隔，独立于已导入的播放列表。
    suspend fun loadHistory() = access.withLock {
        withContext(Dispatchers.IO) { read(recent).split("\n\n").filter { it.isNotBlank() }.take(HISTORY_LIMIT) }
    }
    suspend fun saveHistory(entries: List<String>) = access.withLock {
        withContext(Dispatchers.IO) { write(recent, entries.joinToString("\n\n")) }
    }
    private fun read(file: AtomicFile): String {
        if (!file.baseFile.exists()) return ""
        val data = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        return cipher.doFinal(data, 12, data.size - 12).decodeToString()
    }
    private fun write(file: AtomicFile, text: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(text.encodeToByteArray())
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }
}

private const val MAX_VISIBLE_STREAMS = 4

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CameraList(foreground: Boolean) {
    val ctx = LocalContext.current
    val store = remember { Cameras(ctx.applicationContext) }
    val scope = rememberCoroutineScope()
    var links by remember { mutableStateOf<List<String>>(emptyList()) }
    var history by remember { mutableStateOf<List<String>>(emptyList()) }
    var draft by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("读取中…") }
    var busy by remember { mutableStateOf(true) }
    val playing = remember { mutableStateListOf<String>() }
    var sound by remember { mutableStateOf<String?>(null) }
    fun close(link: String) {
        playing.remove(link)
        if (sound == link) sound = null
    }
    fun watch(link: String) {
        if (link in playing || playing.size >= MAX_VISIBLE_STREAMS) return
        if (playing.isEmpty()) sound = link
        playing.add(link)
    }
    LaunchedEffect(store) {
        val recent = runCatching { store.loadHistory() }
        history = recent.getOrDefault(emptyList())
        runCatching { store.load() }
            .onSuccess { links = it; busy = false; message = "" }
            .onFailure { message = "无法读取加密列表" }
        if (recent.isFailure && !busy) message = "无法读取历史记录"
    }
    fun saveHistory(next: List<String>) {
        if (history == next) return
        history = next
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatching { withContext(NonCancellable) { store.saveHistory(next) } }
                .onFailure { message = "未能保存历史记录" }
        }
    }
    fun update(next: List<String>, importing: Boolean) {
        busy = true
        scope.launch {
            runCatching { store.save(next) }
                .onSuccess {
                    if (importing) {
                        draft = ""
                        message = "新增 " + (next.size - links.size) + " 路 · 已去重"
                    } else message = "已移除"
                    links = next
                    playing.filterNot { it in next }.forEach(::close)
                }.onFailure { message = "未能保存，请重试" }
            busy = false
        }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        RtspImportBar(busy, draft, onDraft = { draft = it; message = "" },
            history = history, onHistory = ::saveHistory) {
            val next = mergeStreams(links, draft)
            if (next.size == links.size) {
                message = "地址已在列表中"
                draft = ""
            } else update(next, true)
        }
        if (links.isNotEmpty() || message.isNotBlank()) {
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val summary = when {
                    playing.isNotEmpty() -> "已打开 " + playing.size + " 路 · 共 " + links.size + " 路"
                    message.isNotBlank() -> message
                    else -> "共 " + links.size + " 路 · 最多 4 路同屏"
                }
                Text(summary, Modifier.weight(1f), color = C.TextDim, fontSize = 12.sp, lineHeight = 16.sp)
                if (links.size > 1 && playing.isEmpty()) {
                    ToolAction(if (links.size <= MAX_VISIBLE_STREAMS) "全部播放" else "播放前 4 路", enabled = !busy) {
                        playing.addAll(links.take(MAX_VISIBLE_STREAMS))
                        sound = null
                    }
                }
                if (playing.size > 1) ToolAction("全部关闭", active = false) {
                    playing.clear()
                    sound = null
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // 长列表单独滚动，切换地址时下方画面始终留在视口内。
            val listLimit = if (playing.isEmpty()) maxHeight else minOf(176.dp, maxHeight * .36f)
            Column(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = listLimit),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    itemsIndexed(links) { i, link ->
                        val active = link in playing
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text((i + 1).toString() + "  " + streamLabel(link), Modifier.weight(1f), maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = if (active) C.PowerLine else C.Text,
                                fontSize = 13.sp, lineHeight = 17.sp)
                            ToolAction(if (active) "关闭" else "观看",
                                enabled = active || playing.size < MAX_VISIBLE_STREAMS) {
                                if (active) close(link) else watch(link)
                            }
                            ToolAction("移除", active = false, enabled = !busy) { update(links - link, false) }
                        }
                        HorizontalDivider(thickness = .5.dp, color = C.Border)
                    }
                }
                if (foreground && playing.isNotEmpty()) {
                    Spacer(Modifier.height(5.dp))
                    FlowRow(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        maxItemsInEachRow = 2,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        playing.forEachIndexed { index, link ->
                            // 始终以地址绑定播放器，调整分屏或关闭别路时保留原连接。
                            key(link) {
                                val wide = playing.size == 1 || (playing.size == 3 && index == 0)
                                StreamView(link, links.indexOf(link) + 1,
                                    modifier = Modifier.fillMaxWidth(if (wide) 1f else .494f),
                                    audible = sound == link,
                                    onSound = { sound = if (sound == link) null else link },
                                    onClose = { close(link) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@androidx.media3.common.util.UnstableApi
@Composable
private fun StreamView(
    link: String, number: Int, modifier: Modifier, audible: Boolean,
    onSound: () -> Unit, onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    val player = remember(link, attempt) { ExoPlayer.Builder(ctx).build() }
    var status by remember(player) { mutableStateOf("连接中") }
    var failed by remember(player) { mutableStateOf(false) }
    var hasAudio by remember(player) { mutableStateOf(false) }
    SideEffect { player.volume = if (audible) 1f else 0f }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                status = "播放失败"
                failed = true
            }
            override fun onTracksChanged(tracks: Tracks) {
                hasAudio = tracks.isTypeSupported(androidx.media3.common.C.TRACK_TYPE_AUDIO)
            }
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> status = "直播"
                    Player.STATE_BUFFERING -> status = "缓冲中"
                    Player.STATE_ENDED -> { status = "已断开"; failed = true }
                }
            }
        }
        player.addListener(listener)
        runCatching {
            player.volume = if (audible) 1f else 0f
            player.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).createMediaSource(MediaItem.fromUri(link)))
            player.prepare()
            player.play()
        }.onFailure { status = "无法打开"; failed = true }
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    Column(modifier.background(C.PanelAlt)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).background(Color.Black), contentAlignment = Alignment.Center) {
            AndroidView(factory = { PlayerView(it).apply { useController = false } },
                update = { it.player = player }, modifier = Modifier.matchParentSize())
            if (failed) ToolAction("重试") { attempt++ }
        }
        Row(Modifier.fillMaxWidth().padding(start = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$number · $status", Modifier.weight(1f), maxLines = 1, fontSize = 12.sp, lineHeight = 16.sp,
                color = when {
                    failed -> C.String
                    status == "直播" -> C.Charging
                    else -> C.TextDim
                })
            if (hasAudio && !failed) {
                Text(if (audible) "静音" else "开声", Modifier.clickable(onClick = onSound)
                    .padding(horizontal = 6.dp, vertical = 5.dp), fontSize = 12.sp, lineHeight = 16.sp,
                    color = if (audible) C.PowerLine else C.Text)
            }
            Text("关闭", Modifier.clickable(onClick = onClose).padding(horizontal = 8.dp, vertical = 5.dp),
                color = C.Text, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}
