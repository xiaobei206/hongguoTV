package com.xiaobei206.hongguotv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class RelayDevice(
    val deviceId: String,
    val displayName: String,
    val deviceType: String,
    val manufacturer: String,
    val model: String,
    val shortCode: String,
    val serviceName: String,
    val host: String,
    val port: Int,
) {
    val key: String get() = "$deviceType:$deviceId"
    val detail: String get() = RelayDeviceNames.detail(displayName, manufacturer, model, shortCode, deviceType == "phone")
}

data class RelaySendResponse(val accepted: Boolean, val message: String)

object PhoneHandoffClient {
    private const val TAG = "HongguoTVHandoffTx"
    private const val TV_SERVICE_TYPE = "_hongguotv._tcp."
    private const val PHONE_SERVICE_TYPE = "_kaixinguo-handoff._tcp."
    private const val PROTOCOL_VERSION = 1
    private const val MAX_REPLY_CHARS = 8_192

    suspend fun discover(context: Context): List<RelayDevice> = withContext(Dispatchers.IO) {
        val manager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
        val devices = ConcurrentHashMap<String, RelayDevice>()
        val resolving = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()

        fun startType(expectedType: String, deviceType: String) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {
                    Log.d(TAG, "Discovery started: $serviceType")
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!serviceInfo.serviceType.trimEnd('.').equals(expectedType.trimEnd('.'), ignoreCase = true)) return
                    val resolveKey = "$deviceType|\${serviceInfo.serviceName}"
                    if (!resolving.add(resolveKey)) return
                    try {
                        manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                resolving.remove(resolveKey)
                                Log.d(TAG, "Resolve failed: \${info.serviceName} ($errorCode)")
                            }

                            override fun onServiceResolved(info: NsdServiceInfo) {
                                resolving.remove(resolveKey)
                                val host = info.host?.hostAddress ?: return
                                if (info.port !in 1..65535) return
                                fun attr(key: String): String =
                                    runCatching { info.attributes[key]?.toString(Charsets.UTF_8).orEmpty() }
                                        .getOrDefault("").trim()
                                val deviceId = attr("deviceid").ifBlank { info.serviceName }
                                val device = RelayDevice(
                                    deviceId = deviceId,
                                    displayName = RelayDeviceNames.discoveredDisplayName(
                                        attr("label"), attr("manufacturer"), attr("model"),
                                        deviceType == "phone", info.serviceName,
                                    ),
                                    deviceType = deviceType,
                                    manufacturer = attr("manufacturer"),
                                    model = attr("model"),
                                    shortCode = attr("code"),
                                    serviceName = info.serviceName,
                                    host = host,
                                    port = info.port,
                                )
                                devices[device.key] = device
                            }
                        })
                    } catch (error: Exception) {
                        resolving.remove(resolveKey)
                        Log.w(TAG, "Unable to resolve \${serviceInfo.serviceName}", error)
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    devices.entries.removeIf {
                        it.value.deviceType == deviceType && it.value.serviceName == serviceInfo.serviceName
                    }
                    resolving.remove("$deviceType|\${serviceInfo.serviceName}")
                }

                override fun onDiscoveryStopped(serviceType: String) = Unit

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    Log.w(TAG, "Discovery start failed: $serviceType ($errorCode)")
                    runCatching { manager.stopServiceDiscovery(this) }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    runCatching { manager.stopServiceDiscovery(this) }
                }
            }
            listeners += listener
            try {
                manager.discoverServices(expectedType, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (error: Exception) {
                listeners.remove(listener)
                Log.w(TAG, "Unable to browse $expectedType", error)
            }
        }

        startType(TV_SERVICE_TYPE, "tv")
        startType(PHONE_SERVICE_TYPE, "phone")
        try {
            Thread.sleep(2_600)
        } finally {
            listeners.forEach { runCatching { manager.stopServiceDiscovery(it) } }
        }
        Thread.sleep(500)
        devices.values.sortedWith(compareBy<RelayDevice> { if (it.deviceType == "phone") 0 else 1 }.thenBy { it.displayName.lowercase() })
    }

    suspend fun send(
        device: RelayDevice,
        seriesId: String,
        episode: Int,
        positionMs: Long,
    ): RelaySendResponse = withContext(Dispatchers.IO) {
        require(seriesId.isNotBlank() && seriesId.length <= 256) { "剧集编号无效" }
        require(episode in 1..100_000) { "集数无效" }
        require(positionMs in 0L..86_400_000L) { "播放进度无效" }

        val transferId = UUID.randomUUID().toString()
        val request = JSONObject()
            .put("protocol", PROTOCOL_VERSION)
            .put("type", "play")
            .put("transferId", transferId)
            .put("targetDeviceId", device.deviceId)
            .put("seriesId", seriesId)
            .put("episode", episode)
            .put("positionMs", positionMs)
        val socket = Socket()
        var requestSent = false
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(device.host, device.port), 4_000)
            socket.soTimeout = 42_000
            socket.getOutputStream().write((request.toString() + "\n").toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            requestSent = true
            val line = socket.getInputStream().bufferedReader(Charsets.UTF_8).readLine()
                ?: throw IllegalStateException("目标设备没有返回接力回执")
            if (line.length > MAX_REPLY_CHARS) throw IllegalStateException("目标设备回执过长")
            val reply = JSONObject(line)
            if (reply.optInt("protocol") != PROTOCOL_VERSION || reply.optString("transferId") != transferId) {
                throw IllegalStateException("目标设备回执协议或编号不匹配")
            }
            val responseDeviceId = reply.optString("deviceId")
            if (responseDeviceId.isNotBlank() && responseDeviceId != device.deviceId) {
                throw IllegalStateException("响应来自其他设备，接力结果未知")
            }
            RelaySendResponse(
                accepted = reply.optBoolean("accepted", false),
                message = reply.optString("message").ifBlank {
                    if (reply.optBoolean("accepted")) "目标设备已接受接力任务" else "目标设备拒绝接力任务"
                },
            )
        } catch (error: SocketTimeoutException) {
            throw IllegalStateException(
                if (requestSent) "接力任务可能已送达，但回执超时；请检查目标设备" else "连接目标设备超时",
                error,
            )
        } finally {
            runCatching { socket.close() }
        }
    }
}


