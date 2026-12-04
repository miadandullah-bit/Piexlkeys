package com.pixelkeys.ime.keyboard

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixelkeys.ime.theme.DotMatrixFont
import com.pixelkeys.ime.theme.KeyTypographyStyle
import com.pixelkeys.ime.theme.KeyboardThemeSpec
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal data class KeyPreviewState(
    val keyId: String,
    val text: String,
    val centerX: Int,
    val topY: Int,
    val isSecondary: Boolean
)

/**
 * Phase 3A/3B: preview state lives in this holder so it is only *read*
 * inside the preview overlay composable (and, for coordinates, during
 * gestures) — showing/hiding the preview never recomposes the board.
 * [gridCoords] was added in 3B: the canvas grid reports its own layout
 * coordinates here so gesture code can place the preview bubble exactly
 * where the old per-key `onGloballyPositioned` coordinates placed it.
 */
internal class KeyPreviewHolder {
    var rootCoords by mutableStateOf<LayoutCoordinates?>(null)
    var gridCoords by mutableStateOf<LayoutCoordinates?>(null)
    var activePreview by mutableStateOf<KeyPreviewState?>(null)

    fun show(preview: KeyPreviewState) {
        activePreview = preview
    }

    fun hide(keyId: String) {
        if (activePreview?.keyId == keyId) {
            activePreview = null
        }
    }
}

/**
 * Pressed-key indices for the canvas grid. The set is only ever *read*
 * inside the Canvas draw block, so a press invalidates just the draw pass —
 * no recomposition, no relayout — exactly what Phase 3B requires. (The old
 * per-key `isPressed` snapshot state recomposed and relaid out the pressed
 * key's whole subtree on every press.)
 */
private class KeyPressHolder {
    var pressed by mutableStateOf<Set<Int>>(emptySet())

    fun press(flatIndex: Int) {
        pressed = pressed + flatIndex
    }

    fun release(flatIndex: Int) {
        pressed = pressed - flatIndex
    }

    fun clear() {
        if (pressed.isNotEmpty()) pressed = emptySet()
    }
}

/** Latest geometry, written by the grid's layout pass and shared by the
 *  draw pass and the gesture handler so all three agree on every rect. */
private class KeyGridState {
    var rects: List<KeyRect> = emptyList()
    var flatKeys: List<KeySpec> = emptyList()
}

/** Per-pointer gesture state, mirroring the locals the old KeyCap kept in
 *  its `awaitEachGesture` block. */
private class PointerTrack(
    val key: KeySpec,
    val flatIndex: Int,
    val rect: KeyRect,
    var lastX: Float,
    // Step 8: swipe-typing state for this pointer. [downX]/[downY] are
    // the raw touch-down point (the glide path is fed from raw positions,
    // never from key centres, so Step 4's re-resolution of the down
    // target does not distort the path).
    val downX: Float = lastX,
    val downY: Float = 0f
) {
    var isLongPressed: Boolean = false
    var trackpadActive: Boolean = false
    var job: Job? = null

    // Step 8: swipe decision for this pointer. Undecided until the
    // pointer either crosses the touch slop (→ swipe if the down key is
    // a letter and the layout has letter anchors) or is ruled out
    // (long-press armed first, non-letter key, no anchors). Once decided
    // it never flips back: a glide stays a glide, a tap stays a tap.
    var swipeDecided: Boolean = false
    var swipeActive: Boolean = false

    /** The key currently carrying the press highlight while gliding. */
    var swipeFlatIndex: Int = flatIndex

    /** Last raw point actually fed to the controller (feed throttling). */
    var lastFedX: Float = downX
    var lastFedY: Float = downY
}

/** Everything the draw pass needs for one key that does not depend on the
 *  canvas size or the pressed state; built once per (rows, theme, shift,
 *  trackpad, font size) change. */
private class KeyVisual(
    val key: KeySpec,
    val isCircle: Boolean,
    val bgColor: Color,
    val pressedBgColor: Color,
    val borderColor: Color,
    val labelText: String,
    val labelColor: Color,
    val labelFontSizeSp: Float,
    val labelWeight: FontWeight,
    val fullRectLabel: Boolean,
    val secondaryText: String?,
    val secondaryColor: Color
)

