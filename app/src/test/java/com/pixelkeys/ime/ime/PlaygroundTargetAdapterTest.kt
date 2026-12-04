package com.pixelkeys.ime.ime

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Step 7: the Refine drawer's prefill + Replace contract, exercised on the
 * Playground adapter — read the text before the cursor, refine THAT text,
 * then delete exactly the original span (one deleteBeforeCursor call) and
 * commit the result.
 */
class PlaygroundTargetAdapterTest {

    private fun fixture(
        text: String,
        cursor: Int = text.length
    ): Pair<PlaygroundTargetAdapter, MutableState<TextFieldValue>> {
        val state = mutableStateOf(TextFieldValue(text = text, selection = TextRange(cursor)))
        return PlaygroundTargetAdapter(state) to state
    }

    @Test
    fun readsTextBeforeCursor() {
        val (adapter, _) = fixture("hello world", cursor = 5)
        assertEquals("hello", adapter.getTextBeforeCursor(500))
        assertEquals("llo", adapter.getTextBeforeCursor(3))
        assertEquals("", adapter.getTextBeforeCursor(0))
    }

    @Test
    fun refineWithCursorAfterTextReadsThatText() {
        // Empty refine box + cursor after text: the text before the cursor
        // is what gets refined.
        val (adapter, _) = fixture("ami kal jabo")
        val original = adapter.getTextBeforeCursor(500)
        assertEquals("ami kal jabo", original)
    }

    @Test
    fun replaceDeletesExactlyTheOriginalSpan() {
        val (adapter, state) = fixture("ami kal jabo")
        val original = adapter.getTextBeforeCursor(500)

        adapter.deleteBeforeCursor(original.length)
        assertEquals("", state.value.text)

        adapter.commitText("আমি কাল যাবো")
        assertEquals("আমি কাল যাবো", state.value.text)
    }

    @Test
    fun replaceInMiddleOfTextKeepsSurroundings() {
        // Cursor sits right after "ami jabo" (index 12).
        val (adapter, state) = fixture("say ami jabo please", cursor = 12)
        assertEquals("say ami jabo", adapter.getTextBeforeCursor(500))

        adapter.deleteBeforeCursor(8) // exactly "ami jabo"
        assertEquals("say  please", state.value.text)

        adapter.commitText("আমি যাবো")
        assertEquals("say আমি যাবো please", state.value.text)
    }

    @Test
    fun deleteBeforeCursorNearStartDeletesWhatExists() {
        val (adapter, state) = fixture("abc", cursor = 3)
        adapter.deleteBeforeCursor(500)
        assertEquals("", state.value.text)
    }

    @Test
    fun getTextBeforeCursorAtStartIsEmpty() {
        val (adapter, _) = fixture("abc", cursor = 0)
        assertEquals("", adapter.getTextBeforeCursor(500))
    }
}
