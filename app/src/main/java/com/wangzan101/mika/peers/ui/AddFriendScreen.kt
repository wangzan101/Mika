package com.wangzan101.mika.peers.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.peer.pairing.BootstrapPayload
import com.wangzan101.mika.peer.pairing.HotspotEndpoint
import com.wangzan101.mika.peer.pairing.HotspotInfo
import com.wangzan101.mika.peer.pairing.TransportChoice
import com.wangzan101.mika.peer.pairing.TransportPlan
import com.wangzan101.mika.peer.pairing.parseIpv4
import com.wangzan101.mika.peers.NearbyDevice
import com.wangzan101.mika.peers.PeerNode
import com.wangzan101.mika.peers.hotspot.HotspotJoiner
import com.wangzan101.mika.peers.hotspot.LocalHotspotHost
import com.wangzan101.mika.peers.net.LanAddresses
import com.wangzan101.mika.peers.nfc.NfcPairing
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom

/**
 * 加好友：「碰一碰」（NFC，两台手机都打开这一页、背面贴在一起）与「附近」（同一 Wi-Fi 下打开这一页的 Mika）。
 * 页面打开期间好友服务一定在跑、处于配对模式；离开即退出配对模式，关掉临时热点、释放连入的网络。
 * 握手完成后整页换成核对安全码（[PairingScreen]）。
 */
@Composable
fun AddFriendScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val runtime = (context.applicationContext as MikaApp).peers
    val scope = rememberCoroutineScope()
    val node by runtime.node.collectAsState()
    val host = remember { LocalHotspotHost(context) }
    val joiner = remember { HotspotJoiner(context) }
    var hotspot by remember { mutableStateOf<Pair<HotspotInfo, HotspotEndpoint>?>(null) }
    var nfcStatus by remember { mutableStateOf<Int?>(null) }
    var nfcGeneration by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableStateOf(true) }

    DisposableEffect(Unit) {
        runtime.openAddFriend()
        onDispose {
            NfcPairing.current = null
            host.stop()
            joiner.release()
            runtime.closeAddFriend()
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, activity) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    resumed = true
                    activity?.let {
                        NfcPairing.preferService(it, true)
                        NfcPairing.dispatchTags(it, true)
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                    activity?.let {
                        NfcPairing.preferService(it, false)
                        NfcPairing.dispatchTags(it, false)
                    }
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            activity?.let {
                NfcPairing.preferService(it, false)
                NfcPairing.dispatchTags(it, false)
            }
        }
    }

    val current = node
    val running = current?.runningState?.collectAsState()?.value == true
    val pairing = current?.pairing?.collectAsState()?.value
    if (current != null && pairing != null) {
        PairingScreen(pairing, onClose = { current.dismissPairing() })
        return
    }

    val nfcAvailable = activity != null && NfcPairing.available(activity)
    val nfcOn = activity != null && NfcPairing.enabled(activity)

    // NFC 会话：节点在跑、页面在前台时建立；热点信息变了或上一次碰完之后换一个新会话（新的配对随机数）
    LaunchedEffect(current, running, hotspot, nfcGeneration, resumed, nfcOn) {
        NfcPairing.current = null
        val n = current?.takeIf { running } ?: return@LaunchedEffect
        if (activity == null || !nfcOn || !resumed) return@LaunchedEffect
        val me = BootstrapPayload(
            publicKey = n.publicKey,
            nonce = ByteArray(16).also(SecureRandom()::nextBytes),
            nickname = n.nickname,
            lan = LanAddresses.endpoints(n.port),
            hotspot = hotspot?.first,
            hotspotEndpoint = hotspot?.second,
        )
        val session = NfcPairing.Session(me) { peer ->
            scope.launch {
                val before = n.pairingsStarted.value
                nfcStatus = R.string.peers_add_nfc_connecting
                val status = connectAfterTap(n, me, peer, joiner)
                // 等配对开始：本方拨号的，握手已经完成；本方当服务端 / 开热点的，等对方连进来，15 秒没开始就算没连上
                val started = status == R.string.peers_add_nfc_connecting &&
                    withTimeoutOrNull(NFC_CONNECT_WAIT_MS) { n.pairingsStarted.first { it != before } } != null
                // 配对开始后由安全码页接手；这次碰一碰的状态到此为止，回到这一页时不再显示「正在连接」
                nfcStatus = when {
                    started -> null
                    status == null || status == R.string.peers_add_nfc_connecting -> R.string.peers_pair_failed_connect
                    else -> status
                }
                if (!started) nfcGeneration++   // 没连上：换一个新会话（新的配对随机数），可以再碰
            }
        }
        NfcPairing.current = session
        try {
            NfcPairing.cycleRoles(activity, session)
        } finally {
            // 离开前台、换会话、安全码页接手时：卡模拟不再拿这次的引导包回应对方
            if (NfcPairing.current === session) NfcPairing.current = null
        }
    }

    val hotspotPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
    fun startHotspot() {
        scope.launch {
            val info = runCatching { host.start() }.getOrNull()
            val address = info?.let { host.address() }
            val port = current?.port ?: -1
            if (info == null || address == null || port <= 0) {
                host.stop()
                Toast.makeText(context, R.string.peers_add_hotspot_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            hotspot = info to HotspotEndpoint(parseIpv4(address.hostAddress!!)!!, port)
            nfcStatus = R.string.peers_add_hotspot_on
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startHotspot() else Toast.makeText(context, R.string.peers_add_hotspot_permission, Toast.LENGTH_SHORT).show()
    }

    SubPage(stringResource(R.string.peers_add_friend), onBack) {
        if (!running) {
            GroupCard {
                ListRow(MikaIcons.Info, stringResource(R.string.peers_add_not_running), first = true)
            }
        }

        GroupLabel(stringResource(R.string.peers_add_nfc))
        GroupCard {
            when {
                !nfcAvailable -> ListRow(MikaIcons.Info, stringResource(R.string.peers_add_nfc_missing), first = true)
                !nfcOn -> ListRow(
                    MikaIcons.Info,
                    stringResource(R.string.peers_add_nfc_off),
                    first = true,
                    onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) } },
                ) { RowChevron() }
                else -> ListRow(
                    MikaIcons.Phone,
                    stringResource(R.string.peers_add_nfc_hint),
                    nfcStatus?.let { stringResource(it) },
                    first = true,
                    titleColor = MikaTheme.colors.ink,
                )
            }
            if (nfcAvailable && nfcOn) {
                ListRow(
                    MikaIcons.Globe,
                    stringResource(R.string.peers_add_hotspot),
                    if (hotspot != null) stringResource(R.string.peers_add_hotspot_on) else stringResource(R.string.peers_add_hotspot_hint),
                    onClick = if (hotspot != null || !running) null else ({
                        if (ContextCompat.checkSelfPermission(context, hotspotPermission) == PackageManager.PERMISSION_GRANTED) startHotspot()
                        else permissionLauncher.launch(hotspotPermission)
                    }),
                )
            }
        }

        GroupLabel(stringResource(R.string.peers_add_nearby))
        val nearby = current?.nearby?.collectAsState()?.value.orEmpty()
        GroupCard(note = stringResource(R.string.peers_add_nearby_hint)) {
            if (nearby.isEmpty()) {
                ListRow(MikaIcons.Search, stringResource(R.string.peers_add_searching), first = true)
            } else {
                nearby.forEachIndexed { index, device ->
                    ListRow(MikaIcons.Person, device.nickname, first = index == 0, onClick = {
                        scope.launch { pair(current, device, context) }
                    }) { RowChevron() }
                }
            }
        }
    }
}