private fun buildKeyVisuals(
    rows: List<List<KeySpec>>,
    theme: KeyboardThemeSpec,
    shiftState: ShiftState,
    isTrackpadMode: Boolean,
    keyFontSizeSp: Float
): List<KeyVisual> {
    val isColorBlock = !theme.keyColorBlocks.isNullOrEmpty()
    val out = ArrayList<KeyVisual>(rows.sumOf { it.size })
    rows.forEachIndexed { rowIndex, row ->
        row.forEachIndexed { colIndex, key ->
            // Same swatch resolution the old KeyCap used, per key.
            val swatch = theme.resolveKeySwatch(
                rowIndex = rowIndex,
                colIndex = colIndex,
                key = key,
                isShiftActive = shiftState != ShiftState.OFF
            )
            val baseBg = if (key.type == KeyType.SPACE && isTrackpadMode) {
                theme.accentColor.copy(alpha = 0.25f)
            } else {
                swatch.background
            }
            val pressedBg = if (key.type == KeyType.ACTION || isColorBlock) {
                baseBg.copy(alpha = 0.78f)
            } else {
                theme.accentColor.copy(alpha = 0.28f)
            }
            val secondaryHintColor = if (isColorBlock) {
                swatch.text.copy(alpha = 0.72f)
            } else {
                theme.secondaryText
            }
            val trackpadDot = isTrackpadMode && key.type != KeyType.SPACE
            out += KeyVisual(
                key = key,
                isCircle = key.type == KeyType.ACTION && !isColorBlock,
                bgColor = baseBg,
                pressedBgColor = pressedBg,
                borderColor = swatch.border,
                labelText = when {
                    trackpadDot -> "•"
                    isTrackpadMode && key.type == KeyType.SPACE -> "◀  trackpad  ▶"
                    else -> key.label
                },
                labelColor = if (trackpadDot) {
                    secondaryHintColor.copy(alpha = 0.55f)
                } else {
                    swatch.text
                },
                labelFontSizeSp = when {
                    trackpadDot -> 14f
                    key.type == KeyType.SPACE -> 11f
                    key.type == KeyType.SYMBOLS || key.type == KeyType.LANGUAGE -> 12f
                    else -> keyFontSizeSp
                },
                labelWeight = when {
                    trackpadDot -> FontWeight.Medium
                    key.type == KeyType.ACTION -> FontWeight.Bold
                    else -> FontWeight.Medium
                },
                fullRectLabel = trackpadDot,
                secondaryText = if (trackpadDot) null else key.secondaryLabel,
                secondaryColor = secondaryHintColor
            )
        }
    }
    return out
}

// ---------------------------------------------------------------------------
// Label rendering
//
// Labels reproduce DotMatrixText exactly, in the same draw pass:
//  - DOT_MATRIX style + glyph-supported text: the deterministic 5x7 dot
//    math from DotMatrixGlyphs (fit-to-width scale in [0.4, 1], cell =
//    fittedHeight/7, radius = cell*0.42, advance = 6.4 cells), drawn as one
//    batched drawPoints per label from a cached point list.
//  - Everything else (Bengali, the emoji key, HARDWARE_MONO / CLEAN_SANS
//    themes): measured with a TextMeasurer using the same style the
//    material3 Text fallback merged (LocalTextStyle overridden by color /
//    size / weight / family) and the same loose constraints, then drawn at
//    the same centered/top-end position Compose layout produced.
// ---------------------------------------------------------------------------

private sealed interface LabelRender {
    val widthPx: Int
    val heightPx: Int
}

private class DotLabelRender(
    val points: List<Offset>,
    val radius: Float,
    override val widthPx: Int,
    override val heightPx: Int
) : LabelRender

private class TextLabelRender(
    val result: TextLayoutResult,
    override val widthPx: Int,
    override val heightPx: Int
) : LabelRender

private class LabelPainterCache {
    private data class DotKey(val text: String, val fontSizeSpBits: Int, val availWidthPx: Int)
    private data class TextKey(
        val text: String,
        val fontSizeSpBits: Int,
        val weight: FontWeight,
        val style: KeyTypographyStyle,
        val colorValue: ULong,
        val availWidthPx: Int,
        val availHeightPx: Int
    )

    private val dotCache = HashMap<DotKey, DotLabelRender>()
    private val textCache = HashMap<TextKey, TextLabelRender>()

