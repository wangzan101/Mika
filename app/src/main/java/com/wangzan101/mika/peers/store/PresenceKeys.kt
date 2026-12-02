package com.wangzan101.mika.peers.store

import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.peer.presence.PresenceTag
import com.wangzan101.mika.settings.KeyCipher
import java.io.File
import java.security.SecureRandom

/**
 * 本机的在线标签密钥：32 字节随机，加密存在 `files/peer/presence-v1.bin`，随名片交给好友。
 * 删好友时 [rotate]：被删的一方再也认不出本机的广播，其余好友在下次连上时随名片拿到新密钥。
 * 它不是身份——读不出来就换一把新的（好友下次交换名片时更新），不需要用户处理。
 */
class PresenceKeys(private val file: File, private val cipher: KeyCipher, private val random: SecureRandom = SecureRandom()) {
    private var cached: ByteArray? = null

    @Synchronized
    fun current(): ByteArray {
        cached?.let { return it.copyOf() }
        val key = runCatching { cipher.decrypt(file.readBytes()) }.getOrNull()?.takeIf { it.size == PresenceTag.KEY_BYTES }
            ?: create()
        cached = key
        return key.copyOf()
    }

    @Synchronized
    fun rotate(): ByteArray {
        cached = null
        return create().also { cached = it }.copyOf()
    }

    private fun create(): ByteArray {
        val key = ByteArray(PresenceTag.KEY_BYTES).also(random::nextBytes)
        file.parentFile?.mkdirs()
        AtomicFiles.write(file, cipher.encrypt(key), durable = true)
        return key
    }
}
