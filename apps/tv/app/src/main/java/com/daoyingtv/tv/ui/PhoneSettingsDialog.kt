package com.daoyingtv.tv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.android.awaitFrame
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Text
import com.daoyingtv.tv.TvModel
import com.daoyingtv.tv.data.DaoYingException
import com.daoyingtv.tv.data.PHONE_SETTINGS_MINUTES
import com.daoyingtv.tv.data.PhoneSettingsServer
import com.daoyingtv.tv.data.applyPhoneSettings
import com.daoyingtv.tv.data.phoneSettingsSnapshot
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import com.daoyingtv.tv.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun Context.phoneLanAddress(): LinkAddress? {
    val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    for (transport in listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET)) {
        for (network in manager.allNetworks) {
            val caps = manager.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(transport) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            manager.getLinkProperties(network)?.linkAddresses?.firstOrNull {
                it.address is Inet4Address && it.address.isSiteLocalAddress
            }?.let { return it }
        }
    }
    return null
}

private fun qrBitmap(link: String): Bitmap {
    val size = 360
    val data = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { pos -> if (data[pos % size, pos / size]) Color.BLACK else Color.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
internal fun PhoneSettingsDialog(model: TvModel, close: () -> Unit) {
    PhonePairingDialog(false, close, settings = { command ->
        if (command == null) model.phoneSettingsSnapshot() else model.applyPhoneSettings(command)
    })
}

@Composable
internal fun PhoneSearchDialog(close: () -> Unit, onSubmit: (String) -> Unit) {
    PhonePairingDialog(true, close, search = onSubmit)
}

@Composable
private fun PhonePairingDialog(
    searchOnly: Boolean,
    close: () -> Unit,
    settings: ((JSONObject?) -> JSONObject)? = null,
    search: ((String) -> Unit)? = null
) {
    val currentClose by rememberUpdatedState(close)
    val currentSettings by rememberUpdatedState(settings)
    val currentSearch by rememberUpdatedState(search)
    val title = if (searchOnly) "手机扫码搜索" else "手机扫码设置"
    val action = if (searchOnly) "手机搜索" else "手机设置"
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val palette = web
    var server by remember { mutableStateOf<PhoneSettingsServer?>(null) }
    var qr by remember { mutableStateOf<Bitmap?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val dismiss: () -> Unit = {
        server?.close()
        currentClose()
    }

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                dismiss()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            server?.close()
            owner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(searchOnly) {
        val created = java.util.concurrent.atomic.AtomicReference<PhoneSettingsServer?>()
        try {
            val qrImage = withContext(Dispatchers.IO) {
                val local = context.phoneLanAddress() ?: throw DaoYingException("请先把电视连到家里的局域网。")
                // The icon is a file-backed drawable; serve its original PNG without duplicating the asset.
                @SuppressLint("ResourceType")
                val icon = context.resources.openRawResource(R.drawable.tv_icon).use { it.readBytes() }
                val page = if (searchOnly) "search.html" else "index.html"
                val script = if (searchOnly) "search.js" else "settings.js"
                val assets = mapOf(
                    "/" to ("text/html; charset=utf-8" to page),
                    "/$script" to ("text/javascript; charset=utf-8" to script),
                    "/session.js" to ("text/javascript; charset=utf-8" to "session.js"),
                    "/settings.css" to ("text/css; charset=utf-8" to "settings.css")
                ).mapValues { (_, value) ->
                    value.first to context.assets.open("phone-settings/" + value.second).use { it.readBytes() }
                } + ("/tv-icon.png" to ("image/png" to icon))
                val ip = local.address as Inet4Address
                val live = if (searchOnly) {
                    val main = Handler(Looper.getMainLooper())
                    PhoneSettingsServer(ip, local.prefixLength, assets, search = { query, active ->
                        // The server sends its acknowledgement before posting the search. Closing
                        // or leaving the dialog invalidates the callback before UI work begins.
                        main.post {
                            if (active()) {
                                currentSearch?.invoke(query)
                                dismiss()
                            }
                        }
                    })
                } else {
                    PhoneSettingsServer(ip, local.prefixLength, assets) { command, active ->
                        runBlocking {
                            withContext(Dispatchers.Main.immediate) {
                                if (!active()) throw DaoYingException("配对已结束，请在电视上重新打开。")
                                requireNotNull(currentSettings)(command)
                            }
                        }
                    }
                }
                created.set(live)
                qrBitmap(live.qrAddress)
            }
            qr = qrImage
            server = created.get()
            while (server?.isOpen == true) delay(1000)
            server = null
            qr = null
            problem = "这次配对已结束。关闭后重新打开即可再次配对。"
        } catch (e: CancellationException) {
            throw e
        } catch (e: DaoYingException) {
            problem = e.message
        } catch (_: Exception) {
            problem = "暂时无法启动${action}，请检查局域网连接。"
        } finally {
            created.getAndSet(null)?.close()
        }
    }

    val closeButton = remember { FocusRequester() }
    TvDialog(title, dismiss) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val current = server
            val image = qr
            if (current != null && image != null) {
                Text("手机和电视连同一个局域网，用相机扫码。", color = palette.text)
                Image(image.asImageBitmap(), "${action}二维码", Modifier.size(204.dp).background(androidx.compose.ui.graphics.Color.White).padding(4.dp))
                Text(current.address, color = palette.text, fontSize = 18.sp)
                Text("手动打开地址时输入配对码：${current.code}", color = palette.text, fontSize = 16.sp)
                Text(if (searchOnly) "手机输入关键词并提交后，电视自动开始搜索，配对随即结束。" else "手机上确认保存的更改会保留。关闭此窗会断开手机；重开请用新配对码。", color = palette.secondary, fontSize = 13.sp)
                Text("仅在可信网络使用。配对最多保留 ${PHONE_SETTINGS_MINUTES} 分钟。", color = palette.secondary, fontSize = 13.sp)
            } else {
                Text(problem ?: "正在启动${action}…", color = if (problem == null) palette.secondary else palette.error)
            }
        }
        TvDialogActions { WebAction("关闭", dismiss, Modifier.focusRequester(closeButton)) }
        LaunchedEffect(closeButton) { awaitFrame(); runCatching { closeButton.requestFocus() } }
    }
}
