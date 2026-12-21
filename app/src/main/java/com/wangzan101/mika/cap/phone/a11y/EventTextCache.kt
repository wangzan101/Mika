package com.wangzan101.mika.cap.phone.a11y

import android.view.accessibility.AccessibilityEvent
import com.wangzan101.mika.core.device.access.AppAccessState
import com.wangzan101.mika.core.model.takeWhole

/**
 * 无障碍事件文本补盲缓存。
 *
 * 部分定制控件（如系统计算器显示屏、自绘输入显示框）在无障碍节点上 `text` 与 `contentDescription` 始终为空，
 * 但会在文本变化或选区变化事件里上报真实文字：
 * - 事件回调线程只通过 [record] 存入轻量事件副本（有界队列），不调用 `event.source` 等跨进程查询；
 * - 读屏遇到空文本且无描述的非密码节点时，才在工作线程调用 [textFor] 懒解析积压事件并更新缓存；
 * - 密码事件、敏感界面与禁用包不入队也不入缓存；清空文本会覆盖清除旧值；
 * - 待解析队列溢出丢弃最旧事件时，立即作废对应窗口的旧缓存（未知窗口则全清），避免残留过时文本。
 */
internal class EventTextCache<E, K : Any>(
    private val maxPending: Int = DEFAULT_MAX_PENDING,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxWindowInvalidations: Int = DEFAULT_MAX_WINDOW_INVALIDATIONS,
    private val resolve: (E) -> ResolvedNode<K>?,
    private val dispose: (E) -> Unit = {},
) {
    init {
        require(maxPending > 0) { "maxPending must be positive" }
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(maxWindowInvalidations > 0) { "maxWindowInvalidations must be positive" }
    }

    /** 懒解析出的事件归属节点。 */
    data class ResolvedNode<K : Any>(
        val key: K,
        val windowId: Int,
        val packageName: String?,
        val password: Boolean = false,
        val allowed: Boolean = true,
    )

    /** 从事件文本列表提取出的更新语义。 */
    sealed interface Extraction {
        data class Update(val text: String) : Extraction
        data object Clear : Extraction
        data object Ignore : Extraction
    }

    private class Pending<E>(
        val seq: Long,
        val windowId: Int,
        val packageName: String?,
        val text: String?,
        val event: E,
    )

    private class CachedEntry(
        val windowId: Int,
        val packageName: String?,
        val text: String,
        val seq: Long,
    )

    // 锁序固定为 flushLock -> stateLock；主线程 record()/clear() 只拿 stateLock，绝不等待跨进程解析。
    private val flushLock = Any()
    private val stateLock = Any()
    private val pending = ArrayDeque<Pending<E>>()
    private val resolved = LinkedHashMap<K, CachedEntry>()
    private val windowInvalidatedSeq = LinkedHashMap<Int, Long>()
    private var globalInvalidatedSeq = 0L
    private var nextSeq = 0L
    private var flushing = false

    @Volatile
    private var pendingOrResolving = false

    /** 主线程轻量入队；[text] 为 null 表示文本已清空。队列满时丢弃最旧事件并作废其所属窗口的旧缓存。 */
    fun record(windowId: Int, packageName: String?, text: String?, event: E) {
        var dropped: Pending<E>? = null
        synchronized(stateLock) {
            if (pending.size >= maxPending) {
                dropped = pending.removeFirst().also {
                    invalidateWindowLocked(it.windowId, it.seq)
                }
            }
            val seq = ++nextSeq
            pending.addLast(Pending(seq, windowId, packageName, text, event))
            pendingOrResolving = true
        }
        dropped?.let { dispose(it.event) }
    }

    /**
     * 查询节点 [key] 的事件补盲文本。若有未解析事件，先在当前（工作）线程批量懒解析再读取。
     * [allowRead] 用于读取时复核敏感界面与禁用应用策略，避免策略收紧后仍返回历史缓存。
     */
    fun textFor(
        key: K,
        packageName: String? = null,
        allowRead: (String?) -> Boolean = { true },
    ): String? {
        flush()
        synchronized(stateLock) {
            val entry = resolved[key] ?: return null
            if (packageName != null && entry.packageName != null && entry.packageName != packageName) {
                return null
            }
            if (!allowRead(entry.packageName) || (packageName != null && !allowRead(packageName))) {
                resolved.remove(key)
                return null
            }
            return entry.text
        }
    }

    /** 清空待解析队列与已解析缓存（无障碍服务断开或重连时调用），并作废正在进行中的旧批次写回。 */
    fun clear() {
        val toDispose: List<Pending<E>>
        synchronized(stateLock) {
            toDispose = ArrayList(pending)
            pending.clear()
            resolved.clear()
            windowInvalidatedSeq.clear()
            globalInvalidatedSeq = ++nextSeq
            pendingOrResolving = flushing
        }
        for (item in toDispose) dispose(item.event)
    }

    private fun flush() {
        if (!pendingOrResolving) return
        synchronized(flushLock) {
            val batch: List<Pending<E>>
            synchronized(stateLock) {
                if (pending.isEmpty()) {
                    pendingOrResolving = false
                    return
                }
                batch = ArrayList(pending)
                pending.clear()
                flushing = true
                pendingOrResolving = true
            }
            val outcomes = ArrayList<Pair<Pending<E>, ResolvedNode<K>?>>(batch.size)
            var index = 0
            try {
                while (index < batch.size) {
                    val item = batch[index]
                    index++
                    val node = try {
                        resolve(item.event)
                    } finally {
                        dispose(item.event)
                    }
                    outcomes += item to node
                }
            } catch (t: Throwable) {
                while (index < batch.size) {
                    dispose(batch[index].event)
                    index++
                }
                synchronized(stateLock) {
                    flushing = false
                    pendingOrResolving = pending.isNotEmpty()
                }
                throw t
            }
            synchronized(stateLock) {
                try {
                    val batchMaxSeq = batch.last().seq
                    for ((item, node) in outcomes) {
                        if (item.seq <= globalInvalidatedSeq) continue
                        if (item.windowId != NO_WINDOW && item.seq <= (windowInvalidatedSeq[item.windowId] ?: 0L)) continue
                        if (node == null) {
                            // 清空事件若未能解析出源节点，保守作废其所属窗口的旧缓存，避免残留陈旧文本
                            if (item.text == null) {
                                invalidateWindowLocked(item.windowId, item.seq)
                            }
                            continue
                        }
                        val winId = node.windowId.takeIf { it != NO_WINDOW } ?: item.windowId
                        if (winId != NO_WINDOW && item.seq <= (windowInvalidatedSeq[winId] ?: 0L)) continue
                        val existing = resolved[node.key]
                        if (existing != null && existing.seq >= item.seq) continue
                        if (node.password || !node.allowed || item.text == null) {
                            resolved.remove(node.key)
                        } else {
                            resolved.remove(node.key)
                            resolved[node.key] = CachedEntry(
                                windowId = winId,
                                packageName = node.packageName ?: item.packageName,
                                text = item.text,
                                seq = item.seq,
                            )
                            while (resolved.size > maxEntries) {
                                val eldest = resolved.entries.iterator().next().key
                                resolved.remove(eldest)
                            }
                        }
                    }
                    windowInvalidatedSeq.entries.removeAll { it.value <= batchMaxSeq }
                } finally {
                    flushing = false
                    pendingOrResolving = pending.isNotEmpty()
                }
            }
        }
    }

    private fun invalidateWindowLocked(windowId: Int, upToSeq: Long) {
        if (windowId == NO_WINDOW) {
            if (upToSeq > globalInvalidatedSeq) globalInvalidatedSeq = upToSeq
            resolved.entries.removeAll { it.value.seq <= upToSeq }
            windowInvalidatedSeq.clear()
            return
        }
        val prev = windowInvalidatedSeq.remove(windowId) ?: 0L
        val next = maxOf(prev, upToSeq)
        windowInvalidatedSeq[windowId] = next
        while (windowInvalidatedSeq.size > maxWindowInvalidations) {
            val eldest = windowInvalidatedSeq.entries.iterator().next()
            windowInvalidatedSeq.remove(eldest.key)
            if (eldest.value > globalInvalidatedSeq) globalInvalidatedSeq = eldest.value
            resolved.entries.removeAll { it.value.seq <= eldest.value }
        }
        resolved.entries.removeAll { (it.value.windowId == windowId || it.value.windowId == NO_WINDOW) && it.value.seq <= next }
    }

    companion object {
        const val NO_WINDOW = -1
        const val DEFAULT_MAX_PENDING = 64
        const val DEFAULT_MAX_ENTRIES = 64
        const val DEFAULT_MAX_WINDOW_INVALIDATIONS = 64
        const val MAX_TEXT_CHARS = 2_000

        fun isTrackedEvent(eventType: Int): Boolean =
            eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED

        /**
         * 隐私与范围闸门：只放行文本/选区变化事件，跳过密码事件、敏感界面（含未知包名）及禁用应用。
         */
        fun shouldCapture(
            eventType: Int,
            isPassword: Boolean,
            packageName: String?,
            ownPackage: String?,
            sensitiveUi: Boolean,
            access: AppAccessState?,
        ): Boolean {
            if (!isTrackedEvent(eventType)) return false
            if (isPassword) return false
            if (sensitiveUi && (packageName == null || packageName == ownPackage)) return false
            if (access != null && access.denial(packageName) != null) return false
            return true
        }

        /**
         * 提取事件中的有效文字：
         * - 有非空文字时返回 [Extraction.Update]（截断到 [MAX_TEXT_CHARS]）；
         * - 文本变化事件文字为空时一律返回 [Extraction.Clear] 以覆盖旧缓存；
         * - 选区变化事件若 `segments` 为空且 `itemCount > 0`，说明控件仍有文字但未随选区事件附带，返回 [Extraction.Ignore]；
         *   其余空文本选区变化（含显式空串或 `itemCount <= 0`）返回 [Extraction.Clear]。
         */
        fun extractText(
            eventType: Int,
            segments: List<CharSequence?>?,
            itemCount: Int = -1,
        ): Extraction {
            if (!isTrackedEvent(eventType)) return Extraction.Ignore
            val joined = segments.orEmpty()
                .mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                .joinToString(" ")
            if (joined.isNotEmpty()) {
                return Extraction.Update(joined.takeWhole(MAX_TEXT_CHARS))
            }
            if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED &&
                segments.isNullOrEmpty() && itemCount > 0
            ) {
                return Extraction.Ignore
            }
            return Extraction.Clear
        }
    }
}
