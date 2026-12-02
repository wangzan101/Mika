package com.wangzan101.mika.peers.hotspot

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.wangzan101.mika.peer.pairing.HotspotInfo
import com.wangzan101.mika.peers.net.LanAddresses
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.Inet4Address
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class HotspotFailed(val reason: Int) : Exception("local-only hotspot failed: $reason")
class HotspotJoinFailed : Exception("joining the hotspot failed or was declined")

/**
 * 碰一碰后两台手机没有共同网络时的兜底：一方开系统临时热点（SSID / 口令由系统生成，App 不能指定），
 * 信息随 NFC 引导包交给对方。部分机型开热点时本机 Wi-Fi 会断开（不能同时连 Wi-Fi 与开热点）。
 * 权限：安卓 13+ 要「附近的设备」，10–12 要精确位置且定位开着。
 */
class LocalHotspotHost(context: Context) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    /** 开热点之前已有的地址：开好后在新出现的地址里找热点地址（[address]）。 */
    private var before: List<LanAddresses.Address> = emptyList()

    suspend fun start(): HotspotInfo {
        before = LanAddresses.current()
        return open()
    }

    private suspend fun open(): HotspotInfo = suspendCancellableCoroutine { cont ->
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    val info = runCatching { info(r) }.getOrNull()
                    if (info == null) {
                        r.close()
                        reservation = null
                        if (cont.isActive) cont.resumeWithException(HotspotFailed(-1))
                    } else if (cont.isActive) {
                        cont.resume(info)
                    }
                }

                override fun onStopped() {
                    reservation = null
                }

                override fun onFailed(reason: Int) {
                    if (cont.isActive) cont.resumeWithException(HotspotFailed(reason))
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: SecurityException) {
            if (cont.isActive) cont.resumeWithException(e)
        }
        cont.invokeOnCancellation { stop() }
    }

    fun stop() {
        runCatching { reservation?.close() }
        reservation = null
    }

    /**
     * 本机在热点上的地址：[start] 之后新出现的地址（见 [LanAddresses.hotspotAddress]；接口名各家不同，小米系是 wlan1），
     * 地址分配可能比「热点已开」晚一点，最多等 [timeoutMs]。
     */
    suspend fun address(timeoutMs: Long = 5_000): Inet4Address? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            LanAddresses.hotspotAddress(before, LanAddresses.current())?.let { return it.ip }
            delay(200)
        }
        return null
    }

    private fun info(r: WifiManager.LocalOnlyHotspotReservation): HotspotInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val c = r.softApConfiguration
            val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                c.wifiSsid?.toString().orEmpty().removeSurrounding("\"")
            } else {
                @Suppress("DEPRECATION")
                c.ssid.orEmpty()
            }
            HotspotInfo(ssid, c.passphrase.orEmpty(), wpa3 = c.securityType == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE)
        } else {
            @Suppress("DEPRECATION")
            val c = r.wifiConfiguration!!
            @Suppress("DEPRECATION")
            HotspotInfo(c.SSID.removeSurrounding("\""), c.preSharedKey.removeSurrounding("\""), wpa3 = false)
        }
}

/**
 * 连入对方的临时热点：系统弹窗请用户确认（不需要位置权限）；只在这个 [Network] 上建连接（用它的 socketFactory），
 * 不改默认网络，本机照常用自己的流量上网。用完 [release]。
 */
class HotspotJoiner(context: Context) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    suspend fun join(h: HotspotInfo, timeoutMs: Int = 30_000): Network = suspendCancellableCoroutine { cont ->
        release()
        val spec = WifiNetworkSpecifier.Builder().setSsid(h.ssid)
            .apply { if (h.wpa3) setWpa3Passphrase(h.passphrase) else setWpa2Passphrase(h.passphrase) }
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (cont.isActive) cont.resume(network)
            }

            override fun onUnavailable() {
                if (cont.isActive) cont.resumeWithException(HotspotJoinFailed())
            }
        }
        callback = cb
        try {
            cm.requestNetwork(request, cb, timeoutMs)
        } catch (e: Exception) {
            callback = null
            if (cont.isActive) cont.resumeWithException(e)
        }
        cont.invokeOnCancellation { release() }
    }

    fun release() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
    }
}
