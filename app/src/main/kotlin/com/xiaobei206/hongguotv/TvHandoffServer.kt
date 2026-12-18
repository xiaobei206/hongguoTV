package com.xiaobei206.hongguotv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import android.util.Base64
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.net.URLDecoder
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class TvHandoffRequest(
    val transferId: String,
    val targetDeviceId: String,
    val seriesId: String,
    val episode: Int,
    val positionMs: Long,
    val seriesTitle: String = "",
    val senderName: String = "",
    val senderDeviceId: String = "",
    val senderDeviceType: String = "",
    val remoteHost: String = "",
)

data class TvHandoffReply(
    val transferId: String,
    val accepted: Boolean,
    val message: String,
    val deviceId: String,
    val state: String = if (accepted) "playing" else "rejected",
    val displayName: String = "",
    val deviceType: String = "tv",
    val seriesId: String = "",
    val seriesTitle: String = "",
    val episode: Int = 0,
    val positionMs: Long = 0L,
)

class TvHandoffServer(context: Context) {
    companion object {
        const val SERVICE_TYPE = "_hongguotv._tcp."
        const val PROTOCOL_VERSION = 1
        private const val TAG = "HongguoTVHandoff"
        private const val PREFS = "tv_handoff_identity"
        private const val MAX_REQUEST_BYTES = 8_192
        const val WEB_HANDOFF_PORT = 38764
        private const val MAX_WEB_REQUEST_BYTES = 8_192
        private const val MAX_POSITION_MS = 604_800_000L
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val nsd = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val executor = Executors.newCachedThreadPool { task ->
        Thread(task, "hongguotv-handoff").apply { isDaemon = true }
    }
    private val started = AtomicBoolean(false)

    val deviceId: String = prefs.getString("device_id", null)?.takeIf { it.isNotBlank() }
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("device_id", it).apply() }

    val shortCode: String = prefs.getString("short_code", null)?.takeIf { it.length == 4 }
        ?: (1000 + kotlin.random.Random.nextInt(9000)).toString().also {
            prefs.edit().putString("short_code", it).apply()
        }

    @Volatile
    var displayName: String = prefs.getString("display_name", null)?.takeIf { it.isNotBlank() }
        ?: defaultDisplayName()
        private set

    @Volatile
    var listener: ((TvHandoffRequest, (TvHandoffReply) -> Unit) -> Unit)? = null

    @Volatile private var available = false
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var webServerSocket: ServerSocket? = null
    private val recentTransferIDs = linkedSetOf<String>()
    @Volatile private var serverPort = 0
    @Volatile private var registrationListener: NsdManager.RegistrationListener? = null
    @Volatile private var registrationInProgress = false
    @Volatile private var unregistering = false

