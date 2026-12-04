package com.pixelkeys.ime.keyboard

/**
 * Step 8: maps raw touch points (grid pixels) into the normalized
 * coordinate space [com.pixelkeys.ime.engine.EnglishEngine.decodeSwipe]
 * was written against.
 *
 * The decoder's key model is a nominal 10-column grid: 'q' sits at
 * (0, 0), 'p' at (0.9, 0), the home row at y = 1/3 and the bottom letter
 * row at y = 2/3. The real layout only approximates that grid (the home
 * row has 9 keys, the bottom row is flanked by the wide shift/backspace
 * keys, an optional number row shifts everything down), so feeding raw
 * `x / width, y / height` would bias every path. Instead the mapping is
 * anchored on the actual letter rects the grid computed:
 *
 *  - x is scaled so the top row's first letter centre lands on 0 and its
 *    last letter centre on 0.9 — i.e. key centres map onto the decoder's
 *    centres for the row the decoder models most literally.
 *  - y is scaled so the top letter row's centre lands on 0 and the
 *    bottom letter row's centre on 2/3.
 *
 * A glide through the centres of h-e-l-l-o therefore produces (very
 * nearly) the decoder's own centre coordinates for those letters, with
 * or without the number row. Points are deliberately NOT clamped:
 * a finger drifting above the top row or below the bottom row yields
 * values outside [0, 1], which the decoder's distance math handles
 * naturally.
 *
 * Returns null when the letter anchors cannot be found (non-Latin
 * layouts, symbol layers) — the caller then simply never starts a swipe.
 *
 * Pure JVM (rects/specs only), unit-tested in SwipePathNormalizerTest.
 */
object SwipePathNormalizer {

    fun normalize(
        rects: List<KeyRect>,
        keys: List<KeySpec>,
        x: Float,
        y: Float
    ): Pair<Float, Float>? {
        // Letter anchors: single-character a-z/A-Z CHAR keys, grouped by
        // their grid row. Digit rows, the bottom bar (comma/period) and
        // the symbol layers contribute nothing.
        val byRow = HashMap<Int, MutableList<KeyRect>>()
        val n = minOf(rects.size, keys.size)
        for (i in 0 until n) {
            val key = keys[i]
            if (key.type != KeyType.CHAR || key.output.length != 1) continue
            val c = key.output[0]
            if (c !in 'a'..'z' && c !in 'A'..'Z') continue
            byRow.getOrPut(rects[i].rowIndex) { ArrayList() }.add(rects[i])
        }
        if (byRow.size < 2) return null

        val topRowIndex = byRow.keys.minOrNull() ?: return null
        val bottomRowIndex = byRow.keys.maxOrNull() ?: return null
        if (topRowIndex == bottomRowIndex) return null
        val topRow = byRow.getValue(topRowIndex).sortedBy { it.left }
        val bottomRow = byRow.getValue(bottomRowIndex)
        if (topRow.size < 2) return null

        val x0 = topRow.first().centerX
        val x1 = topRow.last().centerX
        val y0 = topRow.first().centerY
        val y1 = bottomRow.first().centerY
        if (x1 <= x0 || y1 <= y0) return null

        val nx = (x - x0) / (x1 - x0) * 0.9f
        val ny = (y - y0) / (y1 - y0) * (2f / 3f)
        return Pair(nx, ny)
    }

    /** True when [key] can begin a swipe glide (a single Latin letter). */
    fun isSwipeStartKey(key: KeySpec): Boolean {
        if (key.type != KeyType.CHAR || key.output.length != 1) return false
        val c = key.output[0]
        return c in 'a'..'z' || c in 'A'..'Z'
    }
}
