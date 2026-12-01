package com.pixelkeys.ime.theme

import androidx.compose.foundation.Canvas
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Lightweight 5x7 dot-matrix bitmap renderer for ASCII characters and core IME glyphs.
 * Falls back cleanly to standard Compose Text for non-ASCII scripts (e.g. Bengali) or emojis.
 */
object DotMatrixFont {

    private fun g(vararg rows: String): IntArray = IntArray(7) { r ->
        var bits = 0
        val row = rows.getOrElse(r) { "....." }.padEnd(5, '.')
        for (c in 0 until 5) {
            if (row[c] == '#') {
                bits = bits or (1 shl (4 - c))
            }
        }
        bits
    }

    private val glyphs: Map<Char, IntArray> = buildMap {
        // Space
        put(' ', g(".....", ".....", ".....", ".....", ".....", ".....", "....."))

        // Digits 0-9
        put('0', g(".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###."))
        put('1', g("..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###."))
        put('2', g(".###.", "#...#", "....#", "..##.", ".#...", "#....", "#####"))
        put('3', g("####.", "....#", "....#", ".###.", "....#", "....#", "####."))
        put('4', g("...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."))
        put('5', g("#####", "#....", "####.", "....#", "....#", "#...#", ".###."))
        put('6', g(".###.", "#....", "#....", "####.", "#...#", "#...#", ".###."))
        put('7', g("#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."))
        put('8', g(".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."))
        put('9', g(".###.", "#...#", "#...#", ".####", "....#", "....#", ".###."))

        // Uppercase A-Z
        put('A', g(".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"))
        put('B', g("####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."))
        put('C', g(".###.", "#...#", "#....", "#....", "#....", "#...#", ".###."))
        put('D', g("####.", "#...#", "#...#", "#...#", "#...#", "#...#", "####."))
        put('E', g("#####", "#....", "#....", "####.", "#....", "#....", "#####"))
        put('F', g("#####", "#....", "#....", "####.", "#....", "#....", "#...."))
        put('G', g(".###.", "#...#", "#....", "#.###", "#...#", "#...#", ".###."))
        put('H', g("#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"))
        put('I', g(".###.", "..#..", "..#..", "..#..", "..#..", "..#..", ".###."))
        put('J', g("..###", "...#.", "...#.", "...#.", "#..#.", "#..#.", ".##.."))
        put('K', g("#...#", "#..#.", "#.#..", "##...", "#.#..", "#..#.", "#...#"))
        put('L', g("#....", "#....", "#....", "#....", "#....", "#....", "#####"))
        put('M', g("#...#", "##.##", "#.#.#", "#...#", "#...#", "#...#", "#...#"))
        put('N', g("#...#", "##..#", "#.#.#", "#..##", "#...#", "#...#", "#...#"))
        put('O', g(".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."))
        put('P', g("####.", "#...#", "#...#", "####.", "#....", "#....", "#...."))
        put('Q', g(".###.", "#...#", "#...#", "#...#", "#.#.#", "#..#.", ".##.#"))
        put('R', g("####.", "#...#", "#...#", "####.", "#.#..", "#..#.", "#...#"))
        put('S', g(".####", "#....", "#....", ".###.", "....#", "....#", "####."))
        put('T', g("#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."))
        put('U', g("#...#", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."))
        put('V', g("#...#", "#...#", "#...#", "#...#", "#...#", ".#.#.", "..#.."))
        put('W', g("#...#", "#...#", "#...#", "#...#", "#.#.#", "##.##", "#...#"))
        put('X', g("#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#"))
        put('Y', g("#...#", "#...#", ".#.#.", "..#..", "..#..", "..#..", "..#.."))
        put('Z', g("#####", "....#", "...#.", "..#..", ".#...", "#....", "#####"))

        // Lowercase a-z
        put('a', g(".....", ".....", ".###.", "....#", ".####", "#...#", ".####"))
        put('b', g("#....", "#....", "####.", "#...#", "#...#", "#...#", "####."))
        put('c', g(".....", ".....", ".###.", "#...#", "#....", "#...#", ".###."))
        put('d', g("....#", "....#", ".####", "#...#", "#...#", "#...#", ".####"))
        put('e', g(".....", ".....", ".###.", "#...#", "#####", "#....", ".###."))
        put('f', g("..##.", ".#...", "####.", ".#...", ".#...", ".#...", ".#..."))
        put('g', g(".....", ".####", "#...#", "#...#", ".####", "....#", ".###."))
        put('h', g("#....", "#....", "####.", "#...#", "#...#", "#...#", "#...#"))
        put('i', g("..#..", ".....", ".##..", "..#..", "..#..", "..#..", ".###."))
        put('j', g("...#.", ".....", "..##.", "...#.", "...#.", "#..#.", ".##.."))
        put('k', g("#....", "#....", "#..#.", "#.#..", "##...", "#.#..", "#..#."))
        put('l', g(".##..", "..#..", "..#..", "..#..", "..#..", "..#..", ".###."))
        put('m', g(".....", ".....", "##.#.", "#.#.#", "#.#.#", "#...#", "#...#"))
        put('n', g(".....", ".....", "####.", "#...#", "#...#", "#...#", "#...#"))
        put('o', g(".....", ".....", ".###.", "#...#", "#...#", "#...#", ".###."))
        put('p', g(".....", "####.", "#...#", "#...#", "####.", "#....", "#...."))
        put('q', g(".....", ".####", "#...#", "#...#", ".####", "....#", "....#"))
        put('r', g(".....", ".....", "#.##.", "##...", "#....", "#....", "#...."))
        put('s', g(".....", ".....", ".####", "#....", ".###.", "....#", "####."))
        put('t', g(".#...", ".#...", "####.", ".#...", ".#...", ".#..#", "..##."))
        put('u', g(".....", ".....", "#...#", "#...#", "#...#", "#...#", ".####"))
        put('v', g(".....", ".....", "#...#", "#...#", "#...#", ".#.#.", "..#.."))
        put('w', g(".....", ".....", "#...#", "#...#", "#.#.#", "#.#.#", ".#.#."))
        put('x', g(".....", ".....", "#...#", ".#.#.", "..#..", ".#.#.", "#...#"))
        put('y', g(".....", "#...#", "#...#", ".####", "....#", "...#.", ".##.."))
        put('z', g(".....", ".....", "#####", "...#.", "..#..", ".#...", "#####"))

        // Punctuation & Symbols
        put('@', g(".###.", "#...#", "#.###", "#.#.#", "#.###", "#....", ".###."))
        put('#', g(".#.#.", ".#.#.", "#####", ".#.#.", "#####", ".#.#.", ".#.#."))
        put('$', g("..#..", ".####", "#.#..", ".###.", "..#.#", "####.", "..#.."))
        put('%', g("##..#", "##.#.", "..#..", "..#..", "..#..", ".#.##", "#..##"))
        put('&', g(".##..", "#..#.", "#.#..", ".#...", "#.#.#", "#..#.", ".##.#"))
        put('-', g(".....", ".....", ".....", "#####", ".....", ".....", "....."))
        put('+', g(".....", "..#..", "..#..", "#####", "..#..", "..#..", "....."))
        put('[', g(".###.", ".#...", ".#...", ".#...", ".#...", ".#...", ".###."))
        put(']', g(".###.", "...#.", "...#.", "...#.", "...#.", "...#.", ".###."))
        put('(', g("..#..", ".#...", "#....", "#....", "#....", ".#...", "..#.."))
        put(')', g("..#..", "...#.", "....#", "....#", "....#", "...#.", "..#.."))
        put('{', g("..##.", ".#...", ".#...", "#....", ".#...", ".#...", "..##."))
        put('}', g(".##..", "...#.", "...#.", "....#", "...#.", "...#.", ".##.."))
        put('=', g(".....", ".....", "#####", ".....", "#####", ".....", "....."))
        put('\\', g("#....", ".#...", "..#..", "..#..", "...#.", "....#", "....."))
        put('/', g("....#", "...#.", "..#..", "..#..", ".#...", "#....", "....."))
        put('<', g("...#.", "..#..", ".#...", "#....", ".#...", "..#..", "...#."))
        put('>', g(".#...", "..#..", "...#.", "....#", "...#.", "..#..", ".#..."))
        put('*', g(".....", "#.#.#", ".###.", "#####", ".###.", "#.#.#", "....."))
        put('"', g(".#.#.", ".#.#.", ".....", ".....", ".....", ".....", "....."))
        put('\'', g("..#..", "..#..", ".....", ".....", ".....", ".....", "....."))
        put(':', g(".....", "..#..", ".....", ".....", ".....", "..#..", "....."))
        put(';', g(".....", "..#..", ".....", ".....", "..#..", "..#..", ".#..."))
        put('!', g("..#..", "..#..", "..#..", "..#..", "..#..", ".....", "..#.."))
        put('?', g(".###.", "#...#", "....#", "..##.", "..#..", ".....", "..#.."))
        put('.', g(".....", ".....", ".....", ".....", ".....", "..#..", "..#.."))
        put(',', g(".....", ".....", ".....", ".....", "..#..", "..#..", ".#..."))
        put('_', g(".....", ".....", ".....", ".....", ".....", ".....", "#####"))
        put('~', g(".....", ".....", ".#...", "#.#.#", "...#.", ".....", "....."))
        put('`', g(".#...", "..#..", ".....", ".....", ".....", ".....", "....."))
        put('|', g("..#..", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."))
        put('^', g("..#..", ".#.#.", "#...#", ".....", ".....", ".....", "....."))

        // Special key icons
        put('⇧', g("..#..", ".#.#.", "#...#", "##.##", ".#.#.", ".#.#.", ".###."))
        put('⬆', g("..#..", ".###.", "#####", ".###.", ".###.", ".###.", ".###."))
        put('⌫', g(".####", "#...#", "#.#.#", "#..#.", "#.#.#", "#...#", ".####"))
        put('↵', g("....#", "....#", ".#..#", "#...#", "#####", ".#...", "..#.."))
        put('•', g(".....", ".....", "..#..", ".###.", "..#..", ".....", "....."))
        put('◀', g("...#.", "..##.", ".###.", "####.", ".###.", "..##.", "...#."))
        put('▶', g(".#...", ".##..", ".###.", "####.", ".###.", ".##..", ".#..."))
    }

    // Phase 3A: supports() used to rescan the whole string against the glyph
    // map on every recomposition. Cache the result per string (bounded,
    // access-ordered so hot labels stay resident).
    private val supportsCacheMax = 512
    private val supportsCache = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Boolean>?
        ): Boolean = size > supportsCacheMax
    }

    fun supports(text: String): Boolean {
        if (text.isEmpty()) return false
        synchronized(supportsCache) {
            supportsCache[text]?.let { return it }
        }
        val result = text.all { it in glyphs }
        synchronized(supportsCache) { supportsCache[text] = result }
        return result
    }

    fun glyphFor(ch: Char): IntArray? = glyphs[ch]
}

@Composable
fun DotMatrixText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    typographyStyle: KeyTypographyStyle,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight = FontWeight.Medium,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Clip
) {
    val useDotMatrix = typographyStyle == KeyTypographyStyle.DOT_MATRIX &&
        maxLines == 1 &&
        DotMatrixFont.supports(text)

    if (!useDotMatrix) {
        val fallbackFamily = when (typographyStyle) {
            KeyTypographyStyle.DOT_MATRIX -> FontFamily.Monospace
            KeyTypographyStyle.HARDWARE_MONO -> FontFamily.Monospace
            KeyTypographyStyle.CLEAN_SANS -> FontFamily.SansSerif
        }
        Text(
            text = text,
            color = color,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontFamily = fallbackFamily,
            maxLines = maxLines,
            overflow = overflow,
            modifier = modifier
        )
        return
    }

    val density = LocalDensity.current

    // Phase 3A: label geometry depends only on (text, fontSize, density), so
    // compute it once per label instead of re-deriving it inside a
    // BoxWithConstraints measure pass (which subcomposes on every frame).
    val metrics = remember(text, fontSize, density) {
        val glyphHeightDp = with(density) { fontSize.toDp() } * 0.88f
        val cellDp = glyphHeightDp / 7f
        val totalCellsWidth = if (text.isEmpty()) 0f else {
            text.length * DOT_CHAR_WIDTH_CELLS + (text.length - 1) * DOT_CHAR_GAP_CELLS
        }
        DotLabelMetrics(
            glyphHeightDp = glyphHeightDp,
            totalWidthDp = cellDp * totalCellsWidth
        )
    }

    val glyphArrays = remember(text) {
        text.map { DotMatrixFont.glyphFor(it) }
    }

    // Precomputed dot centers for this label, rebuilt only when the canvas
    // height (px) changes; filled during the measure pass below and consumed
    // by the Canvas draw pass of the same frame (measure always runs first).
    val drawState = remember { DotDrawState() }

    Canvas(
        modifier = modifier
            .clipToBounds()
            .layout { measurable, constraints ->
                // Same fit-to-width math the old BoxWithConstraints path used:
                // shrink (never below 0.4x) when the label is wider than the
                // space the parent offers, otherwise use the natural size.
                val maxWidthDp = if (constraints.hasBoundedWidth) {
                    with(density) { constraints.maxWidth.toDp() }
                } else {
                    Dp.Infinity
                }
                val fittedWidthDp = if (maxWidthDp.value.isFinite() && maxWidthDp < metrics.totalWidthDp) {
                    maxWidthDp
                } else {
                    metrics.totalWidthDp.coerceAtLeast(1.dp)
                }
                val scale = if (metrics.totalWidthDp > 0.dp) {
                    (fittedWidthDp / metrics.totalWidthDp).coerceIn(0.4f, 1f)
                } else {
                    1f
                }
                val fittedHeightDp = (metrics.glyphHeightDp * scale).coerceAtLeast(1.dp)

                val widthPx = with(density) { fittedWidthDp.roundToPx() }
                val heightPx = with(density) { fittedHeightDp.roundToPx() }
                drawState.update(text, glyphArrays, heightPx)

                val placeable = measurable.measure(Constraints.fixed(widthPx, heightPx))
                // Report a size coerced into the incoming constraints (as the
                // old wrapping Box did) and keep the canvas centered in it.
                val coercedWidth = widthPx.coerceIn(constraints.minWidth, constraints.maxWidth)
                val coercedHeight = heightPx.coerceIn(constraints.minHeight, constraints.maxHeight)
                layout(coercedWidth, coercedHeight) {
                    placeable.placeRelative(
                        (coercedWidth - widthPx) / 2,
                        (coercedHeight - heightPx) / 2
                    )
                }
            }
    ) {
        // One batched drawPoints for the whole label instead of one
        // drawCircle per dot. A round-capped point stroke of width 2r paints
        // exactly the filled disc of radius r that drawCircle painted.
        val points = drawState.points
        if (points.isNotEmpty()) {
            drawPoints(
                points = points,
                pointMode = PointMode.Points,
                color = color,
                strokeWidth = drawState.radius * 2f,
                cap = StrokeCap.Round
            )
        }
    }
}

private const val DOT_CHAR_WIDTH_CELLS = 5
private const val DOT_CHAR_GAP_CELLS = 1.4f

private data class DotLabelMetrics(
    val glyphHeightDp: Dp,
    val totalWidthDp: Dp
)

/**
 * Holds the precomputed dot centers for one [DotMatrixText] instance.
 * Rebuilt only when (text, glyphs, canvas height px) change, so a redraw at
 * the same size reuses the exact same list.
 */
private class DotDrawState {
    var points: List<Offset> = emptyList()
        private set
    var radius: Float = 0f
        private set

