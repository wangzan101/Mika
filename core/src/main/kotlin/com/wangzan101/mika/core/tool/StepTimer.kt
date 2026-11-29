package com.wangzan101.mika.core.tool

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * 一次工具调用里时间花在哪:等界面稳定([settleMs])、一段一段打字([typeMs])。执行入口每次调用装一个(协程上下文),
 * core 和端口在等界面、打字的地方各自往里记;没装(别处调用)时什么也不记。只进运行记录,用来看一步慢在哪。
 *
 * 等界面会层层套(动作后等变化里再等安静):只量最外层那一次,里面的不重复记。
 */
class StepTimer : AbstractCoroutineContextElement(StepTimer) {
    private val settle = AtomicLong()
    private val type = AtomicLong()
    private val settleDepth = AtomicInteger()

    val settleMs: Long get() = settle.get()
    val typeMs: Long get() = type.get()

    companion object Key : CoroutineContext.Key<StepTimer> {
        /** 等界面稳定、等界面变化:[block] 的耗时记进 [settleMs](套在另一次等待里的不记)。 */
        suspend fun <T> settle(block: suspend () -> T): T {
            val t = coroutineContext[StepTimer] ?: return block()
            if (t.settleDepth.getAndIncrement() > 0) return try { block() } finally { t.settleDepth.decrementAndGet() }
            val start = System.nanoTime()
            try {
                return block()
            } finally {
                t.settle.addAndGet((System.nanoTime() - start) / 1_000_000)
                t.settleDepth.decrementAndGet()
            }
        }

        /** 像人一样一段一段打字:[block] 的耗时记进 [typeMs]。 */
        suspend fun <T> typing(block: suspend () -> T): T {
            val t = coroutineContext[StepTimer] ?: return block()
            val start = System.nanoTime()
            try {
                return block()
            } finally {
                t.type.addAndGet((System.nanoTime() - start) / 1_000_000)
            }
        }
    }
}
