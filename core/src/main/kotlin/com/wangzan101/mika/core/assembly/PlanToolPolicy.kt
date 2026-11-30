package com.wangzan101.mika.core.assembly

import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.trigger.TriggerSource

/**
 * 非用户建的定时计划在无人值守时不能用的动作:任意代码执行、批量读取手机数据、直接外发。
 *
 * 计划正文来自模型或外部 App,进了计划之后仍可能被注入改写;用户手建的计划不受这张表影响。
 * 这里按动词收口,不按工具名:同一动作换了界面/能力,限制照样生效。
 */
internal val NON_USER_PLAN_DENIED: Set<Verb> = setOf(
    // 任意代码与脚本
    Verb.RunCommand, Verb.RunBundledScript, Verb.PluginScript, Verb.RootCommand,
    // 网页里的脚本执行
    Verb.EvaluateJs, Verb.Script, Verb.SiteCommand,
    // 直接把内容或文件交出去
    Verb.Upload, Verb.ShareFile, Verb.ShareText, Verb.ShareAudio, Verb.ShareImage, Verb.ShareVideo,
    Verb.SmsSend,
    // 批量读取手机里的私人数据
    Verb.PhoneDataRead, Verb.ListDeviceFiles, Verb.CopyDeviceFile, Verb.SearchDeviceFiles,
)

/** 非用户计划要拿掉这个动作;用户手建的计划和别的来源都不受影响。 */
internal fun planDenies(origin: RunOrigin, source: TriggerSource?, verb: Verb): Boolean =
    origin == RunOrigin.Trigger && source != TriggerSource.User && verb in NON_USER_PLAN_DENIED