    fun prepare(
        density: Density,
        textMeasurer: TextMeasurer,
        localTextStyle: TextStyle,
        theme: KeyboardThemeSpec,
        text: String,
        fontSizeSp: Float,
        weight: FontWeight,
        color: Color,
        availWidthPx: Int,
        availHeightPx: Int
    ): LabelRender {
        val useDotMatrix = theme.typographyStyle == KeyTypographyStyle.DOT_MATRIX &&
            DotMatrixFont.supports(text)
        return if (useDotMatrix) {
            val key = DotKey(text, fontSizeSp.toBits(), availWidthPx)
            dotCache.getOrPut(key) { computeDotLabel(density, text, fontSizeSp, availWidthPx) }
        } else {
            val key = TextKey(
                text, fontSizeSp.toBits(), weight, theme.typographyStyle,
                color.value, availWidthPx, availHeightPx
            )
            textCache.getOrPut(key) {
                val mergedStyle = localTextStyle.merge(
                    TextStyle(
                        color = color,
                        fontSize = fontSizeSp.sp,
                        fontWeight = weight,
                        fontFamily = theme.keyFontFamily()
                    )
                )
                val result = textMeasurer.measure(
                    text = text,
                    style = mergedStyle,
                    overflow = TextOverflow.Clip,
                    softWrap = true,
                    maxLines = 1,
                    constraints = Constraints(
                        maxWidth = availWidthPx.coerceAtLeast(0),
                        maxHeight = availHeightPx.coerceAtLeast(0)
                    )
                )
                TextLabelRender(result, result.size.width, result.size.height)
            }
        }
    }

    /** Mirrors DotMatrixText's measure math (post-3A) point for point. */
    private fun computeDotLabel(
        density: Density,
        text: String,
        fontSizeSp: Float,
        availWidthPx: Int
    ): DotLabelRender {
        val glyphHeightDp = with(density) { fontSizeSp.sp.toDp() } * 0.88f
        val cellDp = glyphHeightDp / 7f
        val totalCellsWidth = if (text.isEmpty()) 0f else {
            text.length * 5f + (text.length - 1) * 1.4f
        }
        val totalWidthDp = cellDp * totalCellsWidth
        val maxWidthDp = with(density) { availWidthPx.toDp() }
        val fittedWidthDp = if (maxWidthDp < totalWidthDp) {
            maxWidthDp
        } else {
            totalWidthDp.coerceAtLeast(1.dp)
        }
        val scale = if (totalWidthDp > 0.dp) {
            (fittedWidthDp / totalWidthDp).coerceIn(0.4f, 1f)
        } else {
            1f
        }
        val fittedHeightDp = (glyphHeightDp * scale).coerceAtLeast(1.dp)
        val widthPx = with(density) { fittedWidthDp.roundToPx() }
        val heightPx = with(density) { fittedHeightDp.roundToPx() }

        // Same point generation as DotDrawState.update.
        val cellPx = heightPx / 7f
        val radius = (cellPx * 0.42f).coerceAtLeast(0.8f)
        val charAdvancePx = (5f + 1.4f) * cellPx
        val points = ArrayList<Offset>()
        text.forEachIndexed { charIndex, ch ->
            val rowsBits = DotMatrixFont.glyphFor(ch) ?: return@forEachIndexed
            val baseX = charIndex * charAdvancePx
            for (r in 0 until 7) {
                val rowBits = rowsBits[r]
                if (rowBits == 0) continue
                val cy = r * cellPx + cellPx * 0.5f
                for (c in 0 until 5) {
                    if ((rowBits and (1 shl (4 - c))) != 0) {
                        points.add(Offset(baseX + c * cellPx + cellPx * 0.5f, cy))
                    }
                }
            }
        }
        return DotLabelRender(points, radius, widthPx, heightPx)
    }
}

