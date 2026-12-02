package com.wangzan101.mika.peers

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ConversationSettings
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.peer.identity.IdentityId
import com.wangzan101.mika.peer.session.EndReason
import com.wangzan101.mika.peer.session.PeerSession
import com.wangzan101.mika.peer.wire.Envelope
import com.wangzan101.mika.peer.wire.MessageTypes
import com.wangzan101.mika.peers.session.PeerChannel
import com.wangzan101.mika.peers.session.PeerSessionHub
import com.wangzan101.mika.peers.session.PeerSessionNotifications
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.peers.net.PeerNsd
import com.wangzan101.mika.peers.store.FilePeerStore
import com.wangzan101.mika.peers.store.IdentityVault
import com.wangzan101.mika.peers.store.PeerPrefsMigration
import com.wangzan101.mika.peers.store.PresenceKeys
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.KeystoreKeyCipher
import com.wangzan101.mika.settings.MikaPause
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 好友功能在本进程里的唯一入口（[com.wangzan101.mika.MikaApp.peers] 持有）：身份、存储、在线标签密钥、网络节点各一份。
 * 数据都在 `files/peer/`。网络只在 [PeerService] 运行期间开着，何时开由 [shouldRun] 决定、[sync] 执行。
 */
class PeerRuntime(private val app: Context) {
    private val dir = File(app.filesDir, "peer")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val vault = IdentityVault(File(dir, "identity-v1.bin"), KeystoreKeyCipher("mika-peer-identity"))

    val presenceKeys: PresenceKeys by lazy { PresenceKeys(File(dir, "presence-v1.bin"), KeystoreKeyCipher("mika-peer-presence")) }

    /** 首次取用时顺带把旧版 SharedPreferences 里的数据迁过来（失败则保留旧数据，下次启动再迁）。 */
    val store: FilePeerStore by lazy {
        FilePeerStore(dir, chiefPersona = { app.getString(R.string.agents_chief_persona) }, defaultNickname = ::deviceName).also { store ->
            runCatching {
                PeerPrefsMigration.migrate(app.getSharedPreferences(PeerPrefsMigration.PREFS, Context.MODE_PRIVATE), store)
            }
        }
    }

    private val nsd by lazy { PeerNsd(app) }

    /** 会话中心（主人侧受理与执行、发起方的记录）。进程里一份；第一次用到时恢复队列并开始计时。 */
    val sessions: PeerSessionHub by lazy {
        PeerSessionHub(store, dir, SessionEnv(), scope).also { it.start() }
    }

    /** 任务服务里的「好友」渠道：好友运行的结果、提问经它发给好友。 */
    val channel: PeerChannel by lazy { PeerChannel({ sessions }, { friend -> _node.value?.online?.value?.contains(friend) == true }) }

    private inner class SessionEnv : PeerSessionHub.Env {
        override suspend fun send(friend: IdentityId, e: Envelope): Boolean {
            val link = _node.value?.links?.get(friend) ?: return false
            return if (MessageTypes.needsAck(e.t)) link.request(e) != null else runCatching { link.send(e) }.isSuccess
        }

        override fun online(friend: IdentityId): Boolean = _node.value?.online?.value?.contains(friend) == true

        override fun accepting(): Boolean {
            val flags = FeatureFlags.get(app)
            return flags.peers() && !flags.quitRequested() && !MikaPause.get(app).paused()
        }

        override fun language(): String = AppLanguage.resolved(app).tag ?: java.util.Locale.getDefault().toLanguageTag()

        /** 好友运行的独立网页配置还没做：先不给网页能力（见 PeerRunPolicy.of）。 */
        override fun isolatedWeb(): Boolean = false

        override fun newConversation(title: String, model: ModelChoice?): String {
            val store = ConversationStore.shared(app)
            val id = store.newConversation()
            store.rename(id, title)
            if (model != null) store.setSettings(id, ConversationSettings(main = model))
            return id
        }

        override fun startTask(peer: ChannelPeer, msgId: String, text: String) = TaskService.startPeer(app, peer, msgId, text)

        override fun stopThread(peer: ChannelPeer) {
            TaskService.stopChannelThread(app, peer)
        }

        override suspend fun answer(conversationId: String, askId: String, text: String): Boolean =
            (app as MikaApp).taskState.run(conversationId)?.answerFromChannel(text, askId) == true

        override fun changed(sessions: List<PeerSession>) {
            PeerSessionNotifications.update(app, sessions)
        }
    }

