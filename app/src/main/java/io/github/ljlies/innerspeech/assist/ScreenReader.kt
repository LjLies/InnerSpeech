// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.assist

import android.app.assist.AssistStructure
import android.graphics.Rect
import android.text.InputType
import android.view.View

/** The texts on the screen and where they are, from what Android tells the assistant of the app under it. */
object ScreenReader {
    /** More than anyone can see at once: a list that says it is all there. */
    private const val MAX_PIECES = 400

    fun read(structure: AssistStructure, width: Int, height: Int): List<Glimpse.Piece> {
        val out = mutableListOf<Glimpse.Piece>()
        val screen = Rect(0, 0, width, height)
        for (i in 0 until structure.windowNodeCount) {
            val w = structure.getWindowNodeAt(i)
            walk(w.rootViewNode ?: continue, w.left, w.top, screen, out)
        }
        // The same text twice in one place (a button and its label)
        return out.distinctBy { it.text to (it.at.centerX() / 20 to it.at.centerY() / 20) }
    }

    /** Whether it or anything inside it has a text. [clip]: what of the screen it can show on. */
    private fun walk(node: AssistStructure.ViewNode, parentLeft: Int, parentTop: Int, clip: Rect, out: MutableList<Glimpse.Piece>): Boolean {
        if (node.visibility != View.VISIBLE || node.alpha == 0f || out.size >= MAX_PIECES) return false
        val left = parentLeft + node.left
        val top = parentTop + node.top
        val at = Rect(left, top, left + node.width, top + node.height)
        val visible = Rect(at)
        // Something without a size may still hold things that have one
        val shown = visible.intersect(clip)
        if (!shown && !at.isEmpty) return false
        val before = out.size
        val text = node.text?.toString()?.trim().orEmpty()
        if (shown && text.isNotEmpty() && !secret(node.inputType)) out += Glimpse.Piece(text, visible)
        var inside = false
        for (i in 0 until node.childCount) {
            inside = walk(node.getChildAt(i) ?: continue, left - node.scrollX, top - node.scrollY, if (shown) visible else clip, out) || inside
        }
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        if (shown && text.isEmpty() && !inside && description.isNotEmpty()) out += Glimpse.Piece(description, visible)
        return out.size > before
    }

    private fun secret(inputType: Int): Boolean {
        val variation = inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        return variation in listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )
    }
}
