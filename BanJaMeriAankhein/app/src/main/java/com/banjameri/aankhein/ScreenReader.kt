package com.banjameri.aankhein

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo

object ScreenReader {
    private fun role(n: AccessibilityNodeInfo) = n.className?.toString()?.substringAfterLast('.') ?: "View"
    private fun label(n: AccessibilityNodeInfo) =
        listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).filter { it.isNotBlank() }.joinToString(" / ")

    fun describeNode(n: AccessibilityNodeInfo): String {
        val r = Rect(); n.getBoundsInScreen(r)
        val st = buildList {
            if (n.isClickable) add("clickable"); if (n.isLongClickable) add("long-clickable")
            if (n.isCheckable) add(if (n.isChecked) "checked" else "unchecked")
            if (n.isEditable) add("editable"); if (n.isScrollable) add("scrollable")
            if (!n.isEnabled) add("disabled"); if (n.isSelected) add("selected")
            if (n.isFocused || n.isAccessibilityFocused) add("focused")
            if (Build.VERSION.SDK_INT >= 30) n.stateDescription?.let { add("state: $it") }
            if (Build.VERSION.SDK_INT >= 28 && n.isHeading) add("heading")
        }
        val id = n.viewIdResourceName?.let { " id=$it" } ?: ""
        return "${role(n)} \"${label(n)}\" [${st.joinToString(", ")}]$id bounds=${r.flattenToString()}"
    }

    fun tree(root: AccessibilityNodeInfo?): String {
        if (root == null) return ""
        val sb = StringBuilder()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || !n.isVisibleToUser || sb.length > 14000) return
            sb.append("  ".repeat(minOf(d, 10))).append(describeNode(n)).append('\n')
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }
        walk(root, 0)
        return sb.toString()
    }

    fun readableText(root: AccessibilityNodeInfo?): String {
        if (root == null) return ""
        val out = ArrayList<String>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || !n.isVisibleToUser) return
            val l = label(n); if (l.isNotBlank()) out.add(l)
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return out.joinToString(". ")
    }

    fun focused(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? =
        root?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) ?: root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    fun unlabeled(root: AccessibilityNodeInfo?): String {
        if (root == null) return ""
        val sb = StringBuilder()
        fun walk(n: AccessibilityNodeInfo?, parent: AccessibilityNodeInfo?) {
            if (n == null || !n.isVisibleToUser) return
            if ((n.isClickable || n.isLongClickable) && label(n).isBlank()) {
                val near = parent?.let { p -> (0 until p.childCount).mapNotNull { p.getChild(it)?.let(::label) }.filter { it.isNotBlank() } }.orEmpty()
                sb.append("- ").append(describeNode(n)).append(" | nearby text: ").append(near.joinToString("; ")).append('\n')
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), n)
        }
        walk(root, null)
        return sb.toString()
    }
}
