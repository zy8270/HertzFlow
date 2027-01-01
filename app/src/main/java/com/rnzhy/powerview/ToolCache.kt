package com.rnzhy.powerview

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// 延用已有摄像头列表的格式。会话文件另用一把密钥，全部留在应用私有的免备份目录。
internal class EncryptedToolFiles(ctx: Context, private val alias: String) {
    private val dir = ctx.applicationContext.noBackupFilesDir
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
    }
    fun read(name: String): String {
        val file = AtomicFile(dir.resolve(name))
        val data = try { file.readFully() } catch (_: java.io.FileNotFoundException) { return "" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        return cipher.doFinal(data, 12, data.size - 12).decodeToString()
    }
    fun write(name: String, text: String) {
        val file = AtomicFile(dir.resolve(name))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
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

// 内存快照在主线程替换，磁盘读写在同一个串行队列上执行，离开页面不会取消末次写入。
internal class ToolCache<T : Any>(id: String, private val empty: T) {
    private val file = "tool-$id-v1.bin"
    private var latest: T? = null
    private companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        val io = Dispatchers.IO.limitedParallelism(1)
        val writer = CoroutineScope(SupervisorJob() + io)
        val gson = Gson()
        var files: EncryptedToolFiles? = null
        fun storage(ctx: Context) = files ?: EncryptedToolFiles(ctx, "tools.cache").also { files = it }
    }

    @Composable
    fun restore(): T? {
        val app = LocalContext.current.applicationContext
        val initial by produceState(latest, this) {
            if (value != null) return@produceState
            val loaded = withContext(io) {
                try {
                    gson.fromJson(storage(app).read(file), empty.javaClass) ?: empty
                } catch (e: Exception) {
                    Log.w("ToolCache", "无法恢复 $file", e)
                    empty
                }
            }
            value = latest ?: loaded.also { latest = it }
        }
        return initial
    }

    fun save(context: Context, page: T) {
        if (page == latest) return
        latest = page
        val app = context.applicationContext
        writer.launch {
            try {
                storage(app).write(file, gson.toJson(page))
            } catch (e: Exception) {
                Log.w("ToolCache", "无法保存 $file", e)
            }
        }
    }

    @Composable
    fun Track(snapshot: () -> T) {
        val app = LocalContext.current.applicationContext
        val owner = LocalLifecycleOwner.current
        val current by rememberUpdatedState(snapshot)
        LaunchedEffect(this) {
            snapshotFlow { current() }.conflate().collect {
                save(app, current())
                // 合并连续的 UI 更新，后台、切页另行立即落盘。
                delay(1000)
            }
        }
        DisposableEffect(owner, this) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) save(app, current())
            }
            owner.lifecycle.addObserver(observer)
            onDispose {
                owner.lifecycle.removeObserver(observer)
                save(app, current())
            }
        }
    }
}
