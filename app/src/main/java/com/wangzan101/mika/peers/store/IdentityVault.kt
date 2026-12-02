package com.wangzan101.mika.peers.store

import com.wangzan101.mika.core.workspace.AtomicFiles
import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.settings.KeyCipher
import java.io.File

/**
 * 本机好友身份的加密落盘：`files/peer/identity-v1.bin` = [KeyCipher] 加密后的 [Identity.serializeSecret]。
 * 私钥丢了就是身份丢了，所以写入先落盘再原子替换；文件在但解不开时报「身份不可用」，绝不静默换新。
 */
class IdentityVault(private val file: File, private val cipher: KeyCipher) {
    sealed interface State {
        data class Ready(val identity: Identity) : State

        /** 文件在但解不开（恢复到新手机、系统密钥库被清空）或写不进去：等用户「重置身份」（P3 再加「从备份恢复」）。 */
        data class Unreadable(val reason: String) : State
    }

    private var ready: Identity? = null

    /** 没有身份文件时生成并落盘；解不开时不缓存结果，下次再试（系统密钥库可能只是暂时不可用）。 */
    @Synchronized
    fun load(): State {
        ready?.let { return State.Ready(it) }
        return try {
            if (!file.exists()) {
                State.Ready(create())
            } else {
                State.Ready(Identity.fromSecret(cipher.decrypt(file.readBytes())).also { ready = it })
            }
        } catch (e: Exception) {
            State.Unreadable(e.javaClass.simpleName)
        }
    }

    /** 用户确认重置：旧文件改名留底（`.corrupt-<时间>`），再生成新身份。原有好友关系全部失效，界面上要先说明。 */
    @Synchronized
    fun reset(): Identity {
        if (file.exists()) {
            checkNotNull(AtomicFiles.quarantine(file, AtomicFiles.Quarantine.RenameCorrupt)) { "旧身份文件移不开" }
        }
        ready = null
        return create()
    }

    private fun create(): Identity {
        file.parentFile?.mkdirs()
        val identity = Identity.generate()
        AtomicFiles.write(file, cipher.encrypt(identity.serializeSecret()), durable = true)
        ready = identity
        return identity
    }
}
