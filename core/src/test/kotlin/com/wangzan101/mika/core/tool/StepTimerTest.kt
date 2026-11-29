package com.wangzan101.mika.core.tool

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StepTimerTest {
    /** 等待套等待只量外层;没装计时器时照常执行、什么也不记;子步装自己的,不记进外层。 */
    @Test fun nestedSettleCountedOnceAndInnerTimerShadowsOuter() = runBlocking {
        val outer = StepTimer()
        val inner = StepTimer()
        assertEquals(7, StepTimer.settle { 7 })
        withContext(outer) {
            StepTimer.settle { Thread.sleep(30); StepTimer.settle { Thread.sleep(30) } }
            StepTimer.typing { Thread.sleep(20) }
            withContext(inner) { StepTimer.settle { Thread.sleep(40) } }
        }
        assertTrue(outer.settleMs in 60..150)
        assertTrue(outer.typeMs >= 20)
        assertTrue(inner.settleMs >= 40)
        assertEquals(0L, inner.typeMs)
    }
}