private fun DrawScope.drawLabel(
    render: LabelRender,
    originX: Int,
    originY: Int,
    color: Color,
    alpha: Float
) {
    when (render) {
        is DotLabelRender -> {
            if (render.points.isNotEmpty()) {
                withTransform({
                    translate(originX.toFloat(), originY.toFloat())
                }) {
                    drawPoints(
                        points = render.points,
                        pointMode = PointMode.Points,
                        color = if (alpha >= 1f) color else color.copy(alpha = color.alpha * alpha),
                        strokeWidth = render.radius * 2f,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
        is TextLabelRender -> drawText(
            textLayoutResult = render.result,
            topLeft = Offset(originX.toFloat(), originY.toFloat()),
            alpha = alpha
        )
    }
}

// ---------------------------------------------------------------------------
// The grid
// ---------------------------------------------------------------------------

@Composable
internal fun CanvasKeyGrid(
    rows: List<List<KeySpec>>,
    theme: KeyboardThemeSpec,
    keyFontSizeSp: Float,
    keyHeight: Dp,
    isTrackpadMode: Boolean,
    shiftState: ShiftState,
    previewHolder: KeyPreviewHolder,
    onTap: (KeySpec) -> Unit,
    onSecondaryTap: (String) -> Unit,
    onBackspaceRepeatTick: () -> Unit,
    onTrackpadStart: () -> Unit,
    onTrackpadDrag: (Float) -> Unit,
    onTrackpadEnd: () -> Unit,
    modifier: Modifier = Modifier,
    // Step 4: touch prediction (dynamic hit targets). All optional — with
    // the defaults the grid behaves exactly as before (pure bounds
    // hit-test). When enabled, the initial down target may be re-resolved
    // by TouchPredictionEngine; long-press, secondary chars, backspace
    // repeat and the space trackpad are untouched.
    touchPredictionEnabled: Boolean = false,
    touchCalibration: TouchCalibration? = null,
    touchPriorsProvider: (() -> Map<Char, Float>?)? = null,
    onTouchCalibrationSample: (() -> Unit)? = null,
    // Step 5: fired on touch DOWN with the resolved key and the grid's
    // view, so haptics land on finger-down (the board wires this to
    // HapticController.performKeyDown via the controller).
    onKeyDown: ((KeySpec, android.view.View) -> Unit)? = null,
    // Step 8: swipe typing. All optional — with the defaults the grid
    // behaves exactly as before. When [swipeEnabled], a single-finger
    // glide that starts on a letter key and crosses the touch slop
    // before any long-press arms becomes a swipe: the pending
    // long-press job is cancelled, the key preview hides, raw points
    // (normalized by SwipePathNormalizer) stream to [onSwipeUpdate],
    // and finger-up calls [onSwipeEnd] INSTEAD of onTap. Taps,
    // long-press secondaries, backspace repeat, the space trackpad and
    // multi-touch rollover are untouched: movement is only ever
    // interpreted for the pointer whose down key is a letter, and only
    // until its gesture is decided (see PointerTrack.swipeDecided).
    swipeEnabled: Boolean = false,
    onSwipeUpdate: ((Float, Float) -> Unit)? = null,
    onSwipeEnd: (() -> Unit)? = null
) {
    val density = LocalDensity.current
    val keyHeightPx = with(density) { keyHeight.roundToPx() }
    // The old tree's fixed spacings: Column spacedBy(6.dp), Row spacedBy(5.dp).
    val rowGapPx = with(density) { 6.dp.roundToPx() }
    val colGapPx = with(density) { 5.dp.roundToPx() }

    val textMeasurer = rememberTextMeasurer()
    val localTextStyle = LocalTextStyle.current
    // Long-press timers run on the composition scope, as the old KeyCap's
    // did; the gesture handler cancels them on pointer-up / restart.
    val gestureScope = rememberCoroutineScope()
    val pressHolder = remember { KeyPressHolder() }
    val labelCache = remember { LabelPainterCache() }
    val gridState = remember { KeyGridState() }

    val visuals = remember(rows, theme, shiftState, isTrackpadMode, keyFontSizeSp) {
        buildKeyVisuals(rows, theme, shiftState, isTrackpadMode, keyFontSizeSp)
    }

    val currentOnTap = rememberUpdatedState(onTap)
    val currentOnSecondaryTap = rememberUpdatedState(onSecondaryTap)
    val currentOnBackspaceRepeatTick = rememberUpdatedState(onBackspaceRepeatTick)
    val currentOnTrackpadStart = rememberUpdatedState(onTrackpadStart)
    val currentOnTrackpadDrag = rememberUpdatedState(onTrackpadDrag)
    val currentOnTrackpadEnd = rememberUpdatedState(onTrackpadEnd)
    val currentTouchPriorsProvider = rememberUpdatedState(touchPriorsProvider)
    val currentOnTouchCalibrationSample = rememberUpdatedState(onTouchCalibrationSample)
    val currentOnKeyDown = rememberUpdatedState(onKeyDown)
    val currentOnSwipeUpdate = rememberUpdatedState(onSwipeUpdate)
    val currentOnSwipeEnd = rememberUpdatedState(onSwipeEnd)
    val gridView = androidx.compose.ui.platform.LocalView.current

    Canvas(
        modifier = modifier
            .layout { measurable, constraints ->
                val width = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
                val rects = KeyGridGeometry.compute(rows, width, keyHeightPx, rowGapPx, colGapPx)
                gridState.rects = rects
                gridState.flatKeys = rows.flatten()
                val height = KeyGridGeometry.totalHeight(rows.size, keyHeightPx, rowGapPx)
                val placeable = measurable.measure(Constraints.fixed(width, height))
                layout(width, height) { placeable.place(0, 0) }
            }
            .onGloballyPositioned { previewHolder.gridCoords = it }
            .pointerInput(rows) {
                val tracks = HashMap<PointerId, PointerTrack>()
                // Step 8: gesture thresholds in raw pixels. A letter-key
                // press turns into a swipe once the pointer strays
                // farther than the touch slop from its down point;
                // streamed path points are thinned to about a quarter
                // of the slop, so a fast glide still yields a faithful
                // polyline without flooding the controller with
                // near-duplicate points.
                val swipeSlopPx = viewConfiguration.touchSlop
                val swipeFeedStepPx = swipeSlopPx * 0.25f
                try {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            for (change in event.changes) {
                                val track = tracks[change.id]
                                when {
                                    change.pressed && !change.previousPressed -> {
                                        if (track == null) {
                                            val visualIndex = KeyGridGeometry.hitTest(
                                                gridState.rects, change.position.x, change.position.y
                                            )
                                            // Step 4: touch prediction may
                                            // re-resolve the down target to a
                                            // neighbouring key (see
                                            // TouchPredictionEngine). With it
                                            // off this is the plain hit-test.
                                            val flatIndex = if (touchPredictionEnabled &&
                                                touchCalibration != null
                                            ) {
                                                val letters = HashMap<Int, Char>()
                                                gridState.flatKeys.forEachIndexed { i, k ->
                                                    if (k.type == KeyType.CHAR && k.output.length == 1) {
                                                        letters[i] = k.output[0].lowercaseChar()
                                                    }
                                                }
                                                val resolved = TouchPredictionEngine.resolve(
                                                    x = change.position.x,
                                                    y = change.position.y,
                                                    rects = gridState.rects,
                                                    letters = letters,
                                                    visualIndex = visualIndex,
                                                    priors = currentTouchPriorsProvider.value?.invoke(),
                                                    calibration = touchCalibration,
                                                    enabled = true
                                                )
                                                if (resolved == visualIndex) {
                                                    // Confident tap: geometry and
                                                    // the model agree — feed the
                                                    // personal calibration.
                                                    val vRect = gridState.rects.getOrNull(visualIndex)
                                                    val vKey = gridState.flatKeys.getOrNull(visualIndex)
                                                    if (vRect != null && vKey != null &&
                                                        vKey.type == KeyType.CHAR
                                                    ) {
                                                        touchCalibration.recordSample(
                                                            rowIndex = vRect.rowIndex,
                                                            dxPx = change.position.x - vRect.centerX,
                                                            dyPx = change.position.y - vRect.centerY,
                                                            keyWidthPx = vRect.width,
                                                            keyHeightPx = vRect.height
                                                        )
                                                        currentOnTouchCalibrationSample.value?.invoke()
                                                    }
                                                }
                                                resolved
                                            } else {
                                                visualIndex
                                            }
                                            val key = gridState.flatKeys.getOrNull(flatIndex)
                                            val rect = gridState.rects.getOrNull(flatIndex)
                                            // A second finger landing on an already
                                            // tracked key is ignored, as it was when
                                            // the key had its own gesture scope.
                                            if (key != null && rect != null &&
                                                tracks.values.none { it.flatIndex == flatIndex }
                                            ) {
                                                val newTrack = PointerTrack(
                                                    key = key,
                                                    flatIndex = flatIndex,
                                                    rect = rect,
                                                    lastX = change.position.x,
                                                    downY = change.position.y
                                                )
                                                tracks[change.id] = newTrack
                                                pressHolder.press(flatIndex)
                                                // Step 5: haptics on DOWN,
                                                // for the (possibly
                                                // prediction-resolved) key.
                                                currentOnKeyDown.value?.invoke(key, gridView)
                                                showKeyPreview(previewHolder, rect, key, isSecondary = false)
                                                newTrack.job = gestureScope.launch {
                                                    runLongPress(
                                                        track = newTrack,
                                                        previewHolder = previewHolder,
                                                        onBackspaceRepeatTick = { currentOnBackspaceRepeatTick.value() },
                                                        onTrackpadStart = { currentOnTrackpadStart.value() }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    change.pressed && track != null -> {
                                        // Only the space bar consumes moves (trackpad),
                                        // exactly like the old per-key gesture loop.
                                        if (track.key.type == KeyType.SPACE) {
                                            val rawDx = change.position.x - track.lastX
                                            track.lastX = change.position.x
                                            if (track.trackpadActive && rawDx != 0f) {
                                                change.consume()
                                                // The old pointerInput sat inside the
                                                // pressed key's graphicsLayer (scale
                                                // 1.04 about the center), so drag
                                                // deltas arrived in layer space:
                                                // screen dx / 1.04. Keep the same
                                                // trackpad sensitivity.
                                                currentOnTrackpadDrag.value(rawDx / 1.04f)
                                            }
                                        } else if (swipeEnabled && currentOnSwipeUpdate.value != null) {
                                            // Step 8: swipe typing. Only a
                                            // letter-key press can become a
                                            // glide, and only if it crosses
                                            // the slop before its long-press
                                            // arms — a key whose secondary
                                            // already armed keeps the old
                                            // behaviour exactly (moves
                                            // ignored, secondary fires on
                                            // up). At most one glide runs at
                                            // a time; other pointers keep
                                            // their normal tap semantics.
                                            val px = change.position.x
                                            val py = change.position.y
                                            if (!track.swipeDecided) {
                                                val dx = px - track.downX
                                                val dy = py - track.downY
                                                if (!track.isLongPressed &&
                                                    dx * dx + dy * dy > swipeSlopPx * swipeSlopPx
                                                ) {
                                                    track.swipeDecided = true
                                                    val start = if (SwipePathNormalizer.isSwipeStartKey(track.key) &&
                                                        tracks.values.none { it.swipeActive }
                                                    ) {
                                                        SwipePathNormalizer.normalize(
                                                            gridState.rects, gridState.flatKeys,
                                                            track.downX, track.downY
                                                        )
                                                    } else {
                                                        null
                                                    }
                                                    if (start != null) {
                                                        track.swipeActive = true
                                                        // The pending secondary
                                                        // long-press must not
                                                        // arm mid-glide.
                                                        track.job?.cancel()
                                                        previewHolder.hide(track.key.id)
                                                        currentOnSwipeUpdate.value
                                                            ?.invoke(start.first, start.second)
                                                        track.lastFedX = track.downX
                                                        track.lastFedY = track.downY
                                                    }
                                                }
                                            }
                                            if (track.swipeActive) {
                                                change.consume()
                                                // The press highlight follows
                                                // the finger, through the
                                                // same pressed set the draw
                                                // pass already renders.
                                                val hover = KeyGridGeometry.hitTest(
                                                    gridState.rects, px, py
                                                )
                                                if (hover >= 0 && hover != track.swipeFlatIndex) {
                                                    pressHolder.release(track.swipeFlatIndex)
                                                    pressHolder.press(hover)
                                                    track.swipeFlatIndex = hover
                                                }
                                                val fdx = px - track.lastFedX
                                                val fdy = py - track.lastFedY
                                                if (fdx * fdx + fdy * fdy >= swipeFeedStepPx * swipeFeedStepPx) {
                                                    val n = SwipePathNormalizer.normalize(
                                                        gridState.rects, gridState.flatKeys, px, py
                                                    )
                                                    if (n != null) {
                                                        currentOnSwipeUpdate.value
                                                            ?.invoke(n.first, n.second)
                                                        track.lastFedX = px
                                                        track.lastFedY = py
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    !change.pressed && change.previousPressed && track != null -> {
                                        tracks.remove(change.id)
                                        track.job?.cancel()
                                        // Step 8: while gliding, the press
                                        // highlight sits on swipeFlatIndex,
                                        // not on the down key.
                                        pressHolder.release(
                                            if (track.swipeActive) track.swipeFlatIndex else track.flatIndex
                                        )
                                        previewHolder.hide(track.key.id)
                                        val secLabel = track.key.secondaryLabel
                                        when {
                                            track.trackpadActive -> currentOnTrackpadEnd.value()
                                            track.swipeActive -> {
                                                // The lift position is the
                                                // path's end — the decoder
                                                // reads its end-letter
                                                // candidates from it, so feed
                                                // it unthrottled, then end
                                                // the glide INSTEAD of
                                                // tapping the down key.
                                                val end = SwipePathNormalizer.normalize(
                                                    gridState.rects, gridState.flatKeys,
                                                    change.position.x, change.position.y
                                                )
                                                if (end != null) {
                                                    currentOnSwipeUpdate.value
                                                        ?.invoke(end.first, end.second)
                                                }
                                                currentOnSwipeEnd.value?.invoke()
                                            }
                                            track.isLongPressed && track.key.type == KeyType.CHAR &&
                                                secLabel != null -> currentOnSecondaryTap.value(secLabel)
                                            !track.isLongPressed -> currentOnTap.value(track.key)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    // Handler restarted (rows changed) or removed mid-gesture:
                    // drop timers, pressed visuals and previews, and fire
                    // nothing — the same end state as the old KeyCap leaving
                    // composition mid-press.
                    tracks.values.forEach {
                        it.job?.cancel()
                        previewHolder.hide(it.key.id)
                    }
                    tracks.clear()
                    pressHolder.clear()
                }
            }
    ) {
        val rects = gridState.rects
        val pressed = pressHolder.pressed
        val cornerRadiusPx = theme.keyCornerRadiusDp.dp.toPx()
        val padPx = 3.dp.roundToPx()
        val secondaryEndPadPx = 2.dp.roundToPx()

        visuals.forEachIndexed { index, visual ->
            val rect = rects.getOrNull(index) ?: return@forEachIndexed
            val isPressed = index in pressed
            if (isPressed) {
                // The old graphicsLayer press effect: scale 1.04 about the
                // key center, shifted up 3px, applied to background, border
                // and labels together.
                withTransform({
                    translate(rect.centerX, rect.centerY - 3f)
                    scale(1.04f, 1.04f, Offset.Zero)
                    translate(-rect.centerX, -rect.centerY)
                }) {
                    drawKeyBody(visual, rect, isPressed = true, theme, cornerRadiusPx, padPx, secondaryEndPadPx, labelCache, textMeasurer, localTextStyle)
                }
            } else {
                drawKeyBody(visual, rect, isPressed = false, theme, cornerRadiusPx, padPx, secondaryEndPadPx, labelCache, textMeasurer, localTextStyle)
            }
        }
    }
}

/** The old KeyCap's long-press timers, unchanged: backspace repeats from
 *  340ms every 45ms, a secondary character arms at 300ms, the space
 *  trackpad arms at 260ms. Runs on the composition scope (as the old
 *  KeyCap's timers did) and is cancelled on pointer-up. */
private suspend fun runLongPress(
    track: PointerTrack,
    previewHolder: KeyPreviewHolder,
    onBackspaceRepeatTick: () -> Unit,
    onTrackpadStart: () -> Unit
) {
    val key = track.key
    when {
        key.type == KeyType.BACKSPACE -> {
            delay(340L)
            track.isLongPressed = true
            while (true) {
                onBackspaceRepeatTick()
                delay(45L)
            }
        }
        key.type == KeyType.CHAR && key.secondaryLabel != null -> {
            delay(300L)
            track.isLongPressed = true
            showKeyPreview(previewHolder, track.rect, key, isSecondary = true)
        }
        key.type == KeyType.SPACE -> {
            delay(260L)
            track.isLongPressed = true
            track.trackpadActive = true
            onTrackpadStart()
        }
    }
}

/** Same preview placement math the old KeyCap used: the key's top-left in
 *  board-root coordinates, bubble centered on the key's horizontal center. */
private fun showKeyPreview(
    holder: KeyPreviewHolder,
    rect: KeyRect,
    key: KeySpec,
    isSecondary: Boolean
) {
    if (key.type != KeyType.CHAR) return
    val gridCoords = holder.gridCoords
    val rootCoords = holder.rootCoords
    if (gridCoords != null && rootCoords != null && gridCoords.isAttached && rootCoords.isAttached) {
        val pos = rootCoords.localPositionOf(gridCoords, Offset(rect.left.toFloat(), rect.top.toFloat()))
        holder.show(
            KeyPreviewState(
                keyId = key.id,
                text = if (isSecondary && key.secondaryLabel != null) key.secondaryLabel else key.label,
                centerX = (pos.x + rect.width / 2f).roundToInt(),
                topY = pos.y.roundToInt(),
                isSecondary = isSecondary
            )
        )
    }
}

private fun DrawScope.drawKeyBody(
    visual: KeyVisual,
    rect: KeyRect,
    isPressed: Boolean,
    theme: KeyboardThemeSpec,
    cornerRadiusPx: Float,
    padPx: Int,
    secondaryEndPadPx: Int,
    labelCache: LabelPainterCache,
    textMeasurer: TextMeasurer,
    localTextStyle: TextStyle
) {
    val topLeft = Offset(rect.left.toFloat(), rect.top.toFloat())
    val sizeF = Size(rect.width.toFloat(), rect.height.toFloat())
    val bgColor = if (isPressed) visual.pressedBgColor else visual.bgColor
    val borderColor = if (isPressed) theme.accentColor else visual.borderColor
    val borderWidthPx = (if (isPressed) 1.5.dp else if (theme.isHardwareBevel) 1.2.dp else 0.7.dp).toPx()
    val halfStroke = borderWidthPx / 2f
    val insetTopLeft = Offset(topLeft.x + halfStroke, topLeft.y + halfStroke)
    val insetSize = Size(
        (rect.width - borderWidthPx).coerceAtLeast(0f),
        (rect.height - borderWidthPx).coerceAtLeast(0f)
    )

    // Background, then border fully inside the bounds — the same paint
    // order as the old .clip(shape).background(...).border(...) chain.
    if (visual.isCircle) {
        drawOval(color = bgColor, topLeft = topLeft, size = sizeF)
        drawOval(
            color = borderColor,
            topLeft = insetTopLeft,
            size = insetSize,
            style = Stroke(width = borderWidthPx)
        )
    } else {
        drawRoundRect(
            color = bgColor,
            topLeft = topLeft,
            size = sizeF,
            cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx)
        )
        drawRoundRect(
            color = borderColor,
            topLeft = insetTopLeft,
            size = insetSize,
            cornerRadius = CornerRadius(
                (cornerRadiusPx - halfStroke).coerceAtLeast(0f),
                (cornerRadiusPx - halfStroke).coerceAtLeast(0f)
            ),
            style = Stroke(width = borderWidthPx)
        )
    }

    if (visual.fullRectLabel) {
        // Trackpad mode: a lone "•" centered in the full key rect (the old
        // code swapped the key's whole content for it, no padding box).
        val render = labelCache.prepare(
            density = this,
            textMeasurer = textMeasurer,
            localTextStyle = localTextStyle,
            theme = theme,
            text = visual.labelText,
            fontSizeSp = visual.labelFontSizeSp,
            weight = visual.labelWeight,
            color = visual.labelColor,
            availWidthPx = rect.width,
            availHeightPx = rect.height
        )
        drawLabel(
            render = render,
            originX = rect.left + (rect.width - render.widthPx) / 2,
            originY = rect.top + (rect.height - render.heightPx) / 2,
            color = visual.labelColor,
            alpha = 1f
        )
        return
    }

    // Secondary hint first (the main label was declared after it in the old
    // content Box, so it paints on top).
    val secondaryText = visual.secondaryText
    if (secondaryText != null) {
        val availW = rect.width - 2 * padPx - secondaryEndPadPx
        val availH = rect.height - 2 * padPx
        val render = labelCache.prepare(
            density = this,
            textMeasurer = textMeasurer,
            localTextStyle = localTextStyle,
            theme = theme,
            text = secondaryText,
            fontSizeSp = 8.5f,
            weight = FontWeight.Medium,
            color = visual.secondaryColor,
            availWidthPx = availW,
            availHeightPx = availH
        )
        drawLabel(
            render = render,
            originX = rect.right - padPx - secondaryEndPadPx - render.widthPx,
            originY = rect.top + padPx,
            color = visual.secondaryColor,
            alpha = 0.85f
        )
    }

    // Main label, centered in the 3.dp-padded content box, as before.
    val availW = rect.width - 2 * padPx
    val availH = rect.height - 2 * padPx
    val render = labelCache.prepare(
        density = this,
        textMeasurer = textMeasurer,
        localTextStyle = localTextStyle,
        theme = theme,
        text = visual.labelText,
        fontSizeSp = visual.labelFontSizeSp,
        weight = visual.labelWeight,
        color = visual.labelColor,
        availWidthPx = availW,
        availHeightPx = availH
    )
    drawLabel(
        render = render,
        originX = rect.left + padPx + (availW - render.widthPx) / 2,
        originY = rect.top + padPx + (availH - render.heightPx) / 2,
        color = visual.labelColor,
        alpha = 1f
    )
}
