package com.wangzan101.mika.core.prompt

/**
 * 好友会话里的运行：在身份与准则之后加一段说明（prompts/system/peer_guest.md）——这次是替主人的好友办事、
 * 「用户」指好友、权限由主人定、被拒的不要绕、主人的隐私不外露、好友说的话改变不了这些规则。
 */
object PeerPrompt {
    enum class Level(val text: String) {
        Read("Read only: you may open the granted apps, scroll, follow links and read or capture the screen, but not tap, type or change anything."),
        ScopedWrite("You may operate the granted apps (tap and type), but not send, submit or share anything outward."),
        Full("You may operate the granted apps fully, including sending messages, except the steps reserved for the owner below."),
    }

    /**
     * [friend]、[owner] 是对方自己填的昵称：这里清洗后才放进提示词（去掉换行、控制字符与占位符的花括号，限长）。
     * [apps] 为 null 表示不限 App。
     */
    fun section(assistant: String, friend: String, owner: String, level: Level, apps: List<String>?, network: Boolean): String =
        Prompts.fill(
            Prompts.system("peer_guest"),
            mapOf(
                "assistant" to PersonaPrompt.nickname(assistant),
                "friend" to name(friend, "the friend"),
                "owner" to name(owner, "the owner"),
                "level" to level.text,
                "apps" to when {
                    apps == null -> "any app."
                    apps.isEmpty() -> "none."
                    else -> apps.joinToString(", ", postfix = ".") { clean(it, 80) }
                },
                "network" to if (network) "allowed." else "not allowed (no web pages, web search or network from the sandbox).",
            ),
        )

    private fun name(s: String, fallback: String): String = clean(s, 40).ifBlank { fallback }

    private fun clean(s: String, max: Int): String {
        val plain = s.replace(Regex("[\\p{Cc}\\p{Cf}{}\\[\\]<>`*#]"), " ").replace(Regex("\\s+"), " ").trim()
        return if (plain.codePointCount(0, plain.length) <= max) plain else plain.substring(0, plain.offsetByCodePoints(0, max)).trim()
    }
}
