package com.wangzan101.mika.peers.session

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.peer.wire.Envelope
import com.wangzan101.mika.peer.wire.MessageTypes
import com.wangzan101.mika.peer.wire.RunStep
import com.wangzan101.mika.peer.wire.RunStream
import com.wangzan101.mika.peer.wire.WireJson
import com.wangzan101.mika.peers.PeerText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/**
 * 主人侧：把一次好友运行的过程转成发给发起方的消息——实际做的每一步（标签、目标、页面标题，已清洗）、
 * 这一步的用意 / 进度说明与模型流出的可见文字（节流、只发变化）。
 *
 * 不发：截图与一切画面、工具的原始结果、提示词与模型原文。这些消息不要 ack，丢了无妨；最终结果仍经渠道发（可重发）。
 */
class PeerRunStream(
    private val sid: String,
    private val taskId: String,
    private val send: (Envelope) -> Unit,
) : RunSink {
    override fun event(e: RunEvent) {
        if (e !is RunEvent.Activity || e.source == "replay") return
        send(WireJson.envelope(MessageTypes.RUN_STEP, RunStep.serializer(), RunStep(
            sid, taskId, e.step, PeerText.clean(e.label, 80),
            e.target?.let { PeerText.clean(it, 120) }?.takeIf { it.isNotBlank() },
            e.title?.let { PeerText.clean(it, 120) }?.takeIf { it.isNotBlank() },
            ok = !e.failed,
        )))
    }

    /** 截图一律不发。 */
    override fun media(mediaId: Int, png: ByteArray) = Unit

    private data class Live(val step: Int, val intent: String?, val preview: String?)

    /** 运行状态里的用意 / 进度说明与流式文字：300 毫秒节流，只发变化。运行结束时取消返回的 Job。 */
    @OptIn(FlowPreview::class)
    fun watch(state: StateFlow<TaskState>, scope: CoroutineScope): Job = scope.launch {
        state.filterIsInstance<TaskState.Running>()
            .map { r ->
                Live(r.step, (r.narration ?: r.reason)?.let { PeerText.clean(it, 200) }?.takeIf { it.isNotBlank() },
                    r.preview?.let { PeerText.cleanBlock(it).takeLast(PeerLive.MAX_PREVIEW) }?.takeIf { it.isNotBlank() })
            }
            .distinctUntilChanged()
            .sample(THROTTLE_MS)
            .collect { send(WireJson.envelope(MessageTypes.RUN_STREAM, RunStream.serializer(), RunStream(sid, taskId, it.step, it.intent, it.preview))) }
    }

    companion object {
        const val THROTTLE_MS = 300L
    }
}
