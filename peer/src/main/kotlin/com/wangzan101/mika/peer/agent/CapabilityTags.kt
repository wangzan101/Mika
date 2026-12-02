package com.wangzan101.mika.peer.agent

/**
 * agent 的能力标签。档案与名片里只存标签，显示文字由各端按自己的界面语言给出；
 * 目录外的标签（新版本加的、旧数据里的）原样保留、原样显示。
 */
object CapabilityTags {
    const val APP_OPERATE = "app.operate"
    const val WEB_BROWSE = "web.browse"
    const val FILES_MANAGE = "files.manage"
    const val CODE_RUN = "code.run"
    const val CALLS = "calls"
    const val AUTOMATION = "automation"

    /** 目录顺序即界面顺序。 */
    val ALL: List<String> = listOf(APP_OPERATE, WEB_BROWSE, FILES_MANAGE, CODE_RUN, CALLS, AUTOMATION)
}
