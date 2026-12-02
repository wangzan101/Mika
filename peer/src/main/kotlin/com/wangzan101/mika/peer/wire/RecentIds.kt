package com.wangzan101.mika.peer.wire

/**
 * 收方去重：记住最近 [capacity] 个、[ttlMs] 之内见过的消息编号。对端重发（链路恢复后对结果不明的消息再发一次）
 * 不会被处理两次。容量满或过期的最旧条目先丢。线程安全。
 */
class RecentIds(
    private val capacity: Int = 1000,
    private val ttlMs: Long = 24 * 3600_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val seen = LinkedHashMap<String, Long>()

    /** 第一次见到返回 true（应处理），见过返回 false（应丢弃，必要时只回 ack）。 */
    @Synchronized
    fun add(id: String): Boolean {
        val now = clock()
        val iterator = seen.entries.iterator()
        while (iterator.hasNext()) {
            val oldest = iterator.next()
            if (now - oldest.value > ttlMs || seen.size > capacity) iterator.remove() else break
        }
        if (id in seen) return false
        seen[id] = now
        if (seen.size > capacity) seen.remove(seen.keys.first())
        return true
    }
}
