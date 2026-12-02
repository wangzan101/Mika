package com.wangzan101.mika.peers.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * 用系统 `NsdManager`（mDNS / DNS-SD）实现的局域网发现，服务类型 `_mika._tcp`。
 * - 注册：每个实例一个 RegistrationListener，同名的先注销；
 * - 发现：找到的实例**串行**解析（系统同一时刻只解析一个，否则 FAILURE_ALREADY_ACTIVE），解析出地址、端口与 TXT 再回调；
 * - 所有回调都可能在任意线程，[DiscoveryListener] 自己保证线程安全（PeerNode 用并发容器与 StateFlow）。
 */
class PeerNsd(context: Context) : Discovery {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private val registrations = ConcurrentHashMap<String, NsdManager.RegistrationListener>()
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    @Volatile
    private var listener: DiscoveryListener? = null
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    override fun register(ad: ServiceAd) {
        unregister(ad.name)
        val info = NsdServiceInfo().apply {
            serviceName = ad.name
            serviceType = DiscoveryTxt.SERVICE_TYPE
            port = ad.port
            ad.txt.forEach { (k, v) -> setAttribute(k, v) }
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                registrations.remove(ad.name, this)
                Log.w(TAG, "register failed: $error")
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        }
        registrations[ad.name] = l
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure {
            registrations.remove(ad.name, l)
            Log.w(TAG, "register threw", it)
        }
    }

    override fun unregister(name: String) {
        registrations.remove(name)?.let { l -> runCatching { nsd.unregisterService(l) } }
    }

    @Synchronized
    override fun startDiscovery(listener: DiscoveryListener) {
        stopDiscovery()
        this.listener = listener
        val dl = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "discovery failed: $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceType?.startsWith(DiscoveryTxt.SERVICE_TYPE) == true) enqueue(info)
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                this@PeerNsd.listener?.lost(info.serviceName)
            }
        }
        discoveryListener = dl
        runCatching { nsd.discoverServices(DiscoveryTxt.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, dl) }
            .onFailure { Log.w(TAG, "discoverServices threw", it) }
    }

    @Synchronized
    override fun stopDiscovery() {
        discoveryListener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discoveryListener = null
        listener = null
        queue.clear()
    }

    /** 注销本对象登记过的全部实例（停服务时）。 */
    fun unregisterAll() {
        registrations.keys.toList().forEach(::unregister)
    }

    @Synchronized
    private fun enqueue(info: NsdServiceInfo) {
        if (queue.none { it.serviceName == info.serviceName }) queue.addLast(info)
        if (!resolving) resolveNext()
    }

    @Synchronized
    private fun resolveNext() {
        val next = queue.removeFirstOrNull()
        if (next == null) {
            resolving = false
            return
        }
        resolving = true
        @Suppress("DEPRECATION")
        runCatching {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = done()
                override fun onServiceResolved(info: NsdServiceInfo) {
                    deliver(info)
                    done()
                }
            })
        }.onFailure { done() }
    }

    private fun done() = synchronized(this) {
        resolving = false
        resolveNext()
    }

    private fun deliver(info: NsdServiceInfo) {
        val all = addressesOf(info)
        val host = all.firstOrNull { it is java.net.Inet4Address } ?: all.firstOrNull() ?: return
        val txt = info.attributes.orEmpty().mapNotNull { (k, v) -> v?.let { k to String(it, Charsets.UTF_8) } }.toMap()
        listener?.found(FoundService(info.serviceName, host, info.port, txt, all))
    }

    /** 解析到的全部地址（安卓 14 起有多个，之前只有一个）。拨号优先 IPv4，认人时全部比对。 */
    private fun addressesOf(info: NsdServiceInfo): List<InetAddress> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            listOfNotNull(info.host)
        }

    private companion object {
        const val TAG = "MikaPeerNsd"
    }
}
