package com.pocketagent.app.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

data class UiElementSnapshot(
    val index: Int,
    val text: String,
    val contentDesc: String,
    val viewId: String,
    val centerX: Int,
    val centerY: Int,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean
)

data class ParsedScreen(
    val packageName: String,
    val formattedTree: String,
    val elements: List<UiElementSnapshot>
)

object ScreenTreeParser {
    private const val MAX_ELEMENTS = 120
    private const val MAX_TEXT_LEN = 80
    private const val MAX_DESC_LEN = 60

    fun parse(root: AccessibilityNodeInfo): ParsedScreen {
        val packageName = root.packageName?.toString().orEmpty().ifBlank { "unknown" }
        val elements = ArrayList<UiElementSnapshot>(64)
        val lines = StringBuilder()
        val rect = Rect()

        traverse(root, rect, elements)

        lines.appendLine("App: $packageName | Elements: ${elements.size}")
        for (el in elements) {
            lines.append('[').append(el.index).append("] ")
            val label = buildLabel(el.text, el.contentDesc)
            if (label.isNotEmpty()) {
                lines.append('"').append(label).append('"')
            } else {
                lines.append("\"(no-label)\"")
            }

            if (el.viewId.isNotEmpty()) {
                lines.append(" | id=").append(el.viewId)
            }

            val flags = buildFlags(el)
            if (flags.isNotEmpty()) {
                lines.append(" | ").append(flags)
            }

            lines.append(" | (").append(el.centerX).append(',').append(el.centerY).appendLine(')')
        }

        return ParsedScreen(
            packageName = packageName,
            formattedTree = lines.toString().trimEnd(),
            elements = elements
        )
    }

    private fun traverse(
        node: AccessibilityNodeInfo,
        rect: Rect,
        out: MutableList<UiElementSnapshot>
    ) {
        if (out.size >= MAX_ELEMENTS) return
        if (!node.isVisibleToUser) return

        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return

        val text = cleanText(node.text?.toString(), MAX_TEXT_LEN)
        val desc = cleanText(node.contentDescription?.toString(), MAX_DESC_LEN)
        val shortId = node.viewIdResourceName?.substringAfterLast('/')?.trim().orEmpty()
        val clickable = node.isClickable
        val editable = node.isEditable
        val scrollable = node.isScrollable

        val isMeaningful = text.isNotEmpty() || desc.isNotEmpty() || clickable || editable
        if (isMeaningful) {
            out.add(
                UiElementSnapshot(
                    index = out.size + 1,
                    text = text,
                    contentDesc = desc,
                    viewId = shortId,
                    centerX = rect.centerX(),
                    centerY = rect.centerY(),
                    isClickable = clickable,
                    isEditable = editable,
                    isScrollable = scrollable
                )
            )
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= MAX_ELEMENTS) break
            val child = node.getChild(i) ?: continue
            traverse(child, rect, out)
        }
    }

    private fun cleanText(raw: String?, maxLen: Int): String {
        if (raw.isNullOrBlank()) return ""
        val singleLine = raw.replace(Regex("\\s+"), " ").trim()
        return if (singleLine.length > maxLen) {
            singleLine.take(maxLen - 1) + "…"
        } else {
            singleLine
        }
    }

    private fun buildLabel(text: String, desc: String): String {
        return when {
            text.isNotEmpty() && desc.isNotEmpty() && !text.equals(desc, ignoreCase = true) ->
                "$text ($desc)"
            text.isNotEmpty() -> text
            desc.isNotEmpty() -> desc
            else -> ""
        }
    }

    private fun buildFlags(el: UiElementSnapshot): String {
        val parts = ArrayList<String>(3)
        if (el.isClickable) parts.add("click")
        if (el.isEditable) parts.add("edit")
        if (el.isScrollable) parts.add("scroll")
        return parts.joinToString(",")
    }
}
