package com.pixelkeys.ime.ime

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.MutableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

interface TextTargetAdapter {
    fun commitText(text: String)
    fun setComposingText(text: String)
    fun finishComposingText()
    fun deleteBackward(count: Int = 1)
    fun moveCursor(delta: Int)
    fun performEditorAction()

    /**
     * Step 7: returns up to [n] characters of text immediately before the
     * cursor (fewer near the start of the field, "" when there is none).
     * Used by the AI Refine / Translate drawers to prefill from the editor
     * when their input box is empty.
     */
    fun getTextBeforeCursor(n: Int): String

    /**
     * Step 7: deletes up to [count] characters immediately before the cursor
     * as ONE operation (a single deleteSurroundingText call on a real
     * InputConnection), so AI Refine's Replace removes exactly the span that
     * was read with [getTextBeforeCursor] — no per-character delete loop.
     */
    fun deleteBeforeCursor(count: Int)
}

class InputConnectionTargetAdapter(
    private val inputConnectionProvider: () -> InputConnection?,
    private val editorInfoProvider: () -> EditorInfo?
) : TextTargetAdapter {

    /**
     * Phase 5: getSelectedText() is an IPC round-trip, and deleteBackward
     * used to pay it on EVERY call — including every ~45ms tick of a
     * backspace hold. This caches the "there is no selection" fact for a
     * gesture/segment: it is set by deleteBackward itself (a deleted
     * selection stays deleted) and by the IME service when the editor
     * reports a collapsed selection via onUpdateSelection, and it is
     * forgotten whenever anything else moves text or cursor (the other
     * adapter operations below, a reported non-empty selection, or a new
     * input target). Semantics are unchanged: whenever the cache does not
     * prove the selection is empty, the selection is checked and, if
     * present, deleted exactly as before.
     */
    @Volatile
    private var selectionKnownEmpty = false

    /** Phase 5: forget the cached selection knowledge (editor state changed). */
    fun invalidateSelectionCache() {
        selectionKnownEmpty = false
    }

    /** Phase 5: the editor reported a collapsed selection — cache that fact. */
    fun markSelectionEmpty() {
        selectionKnownEmpty = true
    }

    override fun commitText(text: String) {
        invalidateSelectionCache()
        inputConnectionProvider()?.commitText(text, 1)
    }

    override fun setComposingText(text: String) {
        invalidateSelectionCache()
        inputConnectionProvider()?.setComposingText(text, 1)
    }

    override fun finishComposingText() {
        invalidateSelectionCache()
        inputConnectionProvider()?.finishComposingText()
    }

    override fun deleteBackward(count: Int) {
        val ic = inputConnectionProvider() ?: return
        if (!selectionKnownEmpty) {
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrEmpty()) {
                ic.commitText("", 1)
                // The selection is deleted and the cursor collapsed, so
                // the rest of this gesture can skip the IPC check.
                selectionKnownEmpty = true
                return
            }
            selectionKnownEmpty = true
        }
        ic.deleteSurroundingText(count, 0)
    }

    override fun getTextBeforeCursor(n: Int): String {
        if (n <= 0) return ""
        val ic = inputConnectionProvider() ?: return ""
        return runCatching { ic.getTextBeforeCursor(n, 0)?.toString() }.getOrNull().orEmpty()
    }

    override fun deleteBeforeCursor(count: Int) {
        if (count <= 0) return
        val ic = inputConnectionProvider() ?: return
        ic.deleteSurroundingText(count, 0)
    }

    override fun moveCursor(delta: Int) {
        invalidateSelectionCache()
        val ic = inputConnectionProvider() ?: return
        val keyCode = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        val steps = kotlin.math.abs(delta)
        repeat(steps) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    override fun performEditorAction() {
        invalidateSelectionCache()
        val ic = inputConnectionProvider() ?: return
        val actionId = (editorInfoProvider()?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        if (actionId != EditorInfo.IME_ACTION_NONE && actionId != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(actionId)
        } else {
            ic.commitText("\n", 1)
        }
    }
}

class PlaygroundTargetAdapter(
    private val state: MutableState<TextFieldValue>
) : TextTargetAdapter {

    private var composingStart: Int? = null
    private var composingEnd: Int? = null

    override fun commitText(text: String) {
        val current = state.value
        val full = current.text
        val start = composingStart ?: current.selection.min
        val end = composingEnd ?: current.selection.max
        val safeStart = start.coerceIn(0, full.length)
        val safeEnd = end.coerceIn(safeStart, full.length)

        val updated = full.substring(0, safeStart) + text + full.substring(safeEnd)
        val newCursor = safeStart + text.length
        state.value = TextFieldValue(text = updated, selection = TextRange(newCursor))
        composingStart = null
        composingEnd = null
    }

    override fun setComposingText(text: String) {
        val current = state.value
        val full = current.text
        val start = composingStart ?: current.selection.min
        val end = composingEnd ?: current.selection.max
        val safeStart = start.coerceIn(0, full.length)
        val safeEnd = end.coerceIn(safeStart, full.length)

        val updated = full.substring(0, safeStart) + text + full.substring(safeEnd)
        val newEnd = safeStart + text.length
        state.value = TextFieldValue(text = updated, selection = TextRange(newEnd))
        composingStart = safeStart
        composingEnd = newEnd
    }

    override fun finishComposingText() {
        composingStart = null
        composingEnd = null
    }

    override fun deleteBackward(count: Int) {
        composingStart = null
        composingEnd = null
        val current = state.value
        val full = current.text
        val selMin = current.selection.min.coerceIn(0, full.length)
        val selMax = current.selection.max.coerceIn(selMin, full.length)

        if (selMin != selMax) {
            val updated = full.substring(0, selMin) + full.substring(selMax)
            state.value = TextFieldValue(text = updated, selection = TextRange(selMin))
        } else if (selMin > 0) {
            val deleteFrom = (selMin - count).coerceAtLeast(0)
            val updated = full.substring(0, deleteFrom) + full.substring(selMin)
            state.value = TextFieldValue(text = updated, selection = TextRange(deleteFrom))
        }
    }

    override fun getTextBeforeCursor(n: Int): String {
        if (n <= 0) return ""
        val current = state.value
        val cursor = current.selection.min.coerceIn(0, current.text.length)
        return current.text.substring(0, cursor).takeLast(n)
    }

    override fun deleteBeforeCursor(count: Int) {
        if (count <= 0) return
        composingStart = null
        composingEnd = null
        val current = state.value
        val full = current.text
        val selMin = current.selection.min.coerceIn(0, full.length)
        val selMax = current.selection.max.coerceIn(selMin, full.length)
        // The deletion window ends at the selection: a collapsed cursor
        // deletes exactly [count] chars before it; an active selection is
        // removed as well, extended left by any remaining count. Near the
        // start of the text fewer chars may exist — delete what is there.
        val selectionLength = selMax - selMin
        val extraBefore = (count - selectionLength).coerceAtLeast(0)
        val deleteFrom = (selMin - extraBefore).coerceAtLeast(0)
        val deleteTo = if (selectionLength > 0) selMax else selMin
        if (deleteTo <= deleteFrom) return
        val updated = full.substring(0, deleteFrom) + full.substring(deleteTo)
        state.value = TextFieldValue(text = updated, selection = TextRange(deleteFrom))
    }

    override fun moveCursor(delta: Int) {
        composingStart = null
        composingEnd = null
        val current = state.value
        val newPos = (current.selection.end + delta).coerceIn(0, current.text.length)
        state.value = current.copy(selection = TextRange(newPos))
    }

    override fun performEditorAction() {
        commitText("\n")
    }
}
