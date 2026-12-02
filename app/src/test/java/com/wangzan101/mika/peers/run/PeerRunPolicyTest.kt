package com.wangzan101.mika.peers.run

import com.wangzan101.mika.core.action.ActionRisk
import com.wangzan101.mika.core.cap.phone.PHONE
import com.wangzan101.mika.core.cap.sandbox.SANDBOX
import com.wangzan101.mika.core.cap.web.WEB
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.grant.PeerAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerRunPolicyTest {
    private val allTags = (CapabilityTags.ALL - setOf(CapabilityTags.CALLS, CapabilityTags.AUTOMATION)).toSet()

    private fun access(level: GrantLevel, tags: Set<String> = allTags, apps: Set<String>? = setOf("com.example.notes"), network: Boolean = true) =
        PeerAccess(level, tags, apps, network)

    @Test
    fun `每个等级拒的动词与归类表一致`() {
        for (level in GrantLevel.entries) for (code in listOf(false, true)) for (network in listOf(false, true)) {
            val tags = if (code) allTags else allTags - CapabilityTags.CODE_RUN
            val p = PeerRunPolicy.of(access(level, tags, network = network), isolatedWeb = true)
            for (v in Verb.entries) {
                val expected = when (PeerVerbs.classify(v)) {
                    VerbClass.Neutral -> false
                    VerbClass.OwnerOnly -> true
                    VerbClass.Input, VerbClass.FileWrite -> level == GrantLevel.READ
                    VerbClass.Code -> level == GrantLevel.READ || !code || !network
                    VerbClass.Share -> level != GrantLevel.FULL
                }
                assertEquals("$level code=$code network=$network $v", expected, v in p.deniedVerbs)
            }
        }
    }

    @Test
    fun `主人专属的动词在任何输入下都被拒`() {
        val ownerOnly = listOf(
            Verb.MemorySearch, Verb.MemorySave, Verb.NoticesRead, Verb.PhoneDataRead, Verb.SmsSend, Verb.RootCommand, Verb.PhoneCommand,
            Verb.SettingsSet, Verb.ScheduleTask, Verb.SpawnAgent, Verb.CallDial, Verb.ImageGenerate, Verb.ListDeviceFiles,
            Verb.WechatSendOwner, Verb.SelfOpenScreen, Verb.ViewUserScreen, Verb.HandToUser, Verb.RequestConfirmation,
        )
        for (level in GrantLevel.entries) for (network in listOf(false, true)) for (web in listOf(false, true)) {
            val p = PeerRunPolicy.of(access(level, network = network), isolatedWeb = web)
            assertTrue("$level", p.deniedVerbs.containsAll(ownerOnly))
            assertTrue("$level", ownerOnly.all { PeerVerbs.classify(it) == VerbClass.OwnerOnly })
        }
    }

    @Test
    fun `可读：看、滑、打开 App 与链接都给，点按输入不给`() {
        val p = PeerRunPolicy.of(access(GrantLevel.READ), isolatedWeb = true)
        for (v in listOf(Verb.Observe, Verb.Scroll, Verb.Swipe, Verb.Back, Verb.LaunchApp, Verb.OpenLink, Verb.Screenshot, Verb.ReadPage, Verb.AskUser)) {
            assertFalse("$v", v in p.deniedVerbs)
        }
        for (v in listOf(Verb.Tap, Verb.TypeText, Verb.PressKey, Verb.EvaluateJs, Verb.WriteFile, Verb.RunCommand, Verb.ShareText)) {
            assertTrue("$v", v in p.deniedVerbs)
        }
    }

    @Test
    fun `风险上限按等级`() {
        assertEquals(ActionRisk.Read, PeerRunPolicy.of(access(GrantLevel.READ), true).actionCeiling)
        assertEquals(ActionRisk.Change, PeerRunPolicy.of(access(GrantLevel.SCOPED_WRITE), true).actionCeiling)
        assertEquals(null, PeerRunPolicy.of(access(GrantLevel.FULL), true).actionCeiling)
    }

    @Test
    fun `能力是白名单：只可能有手机、网页、沙箱；不能隔离网页配置就不给网页`() {
        for (level in GrantLevel.entries) for (web in listOf(false, true)) {
            val p = PeerRunPolicy.of(access(level), isolatedWeb = web)
            assertTrue("$level", setOf(PHONE, WEB, SANDBOX).containsAll(p.capabilities))
            assertEquals("$level web=$web", web, WEB in p.capabilities)
        }
        assertEquals(setOf(PHONE), PeerRunPolicy.of(access(GrantLevel.FULL, setOf(CapabilityTags.APP_OPERATE)), true).capabilities)
        assertEquals(setOf(SANDBOX), PeerRunPolicy.of(access(GrantLevel.SCOPED_WRITE, setOf(CapabilityTags.FILES_MANAGE)), true).capabilities)
        assertEquals(emptySet<String>(), PeerRunPolicy.of(access(GrantLevel.FULL, emptySet()), true).capabilities)
    }

    @Test
    fun `App 范围与联网照授权传下去`() {
        val p = PeerRunPolicy.of(access(GrantLevel.SCOPED_WRITE, apps = setOf("a", "b"), network = false), true)
        assertEquals(setOf("a", "b"), p.allowedApps)
        assertFalse(p.network)
        assertEquals(null, PeerRunPolicy.of(access(GrantLevel.FULL, apps = null), true).allowedApps)
    }
}