/** Convert peer model codes to human-readable names while preserving existing IDs/codes. */
private object RelayDeviceNames {
    private val modelNames = mapOf(
        "22041211AC" to "Redmi K50", "22011211C" to "Redmi K50 Pro",
        "21121210C" to "Redmi K50 Gaming", "22081212C" to "Redmi K50 Ultra",
        "23013RK75C" to "Redmi K60", "22127RK46C" to "Redmi K60 Pro",
        "22122RK93C" to "Redmi K60E", "23078RKD5C" to "Redmi K60 Ultra",
        "23113RKC6C" to "Redmi K70", "23117RK66C" to "Redmi K70 Pro",
        "2311DRK48C" to "Redmi K70E", "2407FRK8EC" to "Redmi K70 Ultra",
        "24117RK2CC" to "REDMI K80", "24122RKC7C" to "REDMI K80 Pro",
        "24127RK2CC" to "REDMI K80 Pro ALSC", "25060RK16C" to "REDMI K80 Ultra",
        "2510DRK44C" to "REDMI K90", "25102RKBEC" to "REDMI K90 Pro Max",
        "25102RK69C" to "REDMI K90 Pro Max ALSC", "2604FRK1EC" to "REDMI K90 Max",
    )
    private fun mappedModel(value: String): String? {
        val normalized = value.trim().uppercase(java.util.Locale.ROOT)
        return modelNames[normalized] ?: modelNames[normalized.substringAfterLast(' ').trim()]
    }
    fun discoveredDisplayName(label: String, manufacturer: String, model: String, isPhone: Boolean, serviceName: String): String {
        if (!isPhone) return label.trim().ifBlank { serviceName }
        val cleanLabel = label.trim()
        val generic = setOf("", "开心果 Android", "贝小果 Android", "贝小果 iOS", "贝小果 iOS 16.1", "iPhone/iPad", "Android 手机")
        if (cleanLabel !in generic) return cleanLabel
        return mappedModel(model)
            ?: model.trim().takeIf { it.isNotBlank() && it !in generic }
            ?: cleanLabel.takeIf { it.isNotBlank() }
            ?: manufacturer.trim().takeIf { it.isNotBlank() }?.let { "$it 手机" }
            ?: "手机"
    }
    fun detail(displayName: String, manufacturer: String, model: String, shortCode: String, isPhone: Boolean): String {
        val code = shortCode.trim().takeIf { it.isNotEmpty() }?.let { "编号 $it" }
        if (isPhone) return code.orEmpty()
        return listOf(
            manufacturer.trim().takeIf { it.isNotEmpty() },
            model.trim().takeIf { it.isNotEmpty() && !it.equals(displayName, ignoreCase = true) },
            code,
        ).filterNotNull().joinToString(" · ")
    }
}
