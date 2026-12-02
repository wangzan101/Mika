package com.wangzan101.mika.peers

import com.wangzan101.mika.task.ConfirmationCopy

/**
 * 好友提供的文字（昵称、agent 名、人格简介、消息）一律先过这里再显示、再保存：去掉不可见字符与文字方向控制符、
 * 压缩空白、去掉控制字符（与确认卡 [ConfirmationCopy] 的基础清洗相同）。普通的冒号、「·」照原样保留——
 * 只有拼进确认卡这类「字段 · 字段」格式时，才在显示那一刻再替换形似分隔符的字符（见 ConfirmationCopy.plain）。
 * 最后按码点截断到上限，不切开代理对。
 */
object PeerText {
    const val MAX_NAME = 40
    const val MAX_PERSONA = 200
    /** 会话里一条消息、一个结果（代码点）。 */
    const val MAX_MESSAGE = 8000

    fun clean(text: String, max: Int): String = truncate(ConfirmationCopy.plainText(text), max)

    /**
     * 多行文字（会话里的消息、结果）：同样去掉不可见字符、文字方向控制符与控制字符，但保留换行与缩进；
     * 连续空行最多留一行。按纯文本显示，Markdown 由显示层决定渲不渲染。
     */
    fun cleanBlock(text: String, max: Int = MAX_MESSAGE): String {
        val kept = buildString {
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                i += Character.charCount(cp)
                when {
                    cp == '\n'.code || cp == '\t'.code -> appendCodePoint(cp)
                    Character.getType(cp) == Character.FORMAT.toInt() -> Unit   // 零宽字符、方向控制符
                    Character.isISOControl(cp) -> Unit
                    else -> appendCodePoint(cp)
                }
            }
        }
        return truncate(kept.replace(Regex("\n{3,}"), "\n\n").trim(), max)
    }

    private fun truncate(plain: String, max: Int): String {
        if (plain.codePointCount(0, plain.length) <= max) return plain
        return plain.substring(0, plain.offsetByCodePoints(0, max)).trimEnd()
    }
}
