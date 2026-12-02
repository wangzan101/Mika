package com.wangzan101.mika.peers

import com.wangzan101.mika.task.ConfirmationCopy

/**
 * 好友提供的文字（昵称、agent 名、人格简介、消息）一律先过这里再显示、再保存：去掉不可见字符与文字方向控制符、
 * 压缩空白、去掉控制字符，并把形似字段分隔的「·」「:」换掉——规则与确认卡（[ConfirmationCopy]）完全相同，
 * 伪造的「· 金额：」之类显示成一行普通文字。最后按码点截断到上限，不切开代理对。
 */
object PeerText {
    const val MAX_NAME = 40
    const val MAX_PERSONA = 200

    fun clean(text: String, max: Int): String {
        val plain = ConfirmationCopy.plain(text)
        if (plain.codePointCount(0, plain.length) <= max) return plain
        return plain.substring(0, plain.offsetByCodePoints(0, max)).trimEnd()
    }
}
