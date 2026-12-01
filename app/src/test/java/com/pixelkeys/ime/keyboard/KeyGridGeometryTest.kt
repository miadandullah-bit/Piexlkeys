package com.pixelkeys.ime.keyboard

import com.pixelkeys.ime.data.prefs.InputLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 3B: geometry for the canvas key grid must reproduce the old
 * Row/Column placement exactly — hit tests at key centers and edges, the
 * wide space-bar span, and misses in the inter-key gaps.
 */
class KeyGridGeometryTest {

    private val keyHeightPx = 120
    private val rowGapPx = 10
    private val colGapPx = 5
    private val widthPx = 1000

    private fun alphaRows(showNumberRow: Boolean = false, showEmojiKey: Boolean = true) =
        KeyboardLayouts.getRows(
            language = InputLanguage.EN_US,
            layer = KeyboardLayer.ALPHA,
            shiftState = ShiftState.OFF,
            showNumberRow = showNumberRow,
            showEmojiKey = showEmojiKey
        )

    private fun rectsFor(rows: List<List<KeySpec>>) =
        KeyGridGeometry.compute(rows, widthPx, keyHeightPx, rowGapPx, colGapPx)

    @Test
    fun qwertyRowFillsWidthExactly() {
        val rows = alphaRows()
        val rects = rectsFor(rows)
        val row0 = rects.filter { it.rowIndex == 0 }
        assertEquals(10, row0.size)
        assertEquals(0, row0.first().left)
        assertEquals(widthPx, row0.last().right)
        row0.forEach { rect ->
            assertEquals(0, rect.top)
            assertEquals(keyHeightPx, rect.height)
            // Near-uniform distribution: every key within 1px of the ideal.
            assertTrue("width ${rect.width}", rect.width in 95..96)
        }
        // Lefts strictly increase and neighbours are separated by the gap.
        for (i in 1 until row0.size) {
            assertEquals(row0[i - 1].right + colGapPx, row0[i].left)
        }
    }

    @Test
    fun rowTopsAndTotalHeight() {
        val rows = alphaRows()
        assertEquals(4, rows.size)
        val rects = rectsFor(rows)
        for (r in rows.indices) {
            val expectedTop = r * (keyHeightPx + rowGapPx)
            rects.filter { it.rowIndex == r }.forEach { assertEquals(expectedTop, it.top) }
        }
        assertEquals(
            4 * keyHeightPx + 3 * rowGapPx,
            KeyGridGeometry.totalHeight(rows.size, keyHeightPx, rowGapPx)
        )
        assertEquals(0, KeyGridGeometry.totalHeight(0, keyHeightPx, rowGapPx))
        assertEquals(keyHeightPx, KeyGridGeometry.totalHeight(1, keyHeightPx, rowGapPx))
    }

    @Test
    fun everyKeyCenterHitsThatKey() {
        val rows = alphaRows(showNumberRow = true)
        val rects = rectsFor(rows)
        assertEquals(rows.sumOf { it.size }, rects.size)
        for (rect in rects) {
            assertEquals(
                "center of ${rect.flatIndex}",
                rect.flatIndex,
                KeyGridGeometry.hitTest(rects, rect.centerX, rect.centerY)
            )
        }
    }

    @Test
    fun keyEdgesAreHalfOpen() {
        val rects = rectsFor(alphaRows())
        val first = rects.first()
        assertEquals(first.flatIndex, KeyGridGeometry.hitTest(rects, first.left.toFloat(), first.top.toFloat()))
        assertEquals(
            first.flatIndex,
            KeyGridGeometry.hitTest(rects, first.right - 0.1f, first.bottom - 0.1f)
        )
        // The exact right edge belongs to the gap (or the next key), not this key.
        assertTrue(KeyGridGeometry.hitTest(rects, first.right.toFloat(), first.centerY) != first.flatIndex)
    }

