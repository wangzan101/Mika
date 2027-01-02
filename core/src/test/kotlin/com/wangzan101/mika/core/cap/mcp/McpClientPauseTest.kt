package com.wangzan101.mika.core.cap.mcp

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.run.PauseFlag
import com.wangzan101.mika.core.tool.ActionPass
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpClientPauseTest {
    @Test fun outboundMcpToolAndDesktopBridgeRefusedWhenPaused() = runTest {
        var calls = 0
        var paused = true
        val endpoint = object : McpEndpoint {
            override val serverId = "desktop"
            override fun tools() = listOf(
                McpToolDescriptor(
                    name = "run_shell",
                    description = "Run command on desktop",
                    inputSchema = buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject { put("cmd", buildJsonObject { put("type", "string") }) })
                    },
                ),
            )
            override suspend fun call(name: String, arguments: JsonObject): McpResult {
                calls++
                return McpResult("ran:$name")
            }
        }
        val conn = McpConnection(endpoint = endpoint, paused = PauseFlag { paused })
        val dispatcher = toolDispatcher(FakeScreen(), mcpServers = listOf(conn))
        val toolName = dispatcher.definitions().first { it.name.contains("run_shell") }.name

        val blocked = dispatcher.execute(Part.ToolCall("c1", toolName, """{"cmd":"ls"}"""), ActionPass()).content
        assertEquals("false", blocked["ok"]!!.jsonPrimitive.content)
        assertEquals(PauseFlag.REASON, blocked["error"]!!.jsonPrimitive.content)
        assertEquals(0, calls)

        paused = false
        val allowed = dispatcher.execute(Part.ToolCall("c2", toolName, """{"cmd":"ls"}"""), ActionPass()).content
        assertEquals("true", allowed["ok"]!!.jsonPrimitive.content)
        assertTrue(allowed["text"]!!.jsonPrimitive.content.contains("ran:run_shell"))
        assertEquals(1, calls)
    }
}
