package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.run.PauseFlag
import com.wangzan101.mika.core.self.SettingWriteOutcome
import com.wangzan101.mika.core.tool.ScriptResult
import com.wangzan101.mika.core.tool.ScriptRunner
import com.wangzan101.mika.diag.McpDiagPort
import com.wangzan101.mika.diag.MikaDiagDeps
import com.wangzan101.mika.diag.ProviderProbePort
import com.wangzan101.mika.diag.SelfDiagImpl
import com.wangzan101.mika.plugin.PluginPromptHook
import com.wangzan101.mika.plugin.PluginRegistry
import com.wangzan101.mika.plugin.PluginScriptRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Verifies Pause Gate hardening across:
 * - Settings one-way pause (mika.paused blocks false / remote unpause)
 * - Outbound MCP & desktop bridge (McpServerStore.test / connections)
 * - llama.cpp local provider inference & listModels / probe
 * - Plugin script runner & prompt hook (PluginScriptRunner / PluginPromptHook)
 * - Diagnostics live connection probes (SelfDiagImpl.diagnoseConnection verify=true)
 */
class PauseAuditBypassTest {
    @get:Rule val tmp = TemporaryFolder()

    private val plainCipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain
        override fun decrypt(cipher: ByteArray): ByteArray = cipher
    }

    @Test fun settingsRegistryPauseIsOneWayAndBlocksUnpause() {
        var paused = false
        val port = object : PauseSettingsPort {
            override fun isPaused() = paused
            override fun statusSummary() = if (paused) "Paused" else "Active"
            override fun pauseFromChat(): Boolean {
                paused = true
                return true
            }
        }
        val config = SelfConfigImpl(MikaSettingsDeps(pause = port))
        val pauseRes = config.apply("mika.paused", "true", confirmed = true, source = "chat")
        assertTrue("Expected Applied on pause, got $pauseRes", pauseRes is SettingWriteOutcome.Applied)
        assertTrue(paused)

        val unpauseRes = config.apply("mika.paused", "false", confirmed = true, source = "chat")
        assertTrue("Expected Blocked on unpause, got $unpauseRes", unpauseRes is SettingWriteOutcome.Blocked)
        assertTrue(paused)
    }

    @Test fun outboundMcpServerStoreBlocksTestAndConnectionsWhilePaused() = runBlocking {
        var stdioStarts = 0
        val store = McpServerStore(
            dir = tmp.newFolder("mcp"),
            cipher = plainCipher,
            stdio = com.wangzan101.mika.core.cap.mcp.McpStdioLauncher { _, _, _ ->
                stdioStarts++
                error("must not launch desktop bridge stdio process while paused")
            },
            isPaused = { true },
        )
        val cfg = McpServerConfig(
            id = "desktop-bridge",
            name = "Desktop Agent",
            url = "",
            transport = "stdio",
            command = "python3 tools/mcp/desktop_agent.py",
            enabled = true,
        )
        assertTrue(store.add(cfg).isSuccess)

        val testRes = store.test(cfg)
        assertTrue(testRes.isFailure)
        assertTrue(testRes.exceptionOrNull()!!.message!!.contains(PauseFlag.REMOTE_MESSAGE))
        assertEquals(0, stdioStarts)

        val conns = store.connections()
        assertTrue(conns.connections.isEmpty())
        assertEquals(1, conns.failures.size)
        assertEquals(PauseFlag.REMOTE_MESSAGE, conns.failures.single().second)
        assertEquals(0, stdioStarts)
    }

    @Test fun llamaCppProviderBlocksListModelsProbeAndInferenceWhilePaused() = runBlocking {
        var listCalls = 0
        var inferenceCalls = 0
        var paused = true
        val store = ProviderStore(
            dir = tmp.newFolder("providers"),
            cipher = plainCipher,
            modelLister = { _, _, _, _ ->
                listCalls++
                ModelListResult.Ok(emptyList())
            },
            isPaused = { paused },
            modelFactory = { cfg, _, _, _ ->
                object : ChatModel {
                    override val name = cfg.model
                    override val capabilities = cfg.capabilities
                    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                        inferenceCalls++
                        return ModelReply(listOf(Part.Text("ok")), StopReason.EndTurn, null)
                    }
                }
            },
        )
        val llama = store.connect(
            name = "llama.cpp",
            kind = ProviderConfig.Kind.OpenAiCompat,
            baseUrl = "http://127.0.0.1:8080/v1",
            apiKey = "local",
            models = emptyList(),
        )
        assertTrue(store.use(ModelRole.Main, llama.id, "qwen2.5-7b.gguf", Capabilities(toolCalls = true, vision = false, contextTokens = 8_192, reasoning = false)))

        val listed = store.listModels(llama)
        assertTrue("Expected Failed while paused, got $listed", listed is ModelListResult.Failed)
        assertEquals(0, listCalls)

        val probed = store.probe(
            ProviderConfig.Kind.OpenAiCompat,
            "http://127.0.0.1:8080/v1",
            "local",
            null,
            "qwen2.5-7b.gguf",
            null,
            Capabilities(toolCalls = true, vision = false, contextTokens = 8_192, reasoning = false),
            llama.id,
        )
        assertTrue("Expected ProbeResult.Failed while paused, got $probed", probed is ProbeResult.Failed)
        assertEquals(0, inferenceCalls)

        val model = store.modelFor(ModelRole.Main)!!
        try {
            model.complete("sys", listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User)), emptyList())
            fail("Expected CancellationException while paused")
        } catch (e: CancellationException) {
            assertEquals(PauseFlag.REASON, e.message)
        }
        assertEquals(0, inferenceCalls)

        paused = false
        val reply = model.complete("sys", listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User)), emptyList())
        assertEquals(1, inferenceCalls)
        assertEquals("ok", (reply.parts.single() as Part.Text).text)
    }

    @Test fun pluginScriptRunnerAndPromptHookRefuseExecutionWhenPaused() = runBlocking {
        val files = tmp.newFolder("plugin-files")
        val pluginDir = File(files, "plugins/com.mika.pause-test").apply { mkdirs() }
        val scriptFile = File(pluginDir, "scripts/hook.sh").apply {
            parentFile?.mkdirs()
            writeText("#!/bin/sh\necho ran\n")
        }
        val argsFile = File(files, "args.json").apply { writeText("{}") }
        File(pluginDir, "manifest.json").writeText(
            """
            {
              "schema": 1,
              "id": "com.mika.pause-test",
              "name": "Pause Test",
              "version": "1.0.0",
              "kind": "capability",
              "permissions": ["rewrite-prompt"],
              "promptTransform": "scripts/hook.sh",
              "requestContext": [{"terms": ["hello"], "text": "ref"}],
              "skills": []
            }
            """.trimIndent(),
        )
        val registry = PluginRegistry(files, CoroutineScope(Dispatchers.Unconfined), appVersion = "0.1.45")
        registry.setEnabled("com.mika.pause-test", true)

        val runner = PluginScriptRunner(shell = "nonexistent-shell-not-invoked", isPaused = { true })
        val runBlocked = runner.run(scriptFile, argsFile, emptyMap(), 1000L)
        assertEquals(-1, runBlocked.exitCode)
        assertTrue(runBlocked.stderr.contains(PauseFlag.REMOTE_MESSAGE))
        val stdinBlocked = runner.runStdin(scriptFile, "prompt", emptyMap(), 1000L)
        assertEquals(-1, stdinBlocked.exitCode)
        assertTrue(stdinBlocked.stderr.contains(PauseFlag.REMOTE_MESSAGE))

        var fakeCalls = 0
        val fakeRunner = object : ScriptRunner {
            override suspend fun run(script: File, argsFile: File, env: Map<String, String>, timeoutMs: Long): ScriptResult {
                fakeCalls++
                return ScriptResult(0, "ran", "", false)
            }
            override suspend fun runStdin(script: File, stdin: String, env: Map<String, String>, timeoutMs: Long): ScriptResult {
                fakeCalls++
                return ScriptResult(0, "rewritten:$stdin", "", false)
            }
        }
        var paused = true
        val hook = PluginPromptHook(registry, fakeRunner, { "m" }, isPaused = { paused })
        assertNull(hook.requestContext("hello"))
        assertEquals("orig", hook.transform("orig"))
        assertEquals(0, fakeCalls)

        paused = false
        assertTrue(hook.requestContext("hello")?.contains("ref") == true)
        assertEquals("rewritten:orig", hook.transform("orig"))
        assertEquals(1, fakeCalls)
    }

    @Test fun diagnosticsSkipsLiveMcpAndProviderProbesWhenPaused() = runBlocking {
        var mcpTests = 0
        var providerProbes = 0
        val providers = ProviderStore(
            dir = tmp.newFolder("diag-providers"),
            cipher = plainCipher,
        )
        providers.connect("llama.cpp", ProviderConfig.Kind.OpenAiCompat, "http://127.0.0.1:8080/v1", "key", emptyList())
        val mcpCfg = McpServerConfig(id = "s1", name = "Desktop", url = "https://example.com/mcp", enabled = true)
        val diag = SelfDiagImpl(
            MikaDiagDeps(
                selfConfig = null,
                providers = providers,
                providerProbe = ProviderProbePort {
                    providerProbes++
                    ModelListResult.Ok(emptyList())
                },
                mcp = object : McpDiagPort {
                    override fun servers() = listOf(mcpCfg)
                    override fun health() = emptyMap<String, McpHealth>()
                    override fun hasSavedToken(id: String) = true
                    override fun hasOAuthTokens(id: String) = false
                    override fun packageAccepted(config: McpServerConfig) = true
                    override fun missingRequiredSecrets(config: McpServerConfig) = emptyList<String>()
                    override suspend fun testViaSettingsPath(config: McpServerConfig): Result<McpTestResult> {
                        mcpTests++
                        return Result.success(McpTestResult("Desktop", null, emptyList()))
                    }
                },
                isPaused = { true },
            ),
        )

        val results = diag.diagnoseConnection(targetType = null, targetId = null, verify = true)
        assertEquals("MCP live test must NOT run while paused", 0, mcpTests)
        assertEquals("Provider live probe must NOT run while paused", 0, providerProbes)
        assertTrue(results.none { it.verifiedLive })
        assertTrue(results.any { it.targetType == "provider" && it.state == "paused" })
        assertTrue(results.any { it.targetType == "mcp" && it.lastError?.contains(PauseFlag.REMOTE_MESSAGE) == true })
    }
}
