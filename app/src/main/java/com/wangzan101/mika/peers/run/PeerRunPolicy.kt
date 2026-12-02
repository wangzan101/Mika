package com.wangzan101.mika.peers.run

import com.wangzan101.mika.core.action.ActionRisk
import com.wangzan101.mika.core.cap.phone.PHONE
import com.wangzan101.mika.core.cap.sandbox.SANDBOX
import com.wangzan101.mika.core.cap.web.WEB
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.peer.agent.CapabilityTags
import com.wangzan101.mika.peer.grant.GrantLevel
import com.wangzan101.mika.peer.grant.PeerAccess

/**
 * 把好友授权（[PeerAccess]：等级、能力标签、App 范围、联网）翻译成一次运行的具体限制：
 * 装配时给哪些能力、拒哪些动词、屏上动作的风险上限、App 允许名单、沙箱能不能联网。
 */
data class PeerRunPolicy(
    /** → RunSpec.capabilities：白名单，主人的其它能力（通话、手机数据、插件、MCP、生成图片音视频……）一律不装。 */
    val capabilities: Set<String>,
    /** → RunSpec.deniedVerbs。 */
    val deniedVerbs: Set<Verb>,
    /** → RunProvenance.actionCeiling；null（完全允许）不另设上限，仍按「不在手机上」的规则拒付款与不可逆。 */
    val actionCeiling: ActionRisk?,
    /** → App 访问的允许名单；null 不限（只有完全允许）。 */
    val allowedApps: Set<String>?,
    /** 沙箱能不能联网（还要主人的沙箱设置本身允许）。 */
    val network: Boolean,
) {
    companion object {
        /**
         * [isolatedWeb]：能不能给这次运行一套独立的网页配置（不带主人的登录）。不能时不给网页能力——
         * 宁可少一种能力，也不让好友用上主人的登录态。
         */
        fun of(a: PeerAccess, isolatedWeb: Boolean): PeerRunPolicy {
            val caps = buildSet {
                if (CapabilityTags.APP_OPERATE in a.tags) add(PHONE)
                if (CapabilityTags.WEB_BROWSE in a.tags && isolatedWeb) add(WEB)
                if (CapabilityTags.FILES_MANAGE in a.tags || CapabilityTags.CODE_RUN in a.tags) add(SANDBOX)
            }
            val denied = Verb.entries.filterTo(mutableSetOf()) { v ->
                when (PeerVerbs.classify(v)) {
                    VerbClass.Neutral -> false
                    VerbClass.OwnerOnly -> true
                    VerbClass.Input, VerbClass.FileWrite -> a.level == GrantLevel.READ
                    // 可读一律不给跑代码（求值时已去掉 code.run，这里再拦一道，不依赖上游）；
                    // 沙箱还不能按次断网（联网跟着主人的沙箱设置），所以没有联网授权也不给跑代码
                    VerbClass.Code -> a.level == GrantLevel.READ || CapabilityTags.CODE_RUN !in a.tags || !a.network
                    VerbClass.Share -> a.level != GrantLevel.FULL
                }
            }
            val ceiling = when (a.level) {
                GrantLevel.READ -> ActionRisk.Read
                GrantLevel.SCOPED_WRITE -> ActionRisk.Change
                GrantLevel.FULL -> null
            }
            return PeerRunPolicy(caps, denied, ceiling, a.apps, a.network)
        }
    }
}

enum class VerbClass {
    /** 都给（屏上动作仍受风险上限与 App 范围约束）。 */
    Neutral,
    /** 点按、输入、页面脚本一类：可读不给。 */
    Input,
    /** 写文件：可读不给。 */
    FileWrite,
    /** 跑代码：可读不给，授权里没有 code.run 不给，没有联网授权也不给（沙箱还不能按次断网）。 */
    Code,
    /** 分享出去：只有完全允许给。 */
    Share,
    /** 主人专属：永不给（记忆、通知、短信与通讯录、自身设置、定时、root、通话、设备文件、生成媒体……）。 */
    OwnerOnly,
}