private const val NFC_CONNECT_WAIT_MS = 15_000L

/** 往外层找 Activity（LocalContext 可能是包了一层的 ContextWrapper）。 */
private tailrec fun android.content.Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

private suspend fun pair(node: PeerNode?, device: NearbyDevice, context: android.content.Context) {
    val ok = node?.pairWith(device) == true
    if (!ok) Toast.makeText(context, R.string.peers_pair_failed_connect, Toast.LENGTH_SHORT).show()
}

/**
 * 碰到之后按传输方案连接：同网段 → 一方拨号、一方等；对方开着热点 → 先连入那个网络再拨；本方开着热点 → 等对方连入；
 * 都没有 → 提示开热点。返回要显示的状态文字；null 表示失败（换一个新会话，可以再碰）。
 */
private suspend fun connectAfterTap(node: PeerNode, me: BootstrapPayload, peer: BootstrapPayload, joiner: HotspotJoiner): Int? {
    val plan = TransportChoice.choose(me, peer)
    return when (plan) {
        TransportPlan.NeedHotspot -> R.string.peers_add_need_hotspot
        is TransportPlan.JoinHotspot -> {
            val network = runCatching { joiner.join(plan.hotspot) }.getOrNull() ?: return R.string.peers_add_hotspot_join_failed
            if (node.pairWithBootstrap(me, peer, plan, network.socketFactory)) R.string.peers_add_nfc_connecting else null
        }
        else -> if (node.pairWithBootstrap(me, peer, plan)) R.string.peers_add_nfc_connecting else null
    }
}
