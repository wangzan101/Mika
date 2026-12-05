package com.wangzan101.mika.calls

import android.os.Build

/**
 * 运营商电话音频的机型兼容。App 进程和内置助手(shell)进程都按同一份 [Build] 判断,两边结论一致。
 *
 * 华为 / 荣耀(EMUI、HarmonyOS):通话中把手机麦克风静音(Telecom setMuted)后,系统把整条上行都静掉,
 * 连 AI 注入的音频也发不出去,对方整通电话听不到任何声音。这些机型上:
 * - 不静音手机麦克风(代价:AI 通话期间手机周围的声音也会进上行,对方可能听到);
 * - VOICE_COMMUNICATION 播放轨报的实际设备是听筒(TYPE_BUILTIN_EARPIECE)而不是 TYPE_TELEPHONY,但声音确实进了上行;
 * - 播放轨空闲一会儿会被 HAL 以 AudioTrack_Buffer_Timeout 关掉,两句之间要垫静音;
 * - 路由建立、IN_CALL 模式切换都比其它机型慢。
 * 其它机型行为不变。
 */
object CallAudioCompat {
    /** 当前设备是否按华为系处理。 */
    val keepHandsetMicOpen: Boolean by lazy { isHuaweiFamily(Build.MANUFACTURER, Build.BRAND) }

    internal fun isHuaweiFamily(manufacturer: String?, brand: String?): Boolean =
        listOf(manufacturer, brand).any { it != null && (it.equals("HUAWEI", ignoreCase = true) || it.equals("HONOR", ignoreCase = true)) }
}
