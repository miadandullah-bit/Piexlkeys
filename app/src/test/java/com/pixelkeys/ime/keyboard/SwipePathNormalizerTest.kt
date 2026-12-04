package com.pixelkeys.ime.keyboard

import com.pixelkeys.ime.data.prefs.InputLanguage
import com.pixelkeys.ime.engine.EnglishEngine
import com.pixelkeys.ime.engine.SwipePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * Step 8: swipe-path normalization + the spec's acceptance glide.
 *
 * The normalizer anchors raw grid pixels on the real letter rects so a
 * glide through key centres lands on the coordinates
 * [EnglishEngine.decodeSwipe] models (q = (0, 0), p = (0.9, 0), home
 * row y = 1/3, bottom letter row y = 2/3). The acceptance tests feed a
 * synthetic centre-to-centre glide through the whole pipeline
 * (geometry → normalize → decodeSwipe) and require the intended word
 * to come back as the top result — the JVM stand-in for "swipe 'hello'
 * in one glide commits 'hello'" (the commit itself is the controller's
 * pre-existing onSwipeEnd behaviour).
 */
class SwipePathNormalizerTest {

    private val keyHeightPx = 120
    private val rowGapPx = 10
    private val colGapPx = 5
    private val widthPx = 1000

    private fun rows(
        language: InputLanguage = InputLanguage.EN_US,
        layer: KeyboardLayer = KeyboardLayer.ALPHA,
        showNumberRow: Boolean = false
    ) = KeyboardLayouts.getRows(
        language = language,
        layer = layer,
        shiftState = ShiftState.OFF,
        showNumberRow = showNumberRow,
        showEmojiKey = true
    )

    private fun rectsFor(rows: List<List<KeySpec>>) =
        KeyGridGeometry.compute(rows, widthPx, keyHeightPx, rowGapPx, colGapPx)

    private fun centreOf(rows: List<List<KeySpec>>, rects: List<KeyRect>, ch: Char): Pair<Float, Float> {
        val flat = rows.flatten()
        val idx = flat.indexOfFirst { it.output == ch.toString() }
        require(idx >= 0) { "key $ch not in layout" }
        val rect = rects[idx]
        return rect.centerX to rect.centerY
    }

    private fun normalizeAt(
        rows: List<List<KeySpec>>,
        rects: List<KeyRect>,
        ch: Char
    ): Pair<Float, Float> {
        val (x, y) = centreOf(rows, rects, ch)
        return SwipePathNormalizer.normalize(rects, rows.flatten(), x, y)
            ?: error("no anchors for layout containing $ch")
    }

    @Test
    fun topRowCentresAnchorTheDecoderAxis() {
        val rows = rows()
        val rects = rectsFor(rows)
        val q = normalizeAt(rows, rects, 'q')
        assertEquals(0f, q.first, 0.001f)
        assertEquals(0f, q.second, 0.001f)
        val p = normalizeAt(rows, rects, 'p')
        assertEquals(0.9f, p.first, 0.001f)
        assertEquals(0f, p.second, 0.001f)
        val e = normalizeAt(rows, rects, 'e')
        assertEquals(0.2f, e.first, 0.01f)
        assertEquals(0f, e.second, 0.001f)
    }

    @Test
    fun homeAndBottomRowsLandOnDecoderRows() {
        val rows = rows()
        val rects = rectsFor(rows)
        val a = normalizeAt(rows, rects, 'a')
        assertEquals(1f / 3f, a.second, 0.001f)
        // The physical home row is only slightly indented (9 wide keys),
        // while the decoder models a half-key offset (0.05). The residual
        // x error is under half a key and the row separation carries the
        // decode (see the acceptance glides below).
        assertEquals(0.05f, a.first, 0.06f)
        val h = normalizeAt(rows, rects, 'h')
        // Decoder: 'h' is index 5 of the home row with a 0.5-key offset
        // → (5 + 0.5) / 10 = 0.55. The real centre lands within ~0.01.
        assertEquals(0.55f, h.first, 0.03f)
        assertEquals(1f / 3f, h.second, 0.001f)
        val z = normalizeAt(rows, rects, 'z')
        assertEquals(0.15f, z.first, 0.06f)
        assertEquals(2f / 3f, z.second, 0.001f)
        val m = normalizeAt(rows, rects, 'm')
        assertEquals(0.75f, m.first, 0.08f)
        assertEquals(2f / 3f, m.second, 0.001f)
    }

