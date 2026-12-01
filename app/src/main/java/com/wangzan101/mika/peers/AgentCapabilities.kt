package com.wangzan101.mika.peers

import com.wangzan101.mika.peer.agent.Capability

/**
 * 能力清单目录（P0 固定集）：创建 agent 时从目录里勾选，
 * 名片展示与授权白名单都以 tag 为依据。
 */
object AgentCapabilities {
    val catalog = listOf(
        Capability("app.operate", "操作应用"),
        Capability("web.browse", "浏览网页"),
        Capability("files.manage", "文件与表格"),
        Capability("code.run", "跑代码"),
        Capability("calls", "接打电话"),
        Capability("automation", "定时任务"),
    )

    /** 目录外的 tag 原样返回（旧数据兼容）。 */
    fun label(tag: String): String = catalog.firstOrNull { it.tag == tag }?.description ?: tag

    fun byTag(tag: String): Capability? = catalog.firstOrNull { it.tag == tag }
}