    fun start() {
        if (!started.compareAndSet(false, true)) return
        executor.execute {
            try {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress(0))
                serverSocket = server
                serverPort = server.localPort
                if (available) registerService()
                while (!server.isClosed) {
                    val client = server.accept()
                    executor.execute { handleClient(client) }
                }
            } catch (e: Exception) {
                if (started.get()) Log.e(TAG, "TCP receiver stopped", e)
            }
        }
        executor.execute {
            try {
                val webServer = ServerSocket()
                webServer.reuseAddress = true
                webServer.bind(InetSocketAddress(WEB_HANDOFF_PORT))
                webServerSocket = webServer
                if (!started.get()) {
                    runCatching { webServer.close() }
                    return@execute
                }
                while (!webServer.isClosed) {
                    val client = webServer.accept()
                    executor.execute { handleWebClient(client) }
                }
            } catch (e: Exception) {
                if (started.get()) Log.e(TAG, "Browser HTTP receiver stopped", e)
            } finally {
                webServerSocket = null
            }
        }
    }

    fun setAvailable(value: Boolean) {
        available = value
        executor.execute {
            if (value) {
                registerService()
            } else {
                unregisterService()
            }
        }
    }

    fun setDisplayName(value: String): Boolean {
        val clean = value.trim().replace(Regex("\\s+"), " ").take(40)
        if (clean.isBlank()) return false
        displayName = clean
        prefs.edit().putString("display_name", clean).apply()
        executor.execute {
            if (available) {
                if (registrationListener == null && !registrationInProgress && !unregistering) registerService()
                else unregisterService()
            }
        }
        return true
    }

    fun stop() {
        available = false
        unregisterService()
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { webServerSocket?.close() }
        webServerSocket = null
        started.set(false)
        executor.shutdownNow()
    }

    private fun registerService() {
        if (!available || serverPort <= 0 || registrationListener != null || registrationInProgress || unregistering) return
        registrationInProgress = true
        val manufacturer = Build.MANUFACTURER.orEmpty().take(64)
        val model = Build.MODEL.orEmpty().take(64)
        val service = NsdServiceInfo().apply {
            serviceName = "hongguoTV-$shortCode"
            serviceType = SERVICE_TYPE
            port = serverPort
            setAttribute("deviceid", deviceId)
            setAttribute("label", displayName)
            setAttribute("manufacturer", manufacturer)
            setAttribute("model", model)
            setAttribute("code", shortCode)
            setAttribute("version", BuildConfig.VERSION_NAME)
            setAttribute("protocol", PROTOCOL_VERSION.toString())
        }
        val registration = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                registrationListener = null
                registrationInProgress = false
                Log.w(TAG, "NSD registration failed: $errorCode")
            }

            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                registrationInProgress = false
                Log.i(TAG, "Advertising ${serviceInfo.serviceName} as $displayName")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                registrationListener = null
                registrationInProgress = false
                unregistering = false
                if (available) registerService()
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD unregistration failed: $errorCode")
                registrationListener = null
                registrationInProgress = false
                unregistering = false
            }
        }
        registrationListener = registration
        try {
            nsd.registerService(service, NsdManager.PROTOCOL_DNS_SD, registration)
        } catch (e: Exception) {
            registrationListener = null
            Log.w(TAG, "Unable to register NSD service", e)
        }
    }

    private fun unregisterService() {
        val current = registrationListener ?: return
        registrationListener = null
        unregistering = true
        runCatching { nsd.unregisterService(current) }
            .onFailure {
                unregistering = false
                Log.w(TAG, "Unable to unregister NSD service", it)
            }
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            try {
                client.soTimeout = 40_000
                val requestText = readRequest(client) ?: run {
                    writeReply(client, TvHandoffReply("", false, "请求为空", deviceId))
                    return
                }
                val infoRequest = runCatching {
                    val json = JSONObject(requestText)
                    if (json.optInt("protocol") == PROTOCOL_VERSION && json.optString("type") == "device_info" &&
                        json.optString("transferId").length in 1..80) json.optString("transferId") else null
                }.getOrNull()
                if (infoRequest != null) {
                    val ready = available && listener != null
                    val info = JSONObject()
                        .put("protocol", PROTOCOL_VERSION)
                        .put("type", "device_info_ack")
                        .put("transferId", infoRequest)
                        .put("accepted", ready)
                        .put("deviceId", deviceId)
                        .put("displayName", displayName)
                        .put("manufacturer", Build.MANUFACTURER.orEmpty().take(64))
                        .put("model", Build.MODEL.orEmpty().take(64))
                        .put("shortCode", shortCode)
                        .put("deviceType", "tv")
                        .put("platform", "android-tv")
                        .put("appName", "hongguoTV")
                        .put("appVersion", BuildConfig.VERSION_NAME)
                        .put("capabilities", org.json.JSONArray(listOf("device_info", "play", "play_ack", "browser_http_form")))
                    writeJsonLine(client, info)
                    return
                }
                val request = parseRequest(requestText)
                if (request == null) {
                    writeReply(client, TvHandoffReply("", false, "播放任务格式无效或协议版本不兼容", deviceId))
                    return
                }
                if (request.targetDeviceId.isNotBlank() && request.targetDeviceId != deviceId) {
                    writeReply(client, TvHandoffReply(request.transferId, false, "任务目标不是这台电视", deviceId))
                    return
                }
                val receiver = listener
                if (receiver == null) {
                    writeReply(client, TvHandoffReply(request.transferId, false, "请先在电视上打开 hongguoTV 并保持运行", deviceId))
                    return
                }

                val latch = CountDownLatch(1)
                val completed = AtomicBoolean(false)
                val result = java.util.concurrent.atomic.AtomicReference<TvHandoffReply?>(null)
                val callback: (TvHandoffReply) -> Unit = { reply ->
                    if (completed.compareAndSet(false, true)) {
                        result.set(reply)
                        latch.countDown()
                    }
                }
                receiver.invoke(request, callback)
                val finished = latch.await(37, TimeUnit.SECONDS)
                val response = if (finished) {
                    result.get() ?: TvHandoffReply(request.transferId, false, "电视没有完成播放确认", deviceId)
                } else {
                    TvHandoffReply(request.transferId, false, "电视启动播放超时，请检查网络或重试", deviceId)
                }
                writeReply(client, response)
            } catch (e: Exception) {
                Log.w(TAG, "Handoff request failed", e)
                runCatching { writeReply(client, TvHandoffReply("", false, e.message ?: "电视接收请求失败", deviceId)) }
            }
        }
    }

    private fun readRequest(socket: Socket): String? {
        val output = ByteArrayOutputStream()
        val input = socket.getInputStream()
        while (output.size() <= MAX_REQUEST_BYTES) {
            val next = input.read()
            if (next < 0 || next == 10) break
            if (next != 13) output.write(next)
        }
        if (output.size() > MAX_REQUEST_BYTES) return null
        return output.toByteArray().toString(Charsets.UTF_8).takeIf { it.isNotBlank() }
    }

    private fun parseRequest(text: String): TvHandoffRequest? = runCatching {
        val json = JSONObject(text)
        if (json.optInt("protocol") != PROTOCOL_VERSION || json.optString("type") != "play") return null
        val transferId = json.optString("transferId")
        val target = json.optString("targetDeviceId")
        val seriesId = json.optString("seriesId")
        val episode = json.optInt("episode")
        val position = json.optLong("positionMs", 0L)
        if (transferId.length !in 1..64 || seriesId.isBlank() || seriesId.length > 256) return null
        if (episode !in 1..100_000 || position !in 0L..MAX_POSITION_MS) return null
        TvHandoffRequest(
            transferId = transferId,
            targetDeviceId = target,
            seriesId = seriesId,
            episode = episode,
            positionMs = position,
            seriesTitle = json.optString("seriesTitle").replace('\r', ' ').replace('\n', ' ').take(120),
            senderName = json.optString("senderName").replace('\r', ' ').replace('\n', ' ').take(60),
            senderDeviceId = json.optString("senderDeviceId").take(80),
            senderDeviceType = json.optString("senderDeviceType").take(24),
        )
    }.getOrNull()

    @Synchronized
    private fun rememberTransferOnce(transferId: String): Boolean {
        if (transferId.isBlank() || !recentTransferIDs.add(transferId)) return false
        if (recentTransferIDs.size > 128) recentTransferIDs.firstOrNull()?.let { recentTransferIDs.remove(it) }
        return true
    }

    private fun writeReply(socket: Socket, reply: TvHandoffReply) {
        val json = JSONObject()
            .put("protocol", PROTOCOL_VERSION)
            .put("type", "play_ack")
            .put("transferId", reply.transferId)
            .put("accepted", reply.accepted)
            .put("state", reply.state)
            .put("message", reply.message)
            .put("deviceId", reply.deviceId)
            .put("displayName", reply.displayName.ifBlank { displayName })
            .put("deviceType", reply.deviceType)
            .put("seriesId", reply.seriesId)
            .put("seriesTitle", reply.seriesTitle)
            .put("episode", reply.episode)
            .put("positionMs", reply.positionMs)
        writeJsonLine(socket, json)
    }

    private fun writeJsonLine(socket: Socket, json: JSONObject) {
        socket.getOutputStream().write((json.toString() + "\n").toByteArray(Charsets.UTF_8))
        socket.getOutputStream().flush()
    }

    fun localIpv4Addresses(): List<String> = runCatching {
        val result = mutableListOf<String>()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching emptyList()
        while (interfaces.hasMoreElements()) {
            val network = interfaces.nextElement()
            if (!network.isUp || network.isLoopback || network.isVirtual) continue
            val addresses = network.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address is Inet4Address && !address.isLoopbackAddress && !address.isLinkLocalAddress) {
                    result += address.hostAddress.orEmpty().substringBefore('%')
                }
            }
        }
        result.distinct().sorted()
    }.getOrDefault(emptyList())

    private fun handleWebClient(socket: Socket) {
        socket.use { client ->
            var transferId = ""
            try {
                client.soTimeout = 5_000
                val input = BufferedInputStream(client.getInputStream())
                val requestLine = readHttpLine(input, 2048) ?: return
                val parts = requestLine.split(' ')
                if (parts.size != 3 || parts[2] !in setOf("HTTP/1.0", "HTTP/1.1")) {
                    writeWebReply(client, TvHandoffReply("", false, "HTTP 请求格式无效", deviceId))
                    return
                }
                val headers = linkedMapOf<String, String>()
                var headerBytes = requestLine.toByteArray(Charsets.UTF_8).size
                while (true) {
                    val line = readHttpLine(input, 2048) ?: run {
                        writeWebReply(client, TvHandoffReply("", false, "HTTP 请求头不完整", deviceId))
                        return
                    }
                    headerBytes += line.toByteArray(Charsets.UTF_8).size + 2
                    if (headerBytes > MAX_WEB_REQUEST_BYTES) {
                        writeWebReply(client, TvHandoffReply("", false, "HTTP 请求头超过允许大小", deviceId))
                        return
                    }
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                val uri = runCatching { URI(parts[1]) }.getOrNull() ?: run {
                    writeWebReply(client, TvHandoffReply("", false, "HTTP 路径无效", deviceId))
                    return
                }
                if (parts[0] == "GET" && uri.rawPath == "/api/v1/tv/device-info") {
                    transferId = decodeUrlForm(uri.rawQuery.orEmpty())["transferId"].orEmpty()
                    val ready = available && listener != null
                    val info = JSONObject()
                        .put("protocol", PROTOCOL_VERSION)
                        .put("type", "device_info_ack")
                        .put("transferId", transferId)
                        .put("accepted", ready)
                        .put("deviceId", deviceId)
                        .put("displayName", displayName)
                        .put("manufacturer", Build.MANUFACTURER.orEmpty().take(64))
                        .put("model", Build.MODEL.orEmpty().take(64))
                        .put("deviceType", "tv")
                        .put("platform", "android-tv")
                        .put("appName", "hongguoTV")
                        .put("appVersion", BuildConfig.VERSION_NAME)
                        .put("capabilities", org.json.JSONArray(listOf("device_info", "play", "play_ack", "browser_http_form")))
                    writeWebHtml(client, info)
                    return
                }
                if (parts[0] != "POST" || uri.rawPath != "/api/v1/tv/handoff") {
                    writeWebReply(client, TvHandoffReply("", false, "不支持的网页接力路径", deviceId))
                    return
                }
                if (headers.containsKey("transfer-encoding")) {
                    writeWebReply(client, TvHandoffReply("", false, "不支持分块传输的请求", deviceId))
                    return
                }
                val length = headers["content-length"]?.toIntOrNull()
                if (length == null || length !in 1..MAX_WEB_REQUEST_BYTES) {
                    writeWebReply(client, TvHandoffReply("", false, "接力请求长度无效或超过 8 KiB", deviceId))
                    return
                }
                val body = ByteArray(length)
                var offset = 0
                while (offset < length) {
                    val count = input.read(body, offset, length - offset)
                    if (count < 0) break
                    offset += count
                }
                if (offset != length) {
                    writeWebReply(client, TvHandoffReply("", false, "接力请求正文不完整", deviceId))
                    return
                }
                val form = decodeUrlForm(body.toString(Charsets.UTF_8))
                transferId = form["transferId"].orEmpty().trim()
                val request = TvHandoffRequest(
                    transferId = transferId,
                    targetDeviceId = form["targetDeviceId"].orEmpty().trim(),
                    seriesId = form["seriesId"].orEmpty().trim(),
                    episode = form["episode"]?.toIntOrNull() ?: 0,
                    positionMs = form["positionMs"]?.toLongOrNull() ?: -1L,
                    seriesTitle = form["seriesTitle"].orEmpty().take(120),
                    senderName = form["senderName"].orEmpty().take(60),
                    senderDeviceId = form["senderDeviceId"].orEmpty().take(80),
                    senderDeviceType = form["senderDeviceType"].orEmpty().take(24),
                    remoteHost = client.inetAddress?.hostAddress.orEmpty(),
                )
                val reject = when {
                    form["protocol"]?.toIntOrNull() != PROTOCOL_VERSION || form["type"] != "play" -> "接力协议版本不兼容"
                    request.transferId.length !in 1..80 || request.seriesId.isBlank() || request.seriesId.length > 256 -> "剧集标识或交接编号无效"
                    request.episode !in 1..100_000 || request.positionMs !in 0L..MAX_POSITION_MS -> "集数或播放进度超出允许范围"
                    request.targetDeviceId != deviceId -> "目标电视身份不匹配"
                    form["pairingCode"] != shortCode -> "接力码不匹配，请核对电视界面显示的设备编号"
                    !available || listener == null -> "请先在电视「设备兼容性诊断」页面并保持前台运行"
                    !rememberTransferOnce(request.transferId) -> "重复的接力请求已忽略"
                    else -> ""
                }
                if (reject.isNotEmpty()) {
                    writeWebReply(client, TvHandoffReply(request.transferId, false, reject, deviceId, state = "rejected", displayName = displayName, seriesId = request.seriesId, seriesTitle = request.seriesTitle, episode = request.episode, positionMs = request.positionMs.coerceAtLeast(0L)))
                    return
                }
                val latch = CountDownLatch(1)
                val completed = AtomicBoolean(false)
                val result = java.util.concurrent.atomic.AtomicReference<TvHandoffReply?>(null)
                val callback: (TvHandoffReply) -> Unit = { reply ->
                    if (completed.compareAndSet(false, true)) {
                        result.set(reply)
                        latch.countDown()
                    }
                }
                client.soTimeout = 40_000
                listener?.invoke(request, callback)
                val finished = latch.await(37, TimeUnit.SECONDS)
                val raw = if (finished) result.get() ?: TvHandoffReply(request.transferId, false, "电视没有完成播放确认", deviceId, state = "failed")
                    else TvHandoffReply(request.transferId, false, "电视启动播放超时，请检查网络或重试", deviceId, state = "timeout")
                val reply = raw.copy(
                    displayName = raw.displayName.ifBlank { displayName },
                    seriesId = raw.seriesId.ifBlank { request.seriesId },
                    seriesTitle = raw.seriesTitle.ifBlank { request.seriesTitle },
                    episode = if (raw.episode > 0) raw.episode else request.episode,
                    positionMs = if (raw.positionMs > 0L) raw.positionMs else request.positionMs,
                )
                writeWebReply(client, reply)
            } catch (e: Exception) {
                Log.w(TAG, "Browser handoff failed", e)
                runCatching { writeWebReply(client, TvHandoffReply(transferId, false, "网页接力失败：" + (e.message ?: e.javaClass.simpleName), deviceId, state = "failed")) }
            }
        }
    }

    private fun readHttpLine(input: InputStream, maxBytes: Int): String? {
        val output = ByteArrayOutputStream()
        while (output.size() <= maxBytes) {
            val next = input.read()
            if (next < 0) return if (output.size() == 0) null else output.toByteArray().toString(Charsets.UTF_8)
            if (next == 10) break
            if (next != 13) output.write(next)
        }
        if (output.size() > maxBytes) throw IllegalArgumentException("HTTP line too long")
        return output.toByteArray().toString(Charsets.UTF_8)
    }

    private fun decodeUrlForm(raw: String): Map<String, String> = runCatching {
        raw.split('&').filter { it.isNotEmpty() }.associate { pair ->
            val index = pair.indexOf('=')
            val key = if (index >= 0) pair.substring(0, index) else pair
            val value = if (index >= 0) pair.substring(index + 1) else ""
            URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
    }.getOrDefault(emptyMap())

    private fun writeWebReply(socket: Socket, reply: TvHandoffReply) {
        val json = JSONObject()
            .put("protocol", PROTOCOL_VERSION)
            .put("type", "play_ack")
            .put("transferId", reply.transferId)
            .put("accepted", reply.accepted)
            .put("state", reply.state)
            .put("message", reply.message)
            .put("deviceId", reply.deviceId)
            .put("displayName", reply.displayName.ifBlank { displayName })
            .put("deviceType", "tv")
            .put("seriesId", reply.seriesId)
            .put("seriesTitle", reply.seriesTitle)
            .put("episode", reply.episode)
            .put("positionMs", reply.positionMs)
        writeWebHtml(socket, json)
    }

    private fun writeWebHtml(socket: Socket, payload: JSONObject) {
        val encoded = Base64.encodeToString(payload.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val html = """<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>hongguoTV 接力回执</title><body style="font:16px system-ui;padding:24px;background:#111;color:#eee"><h2 id="title">正在接收电视回执…</h2><p id="message">此页只传递剧集信息，没有传输视频流。</p><script>(function(){try{var b=atob('$encoded');var bytes=Uint8Array.from(b,function(c){return c.charCodeAt(0)});var data=JSON.parse(new TextDecoder().decode(bytes));var result={type:data.type==='device_info_ack'?'beixiaoguo-device-info':'beixiaoguo-handoff-ack',transferId:data.transferId||'',ack:data};document.getElementById('title').textContent=data.type==='device_info_ack'?(data.accepted?'电视已连接':'电视尚未就绪'):(data.accepted&&data.state==='playing'?'电视已开始播放':'电视未确认播放');document.getElementById('message').textContent=data.message||'接力已处理';if(window.opener){window.opener.postMessage(result,'*');setTimeout(function(){window.close()},300)} }catch(e){document.getElementById('title').textContent='接力回执解析失败';document.getElementById('message').textContent='请检查电视和浏览器版本。'}})();</script></body>"""
        val bytes = html.toByteArray(Charsets.UTF_8)
        val crlf = 13.toChar().toString() + 10.toChar()
        val headers = listOf(
            "HTTP/1.1 200 OK",
            "Content-Type: text/html; charset=utf-8",
            "Content-Length: " + bytes.size,
            "Cache-Control: no-store",
            "X-Content-Type-Options: nosniff",
            "Connection: close",
        ).joinToString(crlf) + crlf + crlf
        socket.getOutputStream().write(headers.toByteArray(Charsets.US_ASCII))
        socket.getOutputStream().write(bytes)
        socket.getOutputStream().flush()
    }

    private fun defaultDisplayName(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return listOf(manufacturer, model).filter { it.isNotBlank() }.distinct().joinToString(" ")
            .ifBlank { "Android TV" }
            .also { prefs.edit().putString("display_name", it).apply() }
    }
}
