package com.wangzan101.mika.peers.net

import java.net.InetAddress

/**
 * 局域网发现（安卓上是 `NsdManager`，服务类型 `_mika._tcp`；测试里用内存实现）。
 * 两种广播：常驻的匿名在线实例（TXT 只有 `v`、随机数 `n`、标签 `h`），和只在「加好友 › 附近」页打开期间的配对实例
 * （`m=pair`、昵称 `nm`）。实现负责把发现到的实例解析成地址与端口再回调。
 */
interface Discovery {
    /** 注册一个实例；同名的先注销。 */
    fun register(ad: ServiceAd)
    fun unregister(name: String)

    /** 开始发现；重复调用只保留最后一个监听者。 */
    fun startDiscovery(listener: DiscoveryListener)
    fun stopDiscovery()
}

interface DiscoveryListener {
    fun found(service: FoundService)
    fun lost(name: String)
}

data class ServiceAd(val name: String, val port: Int, val txt: Map<String, String>)

data class FoundService(val name: String, val host: InetAddress, val port: Int, val txt: Map<String, String>)

/** TXT 的键与取值。 */
object DiscoveryTxt {
    const val SERVICE_TYPE = "_mika._tcp"
    const val VERSION = "v"
    const val MODE = "m"
    const val MODE_PAIR = "pair"
    const val NICKNAME = "nm"
    const val NONCE = "n"
    const val TAG = "h"
    /** 配对实例里的昵称最多这么多个字符（TXT 记录要短）。 */
    const val MAX_NICKNAME = 20
}
