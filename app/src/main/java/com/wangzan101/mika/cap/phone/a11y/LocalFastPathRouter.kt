package com.wangzan101.mika.cap.phone.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Local 0ms Fast-Path Router that handles common Android commands directly via
 * [AccessibilityService] and [PackageManager] without making any LLM call.
 */
object LocalFastPathRouter {

    sealed interface FastAction {
        data object Back : FastAction
        data object Home : FastAction
        data object Recents : FastAction
        data object Notifications : FastAction
        data class Scroll(val direction: ScrollDirection) : FastAction
        data class OpenApp(val appQuery: String) : FastAction
        data class TapText(val targetText: String) : FastAction
    }

    enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

    sealed interface ExecutionResult {
        data class Handled(val action: FastAction, val detail: String) : ExecutionResult
        data object NotMatched : ExecutionResult
        data class Failed(val action: FastAction, val reason: String) : ExecutionResult
    }

    private val BACK_RE = Regex("^(go\\s+)?back$|navigate\\s+back")
    private val HOME_RE = Regex("^(go\\s+)?home$|home\\s+screen")
    private val RECENTS_RE = Regex("^(open\\s+|show\\s+)?(recents?|recent\\s+apps|app\\s+switcher)$")
    private val NOTIF_RE = Regex("^(open\\s+|show\\s+|pull\\s+down\\s+)?notifications?(\\s+shade)?$")
    private val SCROLL_RE = Regex("^scroll\\s+(up|down|left|right)$")
    private val OPEN_APP_RE = Regex("^(?:open|launch|start)\\s+(.+?)$")
    private val TAP_RE = Regex("^(?:tap|click|press|hit)\\s+(?:on\\s+)?[\"']?(.+?)[\"']?$")

    /** Pure matcher — returns null if the command requires an AI model. */
    fun match(rawCommand: String): FastAction? {
        val cmd = rawCommand.trim().lowercase().replace(Regex("\\s+"), " ")
        if (cmd.isEmpty()) return null
        return when {
            BACK_RE.matches(cmd) -> FastAction.Back
            HOME_RE.matches(cmd) -> FastAction.Home
            RECENTS_RE.matches(cmd) -> FastAction.Recents
            NOTIF_RE.matches(cmd) -> FastAction.Notifications
            SCROLL_RE.matches(cmd) -> {
                val dir = SCROLL_RE.find(cmd)!!.groupValues[1].uppercase()
                FastAction.Scroll(ScrollDirection.valueOf(dir))
            }
            OPEN_APP_RE.matches(cmd) -> {
                val app = OPEN_APP_RE.find(cmd)!!.groupValues[1].trim()
                // Skip multi-clause instructions (e.g. "open youtube and search ...") so the LLM plans them.
                if (app.isEmpty() || containsClauseSeparator(app)) null else FastAction.OpenApp(app)
            }
            TAP_RE.matches(cmd) -> {
                val label = TAP_RE.find(cmd)!!.groupValues[1].trim()
                if (label.isEmpty() || containsClauseSeparator(label)) null else FastAction.TapText(label)
            }
            else -> null
        }
    }

    private fun containsClauseSeparator(s: String): Boolean =
        Regex("\\b(and|then|after|search|play|send|type|write)\\b|,").containsMatchIn(s)

    /** Attempts to execute [rawCommand] locally with 0ms LLM latency. */
    fun tryExecute(service: ScreenAccessibility, rawCommand: String): ExecutionResult {
        val action = match(rawCommand) ?: return ExecutionResult.NotMatched
        return when (action) {
            FastAction.Back -> global(service, action, AccessibilityService.GLOBAL_ACTION_BACK, "back")
            FastAction.Home -> global(service, action, AccessibilityService.GLOBAL_ACTION_HOME, "home")
            FastAction.Recents -> global(service, action, AccessibilityService.GLOBAL_ACTION_RECENTS, "recents")
            FastAction.Notifications -> global(service, action, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "notifications")
            is FastAction.Scroll -> performScroll(service, action)
            is FastAction.OpenApp -> performOpenApp(service, action)
            is FastAction.TapText -> performTapText(service, action)
        }
    }

    private fun global(service: ScreenAccessibility, action: FastAction, code: Int, name: String): ExecutionResult =
        if (service.performGlobalAction(code)) ExecutionResult.Handled(action, name)
        else ExecutionResult.Failed(action, "global_action_failed")

    private fun performScroll(service: ScreenAccessibility, action: FastAction.Scroll): ExecutionResult {
        val root = service.rootInActiveWindow ?: return ExecutionResult.Failed(action, "no_active_window")
        val forward = action.direction == ScrollDirection.DOWN || action.direction == ScrollDirection.RIGHT
        val nodeAction = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val scrollable = findFirst(root) { it.isVisibleToUser && it.isScrollable }
        return if (scrollable != null && scrollable.performAction(nodeAction)) {
            ExecutionResult.Handled(action, "scrolled_${action.direction.name.lowercase()}")
        } else {
            ExecutionResult.Failed(action, "no_scrollable_node")
        }
    }

    private fun performOpenApp(service: Context, action: FastAction.OpenApp): ExecutionResult {
        val query = action.appQuery.lowercase()
        val pm = service.packageManager
        val apps = runCatching {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())
        val exact = apps.firstOrNull { it.loadLabel(pm).toString().trim().equals(query, ignoreCase = true) }
        val partial = exact ?: apps.firstOrNull { it.loadLabel(pm).toString().trim().lowercase().contains(query) }
            ?: return ExecutionResult.NotMatched
        val pkg = partial.activityInfo.packageName
        val launch = pm.getLaunchIntentForPackage(pkg)?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            ?: return ExecutionResult.Failed(action, "launch_intent_missing")
        return if (runCatching { service.startActivity(launch) }.isSuccess) {
            ExecutionResult.Handled(action, pkg)
        } else {
            ExecutionResult.Failed(action, "launch_failed")
        }
    }

    private fun performTapText(service: ScreenAccessibility, action: FastAction.TapText): ExecutionResult {
        val root = service.rootInActiveWindow
            ?: service.windowsOn(Display.DEFAULT_DISPLAY).maxByOrNull { it.layer }?.root
            ?: return ExecutionResult.Failed(action, "no_active_window")
        val target = action.targetText.lowercase()
        val exact = findFirst(root) { node ->
            node.isVisibleToUser && (
                node.text?.toString()?.trim()?.equals(target, ignoreCase = true) == true ||
                    node.contentDescription?.toString()?.trim()?.equals(target, ignoreCase = true) == true
                )
        }
        val match = exact ?: findFirst(root) { node ->
            node.isVisibleToUser && (
                node.text?.toString()?.lowercase()?.contains(target) == true ||
                    node.contentDescription?.toString()?.lowercase()?.contains(target) == true
                )
        } ?: return ExecutionResult.NotMatched

        var cur: AccessibilityNodeInfo? = match
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return ExecutionResult.Handled(action, target)
            }
            cur = cur.parent
            depth++
        }
        val bounds = Rect().also { match.getBoundsInScreen(it) }
        return if (!bounds.isEmpty && match.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            ExecutionResult.Handled(action, target)
        } else {
            ExecutionResult.Failed(action, "node_not_clickable")
        }
    }

    private fun findFirst(
        node: AccessibilityNodeInfo,
        depth: Int = 0,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findFirst(child, depth + 1, predicate)?.let { return it }
        }
        return null
    }
}
