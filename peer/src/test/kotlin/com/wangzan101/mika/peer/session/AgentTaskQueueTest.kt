package com.wangzan101.mika.peer.session

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.identity.Identity
import com.wangzan101.mika.peer.session.AgentTaskQueue.Effect
import com.wangzan101.mika.peer.session.AgentTaskQueue.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AgentTaskQueueTest {
    private val x = AgentId("x")
    private val y = AgentId("y")
    private val alice = Identity.generate().id
    private val bob = Identity.generate().id

    private fun task(id: String, agent: AgentId, requester: com.wangzan101.mika.peer.identity.IdentityId = alice, sid: String? = "s-$id") =
        AgentTaskQueue.Task(taskId = id, agentId = agent, requester = requester, msgId = "m-$id", text = id, enqueuedAt = 0, sid = sid)

    private fun List<Effect>.started() = filterIsInstance<Effect.Start>().map { it.task.taskId }
    private fun List<Effect>.positions() = filterIsInstance<Effect.Position>().associate { it.task.taskId to it.position }
    private fun List<Effect>.status(agent: AgentId) = filterIsInstance<Effect.AgentStatus>().lastOrNull { it.agentId == agent }

    @Test
    fun `同一个 agent 一次一件、先来先到；做完放出下一件`() {
        val q = AgentTaskQueue()
        val e1 = q.submit(task("a1", x))
        assertEquals(listOf("a1"), e1.started())
        assertEquals(Effect.AgentStatus(x, busy = true, waiting = 0), e1.status(x))

        val e2 = q.submit(task("a2", x, bob))
        assertEquals(emptyList<String>(), e2.started())
        assertEquals(mapOf("a2" to 1), e2.positions())
        assertEquals(Effect.AgentStatus(x, busy = true, waiting = 1), e2.status(x))

        val e3 = q.submit(task("a3", x))
        assertEquals(mapOf("a3" to 2), e3.positions())

        val done = q.finished("a1")
        assertEquals(listOf("a2"), done.started())
        assertEquals(mapOf("a3" to 1), done.positions())
        assertEquals(Effect.AgentStatus(x, busy = true, waiting = 1), done.status(x))

        q.finished("a2")
        val last = q.finished("a3")
        assertEquals(Effect.AgentStatus(x, busy = false, waiting = 0), last.status(x))
        assertTrue(q.snapshot().isEmpty())
    }

    @Test
    fun `找不同 agent 的并行，互不影响`() {
        val q = AgentTaskQueue()
        assertEquals(listOf("a1"), q.submit(task("a1", x)).started())
        val e = q.submit(task("b1", y, bob))
        assertEquals(listOf("b1"), e.started())
        assertEquals(null, e.status(x))
        assertEquals(2, q.snapshot().count { it.state == State.RUNNING })
    }

    @Test
    fun `取消排着的：后面的前移；取消正在做的：放出下一件`() {
        val q = AgentTaskQueue()
        q.submit(task("a1", x)); q.submit(task("a2", x)); q.submit(task("a3", x))
        val c = q.cancel("a2", "caller_withdrew")
        assertEquals(listOf("a2"), c.filterIsInstance<Effect.Removed>().map { it.task.taskId })
        assertEquals("caller_withdrew", c.filterIsInstance<Effect.Removed>().single().reason)
        assertEquals(mapOf("a3" to 1), c.positions())

        val r = q.cancel("a1", "owner_cancelled")
        assertEquals(listOf("a3"), r.started())
    }

    @Test
    fun `插队只在排着的之间移动`() {
        val q = AgentTaskQueue()
        q.submit(task("a1", x)); q.submit(task("a2", x)); q.submit(task("a3", x))
        val e = q.moveToFront("a3")
        assertEquals(mapOf("a3" to 1, "a2" to 2), e.positions())
        assertEquals(State.RUNNING, q.snapshot().single { it.taskId == "a1" }.state)
        assertEquals(emptyList<Effect>(), q.moveToFront("a1"))   // 正在做的不动
    }

    @Test
    fun `会话结束：移除它在各 agent 的任务，别人的照常`() {
        val q = AgentTaskQueue()
        q.submit(task("a1", x, sid = "s1")); q.submit(task("a2", x, bob, sid = "s2")); q.submit(task("a3", x, sid = "s1"))
        val e = q.removeWhere("session_ended") { it.sid == "s1" }
        assertEquals(setOf("a1", "a3"), e.filterIsInstance<Effect.Removed>().map { it.task.taskId }.toSet())
        assertEquals(listOf("a2"), e.started())
    }

    @Test
    fun `重启：正在做的算中断，各 agent 放出下一件`() {
        val q = AgentTaskQueue()
        q.submit(task("a1", x)); q.submit(task("a2", x)); q.submit(task("b1", y))
        val saved = q.snapshot()
        val restored = AgentTaskQueue()
        val e = restored.restore(saved)
        assertEquals(setOf("a1", "b1"), e.filterIsInstance<Effect.Removed>().filter { it.reason == AgentTaskQueue.INTERRUPTED }.map { it.task.taskId }.toSet())
        assertEquals(listOf("a2"), e.started())
        assertEquals(listOf("a2"), restored.snapshot().map { it.taskId })
    }

    @Test
    fun `随机操作序列：每个 agent 至多一件在做，有排着的就一定有在做的，排位连续`() {
        val agents = listOf(x, y, AgentId("z"))
        repeat(20) { seed ->
            val rnd = Random(seed)
            val q = AgentTaskQueue()
            var next = 0
            val reported = mutableMapOf<String, Int>()
            repeat(300) {
                val snapshot = q.snapshot()
                val effects = when (rnd.nextInt(5)) {
                    0, 1 -> q.submit(task("t${next++}", agents.random(rnd), if (rnd.nextBoolean()) alice else bob))
                    2 -> snapshot.filter { it.state == State.RUNNING }.randomOrNull(rnd)?.let { q.finished(it.taskId) } ?: emptyList()
                    3 -> snapshot.randomOrNull(rnd)?.let { q.cancel(it.taskId, "x") } ?: emptyList()
                    else -> snapshot.filter { it.state == State.WAITING }.randomOrNull(rnd)?.let { q.moveToFront(it.taskId) } ?: emptyList()
                }
                effects.filterIsInstance<Effect.Position>().forEach { reported[it.task.taskId] = it.position }
                val now = q.snapshot()
                for (agent in agents) {
                    val mine = now.filter { it.agentId == agent }
                    assertTrue("seed=$seed", mine.count { it.state == State.RUNNING } <= 1)
                    if (mine.any { it.state == State.WAITING }) assertTrue("seed=$seed", mine.any { it.state == State.RUNNING })
                    // 发起方最后收到的排位就是现在的排位
                    mine.filter { it.state == State.WAITING }.forEachIndexed { i, t -> assertEquals("seed=$seed ${t.taskId}", i + 1, reported[t.taskId]) }
                }
            }
        }
    }
}