    private val _node = MutableStateFlow<PeerNode?>(null)
    /** 网络节点；服务没开时为 null。 */
    val node: StateFlow<PeerNode?> = _node.asStateFlow()

    private val _addFriendOpen = MutableStateFlow(false)

    init {
        // 暂停 Mika、完全退出的变化都重新对一遍：暂停期间不接受任何好友连接，正在替好友办的事也结束
        scope.launch {
            combine(MikaPause.get(app).state, FeatureFlags.get(app).quitChanges()) { _, _ -> }.drop(1).collect {
                val flags = FeatureFlags.get(app)
                if (MikaPause.get(app).paused() || flags.quitRequested()) runCatching { sessions.endAllIncoming(EndReason.OWNER_PAUSED) }
                sync()
            }
        }
    }

    /** 还没设昵称时名片上的名字：系统设置里的设备名称（如「Xiaomi 17 Max」，用户改过就是改后的），取不到再用型号。 */
    private fun deviceName(): String =
        runCatching { Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?: Build.MODEL?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Mika"

    /** 读身份（首次会生成并落盘）：有文件 IO 与密钥库解密，不要在主线程调。 */
    fun identity(): IdentityVault.State = vault.load()

    /** 好友服务该不该开：功能开关开、没退出、没暂停、「让好友找到我」开着，并且有好友或「加好友」页正开着。 */
    fun shouldRun(): Boolean {
        val flags = FeatureFlags.get(app)
        if (!flags.peers() || flags.quitRequested() || MikaPause.get(app).paused()) return false
        if (!store.profile.value.discoverable) return false
        return _addFriendOpen.value || store.listContacts().isNotEmpty()
    }

    /** 按 [shouldRun] 开或停前台服务。 */
    fun sync() {
        val intent = Intent(app, PeerService::class.java)
        if (shouldRun()) runCatching { app.startForegroundService(intent) } else runCatching { app.stopService(intent) }
    }

    /** [PeerService] 进前台后调：在 IO 线程读身份、起节点；身份不可用就失败（服务随之停掉）。 */
    fun startNetworking(done: (Boolean) -> Unit) {
        scope.launch {
            val ok = runCatching {
                val identity = (identity() as? IdentityVault.State.Ready)?.identity ?: return@runCatching false
                val node = synchronized(this@PeerRuntime) {
                    _node.value ?: PeerNode(identity, store, presenceKeys, nsd, scope,
                        sessionMessages = { friend, e -> sessions.onMessage(friend, e) }).also { _node.value = it }
                }
                sessions   // 恢复排队、开始计时（租约到期、空闲超时）
                node.start()
                if (_addFriendOpen.value) node.enterPairingMode()
                true
            }.getOrDefault(false)
            withContext(Dispatchers.Main) { done(ok) }
        }
    }

    /** 服务停止时调：断开全部链路、停止广播与发现。 */
    fun stopNetworking() {
        runCatching { _node.value?.stop() }
    }

    /** 「加好友」页打开：确保服务在跑，节点进入配对模式。 */
    fun openAddFriend() {
        _addFriendOpen.value = true
        _node.value?.takeIf { it.running }?.enterPairingMode()
        sync()
    }

    fun closeAddFriend() {
        _addFriendOpen.value = false
        _node.value?.leavePairingMode()
        sync()
    }

    fun setDiscoverable(on: Boolean) {
        store.setDiscoverable(on)
        sync()
    }

    /** 改了昵称或 agent：推新名片给在线好友。 */
    fun profileChanged() {
        _node.value?.pushCard()
    }

    /** 改了、撤销了给好友的授权：用到旧授权的会话结束，新名片（带各自的授权副本）推给在线好友。 */
    suspend fun grantsChanged() {
        runCatching { sessions.onGrantsChanged() }
        _node.value?.pushCard()
    }

    /** 删好友（撤销授权、断开、换在线标签密钥）；最后一位好友删掉后服务随之停。 */
    suspend fun unfriend(friend: IdentityId) {
        runCatching { sessions.onUnfriend(friend) }
        val node = _node.value
        if (node != null && node.running) {
            node.unfriend(friend)
        } else {
            store.deleteContact(friend)
            presenceKeys.rotate()
        }
        sync()
    }

    /** 重置身份之后：旧节点用的是旧身份，停掉丢弃，按新身份重起。 */
    fun identityReset() {
        synchronized(this) {
            _node.value?.stop()
            _node.value = null
        }
        sync()
    }
}
