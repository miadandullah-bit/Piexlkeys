package com.pixelkeys.ime.keyboard

import kotlin.math.roundToInt

/**
 * Phase 3B: pure-JVM geometry for the canvas key grid.
 *
 * Reproduces the exact placement the old Compose Row/Column tree produced:
 * every row is as wide as the grid, keys share that width in proportion to
 * [KeySpec.weight] with a fixed gap between keys, and every row is
 * [keyHeightPx] tall with a fixed gap between rows. The board code used
 * `Arrangement.spacedBy(5.dp)` horizontally inside each Row and
 * `Arrangement.spacedBy(6.dp)` vertically in the wrapping Column; the caller
 * passes those gaps (already converted to px) in.
 *
 * Weighted distribution mirrors Compose's Row measure policy: each key in
 * turn receives `round(remainingPx * weight / remainingWeight)` and the
 * remainder shrinks accordingly, so the last key absorbs any rounding and
 * the row always sums exactly to the grid width.
 *
 * Kept free of Compose/Android types so it is unit-testable on the JVM and
 * so hit-testing in the single gesture handler and drawing in the single
 * draw pass share one source of truth.
 */
data class KeyRect(
    val flatIndex: Int,
    val rowIndex: Int,
    val colIndex: Int,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f

    /** Half-open containment, matching Compose layout bounds. */
    fun contains(x: Float, y: Float): Boolean =
        x >= left && x < right && y >= top && y < bottom
}

object KeyGridGeometry {

    fun totalHeight(rowCount: Int, keyHeightPx: Int, rowGapPx: Int): Int =
        if (rowCount <= 0) 0 else rowCount * keyHeightPx + (rowCount - 1) * rowGapPx

    fun compute(
        rows: List<List<KeySpec>>,
        widthPx: Int,
        keyHeightPx: Int,
        rowGapPx: Int,
        colGapPx: Int
    ): List<KeyRect> {
        if (rows.isEmpty() || widthPx <= 0) return emptyList()
        val out = ArrayList<KeyRect>(rows.sumOf { it.size })
        var flat = 0
        rows.forEachIndexed { rowIndex, row ->
            val top = rowIndex * (keyHeightPx + rowGapPx)
            var remainingPx = widthPx - colGapPx * (row.size - 1)
            var remainingWeight = 0f
            for (key in row) remainingWeight += key.weight
            var x = 0
            for (colIndex in row.indices) {
                val key = row[colIndex]
                val w = if (remainingWeight > 0f) {
                    (remainingPx * key.weight / remainingWeight).roundToInt()
                } else {
                    0
                }
                out += KeyRect(flat++, rowIndex, colIndex, x, top, w, keyHeightPx)
                x += w + colGapPx
                remainingPx -= w
                remainingWeight -= key.weight
            }
        }
        return out
    }

    /** Returns the flat index of the key under (x, y), or -1 for gaps/outside. */
    fun hitTest(rects: List<KeyRect>, x: Float, y: Float): Int {
        for (rect in rects) {
            if (rect.contains(x, y)) return rect.flatIndex
        }
        return -1
    }
}