object PeerVerbs {
    /**
     * 每个动词归一类。**不带 else**：以后加了新动词这里编译不过，逼着人归类（拿不准就归 [VerbClass.OwnerOnly]）。
     */
    fun classify(v: Verb): VerbClass = when (v) {
        Verb.Observe, Verb.ListElements, Verb.Query, Verb.Collect, Verb.PhoneFind, Verb.PhoneExtract, Verb.PhoneEvent,
        Verb.Screenshot, Verb.ViewPastScreens, Verb.Describe, Verb.FindVisually, Verb.Diagnose,
        Verb.Scroll, Verb.Swipe, Verb.Back, Verb.ListApps, Verb.LaunchApp, Verb.OpenLink, Verb.AppAfterTask,
        Verb.Navigate, Verb.ReadPage, Verb.Tabs, Verb.Downloads, Verb.SiteMode, Verb.Capture, Verb.WaitFor,
        Verb.ReadFile, Verb.SearchFiles, Verb.ListFiles, Verb.ViewImage,
        Verb.Wait, Verb.AskUser, Verb.HandleObstacle, Verb.EndNotDone,
        Verb.KnowledgeSearch, Verb.KnowledgeRead, Verb.SkillSearch, Verb.SkillRead, Verb.HistoryRead, Verb.WebSearch,
        -> VerbClass.Neutral

        Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.PressKey, Verb.PhoneGesture, Verb.PhoneDialog, Verb.PhoneRun, Verb.DoEach,
        Verb.Interact, Verb.Upload, Verb.EvaluateJs, Verb.Script, Verb.SiteCommand,
        -> VerbClass.Input

        Verb.WriteFile, Verb.EditFile -> VerbClass.FileWrite

        Verb.RunCommand, Verb.RunBundledScript, Verb.JobStatus, Verb.JobOutput, Verb.JobStop -> VerbClass.Code

        Verb.ShareText, Verb.ShareAudio, Verb.ShareImage, Verb.ShareVideo -> VerbClass.Share

        // shell 身份命令绕过应用访问边界；root 同理
        Verb.PhoneCommand, Verb.RootCommand,
        Verb.ViewUserScreen, Verb.RequestConfirmation, Verb.HandToUser, Verb.TakeUserApp, Verb.PresentToUser, Verb.KeepOpen,
        Verb.SmsLogin, Verb.SmsSend, Verb.PhoneDataRead, Verb.PhoneDataWrite,
        Verb.SetAlarm, Verb.SetTimer, Verb.ShowAlarms, Verb.AddCalendarEvent, Verb.BulkAddCalendarEvents, Verb.SetWheel,
        Verb.PluginScript, Verb.ShareFile, Verb.ListFolderFiles,
        Verb.ListDeviceFiles, Verb.CopyDeviceFile, Verb.CopyMediaToWorkspace, Verb.SearchDeviceFiles,
        Verb.ListDeviceDirectoryHints, Verb.UpdateDeviceDirectoryDescription,
        Verb.AudioGenerate, Verb.AudioSave, Verb.AudioTranscribe, Verb.Speak,
        Verb.ImageGenerate, Verb.ImageEdit, Verb.ImageSave,
        Verb.VideoFrames, Verb.VideoInfo, Verb.VideoSave, Verb.VideoGenerate,
        Verb.MiniAppOpen, Verb.MiniAppQuery, Verb.MiniAppRun, Verb.MiniAppUndo, Verb.MiniAppSave,
        Verb.CallState, Verb.CallDial, Verb.CallAnswer, Verb.CallHangup, Verb.CallTakeover,
        Verb.SkillSave, Verb.SkillImport, Verb.MemorySearch, Verb.MemorySave, Verb.MemoryEdit, Verb.ProfileEdit,
        Verb.NoticesRead, Verb.WechatSendOwner, Verb.TaskMemorySearch, Verb.TaskMemoryTimeline, Verb.TaskMemoryStep,
        Verb.ScheduleTask, Verb.SpawnAgent, Verb.SettingsList, Verb.SettingsSet,
        Verb.SelfStatus, Verb.SelfOpenScreen, Verb.SelfOpenFile, Verb.SelfNotify, Verb.SelfCopy,
        Verb.SelfOpenBrowser, Verb.SelfSearch, Verb.SelfSites, Verb.SelfLogin, Verb.SelfConfirmLogin, Verb.SelfFavorites, Verb.SelfUserPage,
        -> VerbClass.OwnerOnly
    }
}
