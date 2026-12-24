package com.wangzan101.mika.cap.phone.a11y

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.core.device.access.AppAccessPolicy
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.DEFAULT_SWIPE_MS
import com.wangzan101.mika.core.screen.uistate.DOUBLE_TAP_GAP_MS
import com.wangzan101.mika.core.screen.uistate.ScreenCheck
import com.wangzan101.mika.core.screen.uistate.ScreenEvent
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.ScreenState
import com.wangzan101.mika.core.screen.uistate.SystemAction
import com.wangzan101.mika.core.screen.uistate.SystemActionResult
import com.wangzan101.mika.core.screen.uistate.UiElement
import com.wangzan101.mika.settings.AppAccessStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Standalone Accessibility-only [ScreenPort] operating directly on [Display.DEFAULT_DISPLAY].
 * Used automatically when Mika's built-in shell helper (ADB / Wireless Debugging) is not connected
 * but [ScreenAccessibility] is enabled — inspired by OpenPhoneUse's zero-ADB AccessibilityDeviceController.
 *
 * When the built-in shell helper IS connected, Mika continues using [AndroidScreen] + its hidden virtual display.
 */
internal class AccessibilityOnlyScreen(
    private val context: Context,
    private val a11y: ScreenAccessibility,
    private val metrics: DisplayMetrics,
    override val appAccess: AppAccessStore,
    private val directSystemAction: suspend (SystemAction) -> SystemActionResult,
) : ScreenPort {
    private val snapCounter = AtomicLong(1L)
    private val changeGate = EventChangeGate(debounceMs = 280L, maxWaitMs = 1_800L)
    private val twoBrain = TwoBrainPolicy(maxStuckAttempts = 2)
    @Volatile private var lastSnapshotId: String = "a11y-0"
    @Volatile private var lastEntries: Map<String, NodeEntry> = emptyMap()
    @Volatile private var lastProtected: Boolean = false
    @Volatile private var lastCompactTree: CompactTreeSerializer.CompactTree? = null

    private fun liveService(): ScreenAccessibility? = (ScreenAccessibility.instance.value ?: a11y)?.also {
        ScreenGlowOverlay.pulse(it)
    }

    private fun readNow(register: Boolean): ScreenSnapshot {
        val svc = liveService() ?: return ScreenSnapshot(
            snapshotId = lastSnapshotId,
            packageName = null,
            elements = emptyList(),
            width = metrics.widthPixels,
            height = metrics.heightPixels,
            hasWindow = false,
        )
        val windows = svc.windowsOn(Display.DEFAULT_DISPLAY)
        val read = ScreenReader.read(windows, metrics.widthPixels, metrics.heightPixels)
        val elements = read.entries.map { it.element }
        val compact = CompactTreeSerializer.serialize(read.topPackage, elements)
        val sid = if (register) "a11y-${snapCounter.incrementAndGet()}" else lastSnapshotId
        if (register) {
            lastSnapshotId = sid
            lastEntries = read.entries.associateBy { it.element.ref }
            lastCompactTree = compact
            changeGate.hasChanged(compact.treeHash)
        }
        val pkg = read.topPackage
        return ScreenSnapshot(
            snapshotId = sid,
            packageName = pkg,
            elements = elements,
            width = metrics.widthPixels,
            height = metrics.heightPixels,
            protected = lastProtected,
            hasWindow = read.anyAppWindow,
            unreadableApp = if (!read.hasAppWindow && read.anyAppWindow) pkg else null,
            windows = read.windows,
        )
    }

    override suspend fun snapshot(): ScreenSnapshot = withContext(Dispatchers.IO) { readNow(register = true) }

    override suspend fun peek(): ScreenSnapshot = withContext(Dispatchers.IO) { readNow(register = false) }

    override suspend fun screenshotPng(): ByteArray? = withContext(Dispatchers.IO) {
        val svc = liveService() ?: return@withContext null
        ScreenGlowOverlay.setTemporarilyHidden(true)
        delay(32L)
        val shot = try {
            svc.takeMainScreenshot()
        } finally {
            ScreenGlowOverlay.setTemporarilyHidden(false)
        }
        when (shot) {
            is ScreenAccessibility.MainShot.Ok -> {
                lastProtected = false
                try {
                    ByteArrayOutputStream().use { out ->
                        shot.bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                        out.toByteArray()
                    }
                } finally {
                    shot.bitmap.recycle()
                }
            }
            ScreenAccessibility.MainShot.Secure -> {
                lastProtected = true
                null
            }
            is ScreenAccessibility.MainShot.Failed -> null
        }
    }

    override suspend fun isProtected(): Boolean = lastProtected

    override suspend fun checkScreen(): ScreenCheck = withContext(Dispatchers.IO) {
        val snap = peek()
        val state = when {
            snap.protected -> ScreenState.PROTECTED
            !snap.hasWindow || snap.elements.isEmpty() -> ScreenState.BLANK
            else -> ScreenState.NORMAL
        }
        ScreenCheck(
            state = state,
            currentApp = snap.packageName,
            needsHuman = snap.protected,
        )
    }

    private fun resolveEntry(ref: String, snapshotId: String): NodeEntry? {
        if (snapshotId.isNotEmpty() && snapshotId != lastSnapshotId) return null
        return lastEntries[ref]
    }

    private fun performClickableAncestor(node: AccessibilityNodeInfo, action: Int): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.performAction(action)) return true
            cur = cur.parent
            depth++
        }
        return false
    }

    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = withContext(Dispatchers.IO) {
        val entry = resolveEntry(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
        if (entry.node.refresh() && performClickableAncestor(entry.node, AccessibilityNodeInfo.ACTION_CLICK)) {
            return@withContext ActionResult.Ok()
        }
        tapXY(entry.element.centerX, entry.element.centerY)
    }

    override suspend fun tapXY(x: Int, y: Int): ActionResult = withContext(Dispatchers.IO) {
        val svc = liveService() ?: return@withContext ActionResult.Failed("accessibility_unavailable")
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        if (svc.gesture(Display.DEFAULT_DISPLAY, path, 60L)) ActionResult.Ok() else ActionResult.Failed("gesture_failed")
    }

    override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = withContext(Dispatchers.IO) {
        val entry = resolveEntry(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
        doubleTapXY(entry.element.centerX, entry.element.centerY)
    }

    override suspend fun doubleTapXY(x: Int, y: Int): ActionResult = withContext(Dispatchers.IO) {
        val svc = liveService() ?: return@withContext ActionResult.Failed("accessibility_unavailable")
        if (svc.taps(Display.DEFAULT_DISPLAY, x.toFloat(), y.toFloat(), count = 2, holdMs = 40L, gapMs = DOUBLE_TAP_GAP_MS)) {
            ActionResult.Ok()
        } else {
            ActionResult.Failed("gesture_failed")
        }
    }

    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult = withContext(Dispatchers.IO) {
        val entry = resolveEntry(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
        if (entry.node.refresh() && performClickableAncestor(entry.node, AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
            return@withContext ActionResult.Ok()
        }
        longPressXY(entry.element.centerX, entry.element.centerY, holdMs)
    }

    override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult = withContext(Dispatchers.IO) {
        val svc = liveService() ?: return@withContext ActionResult.Failed("accessibility_unavailable")
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        if (svc.gesture(Display.DEFAULT_DISPLAY, path, holdMs.coerceIn(400L, 3_000L))) {
            ActionResult.Ok()
        } else {
            ActionResult.Failed("gesture_failed")
        }
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = withContext(Dispatchers.IO) {
        val svc = liveService() ?: return@withContext ActionResult.Failed("accessibility_unavailable")
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        if (svc.gesture(Display.DEFAULT_DISPLAY, path, durationMs.coerceIn(80L, 2_000L))) {
            ActionResult.Ok()
        } else {
            ActionResult.Failed("gesture_failed")
        }
    }

    override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult = withContext(Dispatchers.IO) {
        val svc = liveService() ?: return@withContext ActionResult.Failed("accessibility_unavailable")
        val built = paths.mapNotNull { pts ->
            if (pts.isEmpty()) return@mapNotNull null
            Path().apply {
                moveTo(pts.first().first.toFloat(), pts.first().second.toFloat())
                pts.drop(1).forEach { (x, y) -> lineTo(x.toFloat(), y.toFloat()) }
            }
        }
        if (built.isEmpty()) return@withContext ActionResult.Failed("invalid_gesture")
        if (svc.gesture(Display.DEFAULT_DISPLAY, built, durationMs.coerceIn(60L, 3_000L))) {
            ActionResult.Ok()
        } else {
            ActionResult.Failed("gesture_failed")
        }
    }

    private fun findFocusedEditable(): AccessibilityNodeInfo? {
        val svc = liveService() ?: return null
        val root = svc.windowsOn(Display.DEFAULT_DISPLAY)
            .sortedByDescending { it.layer }
            .firstNotNullOfOrNull { it.root }
            ?: return null
        return root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        // Clipboard paste fallback for apps that ignore ACTION_SET_TEXT
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
        val previous = runCatching { cm.primaryClip }.getOrNull()
        return try {
            cm.setPrimaryClip(ClipData.newPlainText("mika", text))
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } finally {
            previous?.let { runCatching { cm.setPrimaryClip(it) } }
        }
    }

    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult = withContext(Dispatchers.IO) {
        val node = if (ref != null && snapshotId != null) {
            resolveEntry(ref, snapshotId)?.node?.takeIf { it.refresh() }
                ?: return@withContext ActionResult.Failed("ref_expired")
        } else {
            findFocusedEditable() ?: return@withContext ActionResult.Failed("no_focused_input")
        }
        if (setNodeText(node, text)) ActionResult.Ok() else ActionResult.Failed("set_text_failed")
    }

    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult =
        typeText(ref, snapshotId, "")

    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult = withContext(Dispatchers.IO) {
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (ref != null && snapshotId != null) {
            val entry = resolveEntry(ref, snapshotId) ?: return@withContext ActionResult.Failed("ref_expired")
            if (entry.node.refresh() && performClickableAncestor(entry.node, action)) {
                return@withContext ActionResult.Ok()
            }
        } else {
            val svc = liveService()
            val scrollable = lastEntries.values.firstOrNull { it.element.scrollable }?.node
            if (svc != null && scrollable != null && scrollable.refresh() && scrollable.performAction(action)) {
                return@withContext ActionResult.Ok()
            }
        }
        val cx = metrics.widthPixels / 2
        val startY = if (down) (metrics.heightPixels * 0.72f).toInt() else (metrics.heightPixels * 0.28f).toInt()
        val endY = if (down) (metrics.heightPixels * 0.28f).toInt() else (metrics.heightPixels * 0.72f).toInt()
        swipe(cx, startY, cx, endY, DEFAULT_SWIPE_MS)
    }

    override suspend fun back(): ActionResult = withContext(Dispatchers.IO) {
        val svc = liveService() ?: return@withContext ActionResult.Failed("accessibility_unavailable")
        if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) {
            ActionResult.Ok()
        } else {
            ActionResult.Failed("global_action_failed")
        }
    }

    override suspend fun pressKey(keyCode: Int): ActionResult = withContext(Dispatchers.IO) {
        val svc = liveService() ?: return@withContext ActionResult.Failed("accessibility_unavailable")
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> back()
            KeyEvent.KEYCODE_HOME -> if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) ActionResult.Ok() else ActionResult.Failed("global_action_failed")
            KeyEvent.KEYCODE_APP_SWITCH -> if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) ActionResult.Ok() else ActionResult.Failed("global_action_failed")
            KeyEvent.KEYCODE_ENTER -> {
                val node = findFocusedEditable()
                val ok = node != null && if (android.os.Build.VERSION.SDK_INT >= 30) {
                    node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                } else {
                    false
                }
                if (ok) ActionResult.Ok() else ActionResult.Failed("key_unsupported")
            }
            else -> ActionResult.Failed("key_unsupported")
        }
    }

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = withContext(Dispatchers.IO) {
        if (appAccess.current().denial(packageName) != null) {
            return@withContext ActionResult.Failed("app_blocked")
        }
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (cold) addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        } ?: return@withContext ActionResult.Failed("app_not_found")
        val ok = runCatching { context.startActivity(intent) }.isSuccess
        if (!ok) return@withContext ActionResult.Failed("launch_failed")
        waitStable(1_200L)
        ActionResult.Ok(appSwitched = packageName)
    }

    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult = withContext(Dispatchers.IO) {
        val intent = Intent(action ?: Intent.ACTION_VIEW).apply {
            if (!uri.isNullOrBlank()) data = Uri.parse(uri)
            if (!packageName.isNullOrBlank()) setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching { context.startActivity(intent) }.isSuccess
        if (ok) {
            waitStable(1_000L)
            ActionResult.Ok()
        } else {
            ActionResult.Failed("link_unresolved")
        }
    }

    override suspend fun systemAction(action: SystemAction): SystemActionResult = directSystemAction(action)

    override suspend fun listApps(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        launchableApps(context.packageManager, context.packageName)
    }

    /** Exposes the latest serialized low-token UI tree for Fast Decider (Brain 1) prompts. */
    fun latestCompactTree(): CompactTreeSerializer.CompactTree? = lastCompactTree

    /** Returns whether the current screen should stay on Brain 1 (text) or escalate to Brain 2 (vision). */
    fun recommendedBrain(): TwoBrainPolicy.Brain {
        val compact = lastCompactTree ?: return TwoBrainPolicy.Brain.VISION_FALLBACK
        return twoBrain.choose(compact.treeHash, compact.actionableCount)
    }

    override suspend fun waitStable(timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        val svc = liveService() ?: return@withContext false
        val gate = EventChangeGate(debounceMs = 280L, maxWaitMs = timeoutMs.coerceIn(200L, 3_000L))
        gate.awaitSettled(svc, Display.DEFAULT_DISPLAY)
    }

    override suspend fun awaitChange(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            a11y.eventsFor(Display.DEFAULT_DISPLAY).firstOrNull {
                it.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                    it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                    it.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
            } != null
        } ?: false

    override suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? =
        withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            if (kind == "notification") {
                a11y.notificationEvents().firstOrNull { packageName == null || it.packageName == packageName }
            } else {
                a11y.eventsFor(Display.DEFAULT_DISPLAY).firstOrNull {
                    packageName == null || it.packageName?.toString() == packageName
                }?.let { ScreenEvent(kind, it.packageName?.toString(), it.text.joinToString(" ").take(500)) }
            }
        }

    override fun uiChanges(): Flow<Unit> = a11y.eventsFor(Display.DEFAULT_DISPLAY).map { }
}