    private var cachedText: String? = null
    private var cachedGlyphs: List<IntArray?>? = null
    private var cachedHeightPx: Int = -1

    fun update(text: String, glyphArrays: List<IntArray?>, heightPx: Int) {
        if (text == cachedText && glyphArrays === cachedGlyphs && heightPx == cachedHeightPx) {
            return
        }
        val cellPx = heightPx / 7f
        radius = (cellPx * 0.42f).coerceAtLeast(0.8f)
        val charAdvancePx = (DOT_CHAR_WIDTH_CELLS + DOT_CHAR_GAP_CELLS) * cellPx
        val built = ArrayList<Offset>()
        glyphArrays.forEachIndexed { charIndex, rows ->
            if (rows == null) return@forEachIndexed
            val baseX = charIndex * charAdvancePx
            for (r in 0 until 7) {
                val rowBits = rows[r]
                if (rowBits == 0) continue
                val cy = r * cellPx + cellPx * 0.5f
                for (c in 0 until 5) {
                    if ((rowBits and (1 shl (4 - c))) != 0) {
                        built.add(Offset(baseX + c * cellPx + cellPx * 0.5f, cy))
                    }
                }
            }
        }
        points = built
        cachedText = text
        cachedGlyphs = glyphArrays
        cachedHeightPx = heightPx
    }
}