    @Test
    fun numberRowDoesNotShiftTheAnchors() {
        val rows = rows(showNumberRow = true)
        val rects = rectsFor(rows)
        val q = normalizeAt(rows, rects, 'q')
        assertEquals(0f, q.first, 0.001f)
        assertEquals(0f, q.second, 0.001f)
        val m = normalizeAt(rows, rects, 'm')
        assertEquals(2f / 3f, m.second, 0.001f)
    }

    @Test
    fun shiftedLayoutStillAnchors() {
        val shifted = KeyboardLayouts.getRows(
            language = InputLanguage.EN_US,
            layer = KeyboardLayer.ALPHA,
            shiftState = ShiftState.ONCE,
            showNumberRow = false,
            showEmojiKey = true
        )
        val rects = rectsFor(shifted)
        val (x, y) = centreOf(shifted, rects, 'Q')
        val n = SwipePathNormalizer.normalize(rects, shifted.flatten(), x, y)
            ?: error("no anchors for shifted layout")
        assertEquals(0f, n.first, 0.001f)
        assertEquals(0f, n.second, 0.001f)
    }

    @Test
    fun layoutsWithoutLatinLettersHaveNoAnchors() {
        val symbols = rows(layer = KeyboardLayer.SYMBOLS_1)
        assertNull(
            SwipePathNormalizer.normalize(rectsFor(symbols), symbols.flatten(), 500f, 60f)
        )
        val bengali = rows(language = InputLanguage.BENGALI_NATIVE)
        assertNull(
            SwipePathNormalizer.normalize(rectsFor(bengali), bengali.flatten(), 500f, 60f)
        )
    }

    @Test
    fun swipeStartKeyIsOnlySingleLatinLetters() {
        val rows = rows(showNumberRow = true)
        val flat = rows.flatten()
        fun keyOf(output: String) = flat.first { it.output == output }
        assertTrue(SwipePathNormalizer.isSwipeStartKey(keyOf("a")))
        assertTrue(SwipePathNormalizer.isSwipeStartKey(keyOf("m")))
        assertFalse(SwipePathNormalizer.isSwipeStartKey(keyOf("1"))) // number row digit
        assertFalse(SwipePathNormalizer.isSwipeStartKey(keyOf(",")))
        assertFalse(SwipePathNormalizer.isSwipeStartKey(keyOf(" "))) // space: trackpad key
        assertFalse(
            SwipePathNormalizer.isSwipeStartKey(flat.first { it.type == KeyType.BACKSPACE })
        )
        assertFalse(
            SwipePathNormalizer.isSwipeStartKey(flat.first { it.type == KeyType.SHIFT })
        )
    }

    /** Interpolated centre-to-centre glide through [word]'s letters. */
    private fun glidePoints(word: String, showNumberRow: Boolean = false): List<SwipePoint> {
        val rows = rows(showNumberRow = showNumberRow)
        val rects = rectsFor(rows)
        val flat = rows.flatten()
        val centres = word.map { centreOf(rows, rects, it) }
        val raw = ArrayList<Pair<Float, Float>>()
        for (seg in 0 until centres.size - 1) {
            val (x0, y0) = centres[seg]
            val (x1, y1) = centres[seg + 1]
            val dist = hypot(x1 - x0, y1 - y0)
            val steps = maxOf(1, (dist / 12f).toInt())
            for (s in 0 until steps) {
                val t = s.toFloat() / steps
                raw += (x0 + (x1 - x0) * t) to (y0 + (y1 - y0) * t)
            }
        }
        raw += centres.last()
        return raw.map { (x, y) ->
            val n = SwipePathNormalizer.normalize(rects, flat, x, y)
                ?: error("no anchors mid-glide")
            SwipePoint(n.first, n.second)
        }
    }

    @Test
    fun glideHelloDecodesToHello() {
        val decoded = EnglishEngine.decodeSwipe(glidePoints("hello"), emptyList())
        assertEquals("hello", decoded.firstOrNull())
    }

    @Test
    fun glideHelloDecodesToHelloWithNumberRow() {
        val decoded = EnglishEngine.decodeSwipe(glidePoints("hello", showNumberRow = true), emptyList())
        assertEquals("hello", decoded.firstOrNull())
    }

    @Test
    fun glideThanksDecodesToThanks() {
        val decoded = EnglishEngine.decodeSwipe(glidePoints("thanks"), emptyList())
        assertEquals("thanks", decoded.firstOrNull())
    }
}
