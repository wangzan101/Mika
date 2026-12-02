package com.wangzan101.mika.peers

import android.content.Context
import com.wangzan101.mika.R
import com.wangzan101.mika.peers.store.FilePeerStore
import com.wangzan101.mika.peers.store.IdentityVault
import com.wangzan101.mika.peers.store.PeerPrefsMigration
import com.wangzan101.mika.settings.KeystoreKeyCipher
import java.io.File

/**
 * 好友功能在本进程里的唯一入口（[com.wangzan101.mika.MikaApp.peers] 持有）：身份与存储各只有一份。
 * P1 起链路、会话等也挂在这里。数据都在 `files/peer/`。
 */
class PeerRuntime(private val app: Context) {
    private val dir = File(app.filesDir, "peer")

    val vault = IdentityVault(File(dir, "identity-v1.bin"), KeystoreKeyCipher("mika-peer-identity"))

    /** 首次取用时顺带把旧版 SharedPreferences 里的数据迁过来（失败则保留旧数据，下次启动再迁）。 */
    val store: FilePeerStore by lazy {
        FilePeerStore(dir, chiefPersona = { app.getString(R.string.agents_chief_persona) }).also { store ->
            runCatching {
                PeerPrefsMigration.migrate(app.getSharedPreferences(PeerPrefsMigration.PREFS, Context.MODE_PRIVATE), store)
            }
        }
    }

    /** 读身份（首次会生成并落盘）：有文件 IO 与密钥库解密，不要在主线程调。 */
    fun identity(): IdentityVault.State = vault.load()
}
