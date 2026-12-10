package com.wangzan101.mika.voice.cascade

/**
 * AI 电话里对方长时间不出声怎么办。两边都没在说话的时间够长先问一句「还听得到吗」,
 * 再等一段还是没声就道别挂断。对方让稍等(在查、在问人)时等得更久;对方一开口就从头算。
 * 不带锁,调用方串行调用。
 */
internal class CallerSilencePolicy(
    private val promptMs: Long = PROMPT_MS,
    private val holdPromptMs: Long = HOLD_PROMPT_MS,
    private val closeMs: Long = CLOSE_MS,
    private val neverHeardCloseMs: Long = NEVER_HEARD_CLOSE_MS,
) {
    enum class Action { NONE, PROMPT, CLOSE }

    private var quietSince = -1L
    private var stage = 0
    private var hold = false
    private var heardAny = false

    /** 有人在说话(我方在播、对方在说或刚说完还没回):安静重新计时。 */
    fun busy(nowMs: Long) { quietSince = nowMs }

    /** 对方说了一句话;[onHold] 为对方让我们等。 */
    fun calleeSpoke(nowMs: Long, onHold: Boolean) {
        quietSince = nowMs
        stage = 0
        hold = onHold
        heardAny = true
    }

    fun tick(nowMs: Long): Action {
        if (quietSince < 0L) { quietSince = nowMs; return Action.NONE }
        val quiet = nowMs - quietSince
        return when {
            stage == 0 && quiet >= (if (hold) holdPromptMs else promptMs) -> { stage = 1; quietSince = nowMs; Action.PROMPT }
            stage == 1 && quiet >= (if (heardAny) closeMs else neverHeardCloseMs) -> { stage = 2; Action.CLOSE }
            else -> Action.NONE
        }
    }

    companion object {
        const val PROMPT_MS = 12_000L
        const val HOLD_PROMPT_MS = 40_000L
        const val CLOSE_MS = 10_000L
        const val NEVER_HEARD_CLOSE_MS = 15_000L
        const val PROMPT_LINE = "喂，您好，还听得到吗？"
        const val CLOSE_LINE = "那我先挂了，晚点再联系您，再见。"
        val HOLD = Regex("稍等|等一下|等一等|等等|等会|等下|查一下|查查|看一下|看看|问一下|问问|别挂|不要挂|马上|一会儿|一下哈")
    }
}
