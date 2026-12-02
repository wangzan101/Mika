package com.wangzan101.mika.peers.nfc

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import com.wangzan101.mika.peer.pairing.ApduProtocol

/**
 * NFC 卡模拟：系统把选中本 AID（`F04D494B415031`）的 APDU 交给这里。只在加好友页打开期间有会话时应答，
 * 否则回「找不到」，与没装 Mika 一样。在主线程上跑，只做内存里的状态机，立刻返回。
 */
class PairingApduService : HostApduService() {
    override fun processCommandApdu(apdu: ByteArray, extras: Bundle?): ByteArray =
        NfcPairing.current?.card?.handle(apdu) ?: ApduProtocol.SW_NOT_FOUND

    override fun onDeactivated(reason: Int) {
        NfcPairing.current?.card?.reset()
    }
}
