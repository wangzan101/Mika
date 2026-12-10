package com.wangzan101.mika.core.run

import org.junit.Assert.assertEquals
import org.junit.Test

class RunStoreTest {
    @Test fun recoveryMarksOnlyUnfinishedRunsAndNeverRestartsThem() {
        val store = MemoryRunStore()
        val running = StoredRun(RunId("a"), "thread", "send a note", RunPhase.Running, roundInProgress = true)
        val completed = StoredRun(RunId("b"), "thread", "read a file", RunPhase.Ended, reply = "done")
        store.save(running)
        store.save(completed)

        assertEquals(listOf(running), store.interruptUnfinished())
        assertEquals(RunPhase.Interrupted, store.get(running.id)?.phase)
        assertEquals(completed, store.get(completed.id))
        assertEquals(emptyList<StoredRun>(), store.interruptUnfinished())
    }

    // 重启善后和任务服务销毁都走这一个调用:排着队、没开始的定时运行留给定时一侧,其他没结束的(含排队的普通任务)照旧标中断
    @Test fun queuedScheduledRunsAreLeftForTheSchedulerOnEveryInterruptPath() {
        val store = MemoryRunStore()
        val queuedPlan = StoredRun(RunId("q"), "thread", "check weather", RunPhase.Queued, triggerWindowKey = "plan:1")
        val startedPlan = StoredRun(RunId("s"), "thread", "check weather", RunPhase.Running, triggerWindowKey = "plan:2")
        val queuedChat = StoredRun(RunId("c"), "thread", "send a note", RunPhase.Queued)
        listOf(queuedPlan, startedPlan, queuedChat).forEach(store::save)

        assertEquals(setOf(startedPlan.id, queuedChat.id), store.interruptUnfinished().map { it.id }.toSet())
        assertEquals(RunPhase.Queued, store.get(queuedPlan.id)?.phase)
    }
}