    @Test
    fun gapsAndOutsideMiss() {
        val rects = rectsFor(alphaRows())
        val row0 = rects.filter { it.rowIndex == 0 }
        val gapX = row0[0].right + colGapPx / 2f
        assertEquals(-1, KeyGridGeometry.hitTest(rects, gapX, row0[0].centerY))
        // Row gap between row 0 and row 1.
        val rowGapY = row0[0].bottom + rowGapPx / 2f
        assertEquals(-1, KeyGridGeometry.hitTest(rects, row0[0].centerX, rowGapY))
        // Outside the grid entirely.
        assertEquals(-1, KeyGridGeometry.hitTest(rects, -1f, -1f))
        assertEquals(-1, KeyGridGeometry.hitTest(rects, widthPx.toFloat(), 0f))
        assertEquals(-1, KeyGridGeometry.hitTest(emptyList(), 10f, 10f))
    }

    @Test
    fun bottomAlphaRowShiftAndBackspaceAreWide() {
        val rows = alphaRows()
        val rects = rectsFor(rows)
        val row2 = rects.filter { it.rowIndex == 2 }
        val keys = rows[2]
        assertEquals("shift", keys.first().id)
        assertEquals("backspace", keys.last().id)
        val charWidth = row2[1].width
        assertTrue("shift wider than char", row2.first().width > charWidth)
        assertTrue("backspace wider than char", row2.last().width > charWidth)
        assertEquals(widthPx, row2.last().right)
        // Long-press target identity: the center of shift/backspace hits them.
        assertEquals(row2.first().flatIndex, KeyGridGeometry.hitTest(rects, row2.first().centerX, row2.first().centerY))
        assertEquals(row2.last().flatIndex, KeyGridGeometry.hitTest(rects, row2.last().centerX, row2.last().centerY))
    }

    @Test
    fun bottomBarSpaceSpan() {
        val rows = alphaRows()
        val rects = rectsFor(rows)
        val barRowIndex = rows.lastIndex
        val barKeys = rows[barRowIndex]
        val barRects = rects.filter { it.rowIndex == barRowIndex }
        val spaceCol = barKeys.indexOfFirst { it.type == KeyType.SPACE }
        val commaCol = barKeys.indexOfFirst { it.id == "comma" }
        assertTrue(spaceCol >= 0 && commaCol >= 0)
        val space = barRects[spaceCol]
        val comma = barRects[commaCol]
        assertTrue("space much wider than comma", space.width > comma.width * 3)
        assertEquals(space.flatIndex, KeyGridGeometry.hitTest(rects, space.centerX, space.centerY))
        // Points near both ends of the space bar still land on space.
        assertEquals(space.flatIndex, KeyGridGeometry.hitTest(rects, space.left + 1f, space.centerY))
        assertEquals(space.flatIndex, KeyGridGeometry.hitTest(rects, space.right - 1f, space.centerY))
        assertEquals(widthPx, barRects.last().right)
    }

    @Test
    fun symbolsLayerGeometry() {
        val rows = KeyboardLayouts.getRows(
            language = InputLanguage.EN_US,
            layer = KeyboardLayer.SYMBOLS_1,
            shiftState = ShiftState.OFF,
            showNumberRow = false,
            showEmojiKey = true
        )
        val rects = rectsFor(rows)
        for (rect in rects) {
            assertEquals(rect.flatIndex, KeyGridGeometry.hitTest(rects, rect.centerX, rect.centerY))
        }
        val row3 = rects.filter { it.rowIndex == 3 - 1 }
        assertEquals("sym_page", rows[2][0].id)
        assertTrue(row3.first().width > row3[1].width)
    }

    @Test
    fun bengaliLayoutGeometry() {
        val rows = KeyboardLayouts.getRows(
            language = InputLanguage.BENGALI_NATIVE,
            layer = KeyboardLayer.ALPHA,
            shiftState = ShiftState.ONCE,
            showNumberRow = true,
            showEmojiKey = false
        )
        val rects = rectsFor(rows)
        assertEquals(rows.sumOf { it.size }, rects.size)
        for (rect in rects) {
            assertEquals(rect.flatIndex, KeyGridGeometry.hitTest(rects, rect.centerX, rect.centerY))
        }
        rows.indices.forEach { r ->
            assertEquals(widthPx, rects.filter { it.rowIndex == r }.last().right)
        }
    }
}
