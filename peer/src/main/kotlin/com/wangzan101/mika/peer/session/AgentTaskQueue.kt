package com.wangzan101.mika.peer.session

import com.wangzan101.mika.peer.agent.AgentId
import com.wangzan101.mika.peer.identity.IdentityId
import kotlinx.serialization.Serializable

/**
 * 按 agent 排队的任务队列（纯状态机）。排队的单位是任务（单聊消息、群 @、派活）：每个 agent 同一时刻至多一件
 * RUNNING，其余先来先到；没有全局上限，一位好友能并行的件数自然等于他此刻可用的空闲 agent 数。
 *
 * 每个操作返回要执行的 [Effect]：开始一件（交给任务服务）、排位变了（告诉发起方）、agent 忙闲或排队数变了
 * （推给有授权的好友）、被移除（告诉发起方原因）。线程安全；持久化由调用方用 [snapshot] / [restore] 做。
 */
class AgentTaskQueue {
    @Serializable
    enum class Source { DIRECT, GROUP_MENTION, DISPATCH }

    @Serializable
    enum class State { WAITING, RUNNING }

    @Serializable
    data class Task(
        val taskId: String,
        val agentId: AgentId,
        val requester: IdentityId,
        val msgId: String,
        val text: String,
        val enqueuedAt: Long,
        val source: Source = Source.DIRECT,
        val sid: String? = null,
        val gid: String? = null,
        val state: State = State.WAITING,
    )

    sealed interface Effect {
        /** 轮到了：交给任务服务。 */
        data class Start(val task: Task) : Effect
        /** 排位变了：1 = 下一个。 */
        data class Position(val task: Task, val position: Int) : Effect
        /** agent 的忙闲或排队数变了。 */
        data class AgentStatus(val agentId: AgentId, val busy: Boolean, val waiting: Int) : Effect
        /** 被移出队列（取消、会话结束、撤销授权、删除 agent、重启时中断……）。 */
        data class Removed(val task: Task, val reason: String) : Effect
    }

    private val tasks = mutableListOf<Task>()

    /** 新任务：agent 空闲就立即开始，否则排在它的最后。同一编号重复提交不收。 */
    @Synchronized
    fun submit(task: Task): List<Effect> = mutate {
        if (tasks.none { it.taskId == task.taskId }) tasks += task.copy(state = State.WAITING)
        emptyList()
    }

    /** 正在做的这件结束了（成功、失败、取消都算）：放出这个 agent 的下一件。 */
    @Synchronized
    fun finished(taskId: String): List<Effect> = mutate {
        tasks.removeAll { it.taskId == taskId }
        emptyList()
    }

    /** 主人取消 / 发起方撤回一件（排着的或正在做的）。 */
    @Synchronized
    fun cancel(taskId: String, reason: String): List<Effect> = removeWhere(reason) { it.taskId == taskId }

    /** 插队：只在排着的之间移动，正在做的不受影响。 */
    @Synchronized
    fun moveToFront(taskId: String): List<Effect> = mutate {
        val i = tasks.indexOfFirst { it.taskId == taskId && it.state == State.WAITING }
        if (i > 0) tasks.add(0, tasks.removeAt(i))
        emptyList()
    }

    /** 按条件移除（会话结束、撤销授权、退群、删除 agent）。 */
    @Synchronized
    fun removeWhere(reason: String, predicate: (Task) -> Boolean): List<Effect> = mutate {
        val gone = tasks.filter(predicate)
        tasks.removeAll(gone)
        gone.map { Effect.Removed(it, reason) }
    }

    @Synchronized
    fun snapshot(): List<Task> = tasks.toList()

    @Synchronized
    fun running(agentId: AgentId): Task? = tasks.firstOrNull { it.agentId == agentId && it.state == State.RUNNING }

    /** 这个 agent 排着几件、忙不忙。 */
    @Synchronized
    fun status(agentId: AgentId): Effect.AgentStatus = statusOf(agentId)

    /**
     * 重启后从文件恢复：重启前正在做的视为中断（移除，原因 [INTERRUPTED]，由运行恢复去告诉发起方），
     * 各 agent 放出下一件。
     */
    @Synchronized
    fun restore(saved: List<Task>): List<Effect> {
        tasks.clear()
        val interrupted = saved.filter { it.state == State.RUNNING }
        tasks += saved.filter { it.state == State.WAITING }.distinctBy { it.taskId }
        return interrupted.map { Effect.Removed(it, INTERRUPTED) } + mutate { emptyList() }
    }

    /** 做完 [block] 后：空闲的 agent 放出下一件，再按前后对比产出排位与忙闲的变化。 */
    private fun mutate(block: () -> List<Effect>): List<Effect> {
        val positionsBefore = positions()
        val statusBefore = agents().associateWith { statusOf(it) }
        val effects = block().toMutableList()
        for (agent in agents()) {
            if (tasks.none { it.agentId == agent && it.state == State.RUNNING }) {
                val i = tasks.indexOfFirst { it.agentId == agent && it.state == State.WAITING }
                if (i >= 0) {
                    val started = tasks[i].copy(state = State.RUNNING)
                    tasks[i] = started
                    effects += Effect.Start(started)
                }
            }
        }
        for ((taskId, pos) in positions()) {
            if (positionsBefore[taskId] != pos) effects += Effect.Position(tasks.first { it.taskId == taskId }, pos)
        }
        for (agent in (statusBefore.keys + agents())) {
            val now = statusOf(agent)
            if (statusBefore[agent] != now) effects += now
        }
        return effects
    }

    private fun agents(): Set<AgentId> = tasks.map { it.agentId }.toSet()

    /** 每件排着的任务在它的 agent 里排第几（1 = 下一个）。 */
    private fun positions(): Map<String, Int> =
        tasks.filter { it.state == State.WAITING }.groupBy { it.agentId }
            .flatMap { (_, list) -> list.mapIndexed { i, t -> t.taskId to i + 1 } }.toMap()

    private fun statusOf(agentId: AgentId): Effect.AgentStatus = Effect.AgentStatus(
        agentId,
        busy = tasks.any { it.agentId == agentId && it.state == State.RUNNING },
        waiting = tasks.count { it.agentId == agentId && it.state == State.WAITING },
    )

    companion object {
        const val INTERRUPTED = "interrupted"
    }
}
