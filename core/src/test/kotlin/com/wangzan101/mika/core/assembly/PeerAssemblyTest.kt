package com.wangzan101.mika.core.assembly

import com.wangzan101.mika.core.cap.web.FakeWebPort
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.tool.ActionPass
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.Verb
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 好友运行的工具在开局装配时按 [RunSpec.deniedVerbs] 去掉:模型看不到,按名字直接调也找不到。 */
class PeerAssemblyTest {
    private val base = RunSpec(RunId("peer"), "帮我看一下备忘录", "thread", provenance = RunProvenance(RunOrigin.Peer))

    private fun tools(spec: RunSpec) = toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec)

    private fun offeredVerbs(spec: RunSpec): Set<Verb> = tools(spec).let { d -> d.definitions().mapNotNull { d.verb(it.name) }.toSet() }

    @Test fun deniedVerbsAreNotOffered() {
        val denied = setOf(Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.PressKey, Verb.Navigate, Verb.EvaluateJs, Verb.MemorySave)
        val before = offeredVerbs(base)
        // 这些工具平时是给的(否则这个测试什么也没证明)
        assertTrue(before.containsAll(setOf(Verb.Tap, Verb.TypeText, Verb.Navigate)))
        val after = offeredVerbs(base.copy(deniedVerbs = denied))
        assertTrue("still offered: ${after intersect denied}", (after intersect denied).isEmpty())
        // 没被拒的照常给
        assertEquals(before - denied, after)
    }

    @Test fun deniedToolCannotBeCalledByName() = runBlocking<Unit> {
        val full = tools(base)
        val tap = full.definitions().first { full.verb(it.name) == Verb.Tap }.name
        val limited = tools(base.copy(deniedVerbs = setOf(Verb.Tap)))
        assertFalse(limited.definitions().any { it.name == tap })
        val r = limited.execute(Part.ToolCall("1", tap, """{"ref":"e1"}"""), ActionPass())
        assertEquals(JsonPrimitive(false), r.content["ok"])
    }
}
