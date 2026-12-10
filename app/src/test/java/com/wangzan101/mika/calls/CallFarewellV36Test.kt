package com.wangzan101.mika.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallFarewellV36Test {
    @Test fun appointmentStyleClosingsAreAssistantClosings() {
        val yes = listOf(
            "嗯嗯，好的。好呀，谢谢您，那周五见。", "好的，谢谢您，再见！", "那麻烦您了，再见！",
            "好的，那我们到时候见。", "谢谢，明天见。", "那我先挂了，晚点再联系您，再见。", "好，回头见啦",
            "謝謝您，那周五見。", "好的，星期六见",
        )
        assertEquals(emptyList<String>(), yes.filterNot(CallFarewellPolicy::isAssistantClosing))
        val no = listOf(
            "那我们明天见面聊？", "周五见可以吗？", "好的，周五晚上六点半。", "麻烦帮我订周五六点半。",
            "您可以说：再见。", "对方说，周五见。", "明天见面再说", "好的，谢谢。",
        )
        assertEquals(emptyList<String>(), no.filter(CallFarewellPolicy::isAssistantClosing))
    }

    @Test fun silentCallerThenGoodbyeHangsUpAfterPlayback() {
        val turn = CallFarewellPlayback()
        turn.afterPairedFlush()
        turn.callerSilent()
        turn.audioStarted()
        turn.audio(9_600)
        turn.assistantFinal("那我先挂了，晚点再联系您，再见。")
        turn.audioEnded()
        val fence = turn.takeFence()
        assertNotNull(fence)
        assertTrue(fence!!.explicit)
    }

    @Test fun lastCallOnDecemberFifthWouldHaveHungUp() {
        val turn = CallFarewellPlayback()
        turn.afterPairedFlush()
        turn.callerFinal("没问题。", complete = true)
        turn.audioStarted()
        turn.audio(4_800)
        turn.assistantFinal("嗯嗯，好的。好呀，谢谢您，那周五见。")
        turn.audioEnded()
        assertNotNull(turn.takeFence())
    }
}
