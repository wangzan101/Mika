package com.wangzan101.mika.peers.run

import com.wangzan101.mika.core.run.RunOrigin

/**
 * 好友运行装配工具时去掉主人私有的端口。非好友运行一律照旧（[allows] 恒为 true）。
 * 能力白名单（[PeerRunPolicy.capabilities]）与拒绝的动词已经挡住了这些工具，这里再从端口上拿掉一层：
 * 以后有人改了归类或白名单，主人的数据也到不了好友运行里。
 */
object PeerToolPorts {
    enum class Port {
        /** 短信、通讯录、通话记录、健康、相册。 */
        PhoneData,
        /** 相册里的文件复制进工作区。 */
        MediaImporter,
        PhoneCalls,
        Root,
        /** settings_list / settings_set。 */
        SelfConfig,
        Memory,
        Profile,
        TaskMemory,
        /** 主人写下、导入的个人技能（只留内置技能）。 */
        PersonalSkills,
        SkillFetch,
        Plugins,
        /** 主人配的 MCP 服务可能连着主人的电脑。 */
        Mcp,
        /** 生成图片、音频、视频与转写：花主人的钱。 */
        Image,
        Audio,
        Video,
        Transcribe,
        /** 小应用里是主人的数据。 */
        MiniApps,
        /** 网页搜索：花主人的搜索额度；只在授权联网时给。 */
        WebSearch,
    }

    fun allows(origin: RunOrigin, port: Port, network: Boolean): Boolean =
        origin != RunOrigin.Peer || (port == Port.WebSearch && network)
}
