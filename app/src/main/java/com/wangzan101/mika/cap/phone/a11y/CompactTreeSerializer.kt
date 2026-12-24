package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.core.screen.uistate.UiElement

/**
 * Compact, low-token serializer for Accessibility UI trees.
 * Emits `[id] Role "Label" (x,y)` lines while stripping invisible/redundant wrappers.
 */
object CompactTreeSerializer {

    data class CompactTree(
        val text: String,
        val actionableCount: Int,
        val treeHash: Int,
    )

    fun serialize(packageName: String?, elements: List<UiElement>): CompactTree {
        val sb = StringBuilder()
        var actionable = 0
        var hash = 17
        hash = 31 * hash + (packageName?.hashCode() ?: 0)
        if (!packageName.isNullOrBlank()) {
            sb.append("app: ").append(packageName).append('\n')
        }
        for (el in elements) {
            val label = el.name.trim()
            val interactive = el.clickable || el.editable || el.scrollable || el.longClickable
            if (!interactive && label.isEmpty()) continue
            if (interactive) actionable++
            val flags = buildList {
                if (el.clickable) add("click")
                if (el.editable) add("edit")
                if (el.scrollable) add("scroll")
                if (el.longClickable && !el.clickable) add("long")
                if (el.focused) add("focus")
            }.joinToString(",")
            sb.append('[').append(el.ref.removePrefix("@e")).append("] ")
                .append(el.role.ifBlank { "View" })
            if (label.isNotEmpty()) {
                sb.append(" \"").append(label.replace('\n', ' ').take(80)).append('"')
            }
            if (flags.isNotEmpty()) {
                sb.append(' ').append(flags)
            }
            sb.append(" (").append(el.centerX).append(',').append(el.centerY).append(")\n")
            hash = 31 * hash + el.role.hashCode()
            hash = 31 * hash + label.hashCode()
            hash = 31 * hash + el.centerX
            hash = 31 * hash + el.centerY
        }
        return CompactTree(sb.toString().trimEnd(), actionable, hash)
    }
}
