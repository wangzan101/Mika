package com.wangzan101.mika.peers.nfc

import android.app.Activity
import android.content.ComponentName
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.cardemulation.CardEmulation
import android.nfc.tech.IsoDep
import android.os.Bundle
import android.util.Log
import com.wangzan101.mika.peer.pairing.ApduProtocol
import com.wangzan101.mika.peer.pairing.BootstrapPayload
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlin.random.Random
import java.util.concurrent.atomic.AtomicBoolean

/**
 * NFC 碰一碰：一台手机当卡（[PairingApduService]，系统按 AID 把 APDU 转给它），另一台开 Reader Mode 去读，
 * 一次触碰里双向交换引导包（[ApduProtocol]）。开着 Reader Mode 的手机不当卡，所以加好友页上两台手机都在
 * 「开读卡 → 关读卡」之间随机交替（[cycleRoles]），总有一刻一台在读、一台在当卡。
 *
 * 只在加好友页打开期间存在会话（[current]）；没有会话时卡模拟服务回「找不到」，与没装 Mika 一样。
 */
object NfcPairing {
    /** 一次加好友页上的 NFC 会话：本方引导包与拿到对方引导包后的回调（只回调一次）。 */
    class Session(myPayload: BootstrapPayload, private val onPeer: (BootstrapPayload) -> Unit) {
        val myBytes: ByteArray = myPayload.encode()
        private val delivered = AtomicBoolean(false)
        val card = ApduProtocol.Card(myBytes) { bytes -> deliver(bytes) }

        @Volatile
        var busy = false

        fun deliver(bytes: ByteArray) {
            val payload = runCatching { BootstrapPayload.decode(bytes) }.getOrNull() ?: return
            if (delivered.compareAndSet(false, true)) onPeer(payload)
        }

        /** 读方：选卡、写入本方的包、读回对方的包。拿开太快、对方不在加好友页都只是这次没成，换下一次碰。 */
        fun read(tag: Tag) {
            val iso = IsoDep.get(tag) ?: return
            busy = true
            try {
                iso.connect()
                iso.timeout = 3_000
                deliver(ApduProtocol.Reader(myBytes).exchange { apdu -> iso.transceive(apdu) })
            } catch (e: Exception) {
                Log.d(TAG, "tap exchange failed: ${e.javaClass.simpleName}")
            } finally {
                runCatching { iso.close() }
                busy = false
            }
        }
    }

    @Volatile
    var current: Session? = null

    fun available(activity: Activity): Boolean = NfcAdapter.getDefaultAdapter(activity) != null

    fun enabled(activity: Activity): Boolean = NfcAdapter.getDefaultAdapter(activity)?.isEnabled == true

    /** 页面在前台时让本 App 优先接这个 AID（同一 AID 有多个 App 注册时也落到 Mika）。 */
    fun preferService(activity: Activity, on: Boolean) {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return
        runCatching {
            val emulation = CardEmulation.getInstance(adapter)
            if (on) emulation.setPreferredService(activity, ComponentName(activity, PairingApduService::class.java))
            else emulation.unsetPreferredService(activity)
        }
    }

    /**
     * 在「开读卡 → 关读卡」之间随机交替（各 400–900 毫秒），直到协程取消。正在读的时候不关。
     * 必须在主线程、页面在前台时调用（Reader Mode 绑定当前 Activity）。
     */
    suspend fun cycleRoles(activity: Activity, session: Session) {
        val adapter = NfcAdapter.getDefaultAdapter(activity) ?: return
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
        val extras = Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 250) }
        try {
            while (coroutineContext.isActive) {
                runCatching { adapter.enableReaderMode(activity, { tag -> session.read(tag) }, flags, extras) }
                delay(Random.nextLong(400, 900))
                while (session.busy) delay(100)
                runCatching { adapter.disableReaderMode(activity) }
                delay(Random.nextLong(400, 900))
            }
        } finally {
            runCatching { adapter.disableReaderMode(activity) }
        }
    }

    private const val TAG = "MikaPeerNfc"
}
