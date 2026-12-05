package com.wangzan101.mika.task

/**
 * 按 UTF-16 单元截到至多 [max] 个,不把一个字符切成两半:emoji 等增补字符是一对代理、占两个单元,切点落在中间时退一格——
 * 半个代理不是一个字符,界面上显示成替换字符。退了会空([max] 为 1、开头就是 emoji)时不退。
 */
internal fun String.takeWhole(max: Int): String {
    val end = max.coerceIn(0, length)
    return if (end - 1 > 0 && end < length && this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()) substring(0, end - 1) else substring(0, end)
}
