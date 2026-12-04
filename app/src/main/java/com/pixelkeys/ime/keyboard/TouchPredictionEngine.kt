package com.pixelkeys.ime.keyboard

import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Step 4: touch prediction — dynamic hit targets (Gboard/Apple style).
 *
 * On touch-down the engine scores the keys whose centres lie within
 * [CANDIDATE_RADIUS] key-widths of the point:
 *
 *     score = spatialLikelihood × linguisticPrior
 *
 * spatialLikelihood is a gaussian falloff from the key's centre, shifted by
 * the user's per-row personal calibration offset and widened by the
 * personal sigma (see [TouchCalibration]). The linguistic prior is the
 * probability of that letter next given the composing prefix, supplied by
 * the caller from the dictionary index (max-normalised, so the most likely
 * letter has prior 1.0); space/backspace/shift and every non-letter key
 * keep prior = 1 (neutral), and on symbol/number layers the caller passes
 * no priors at all so selection is spatial-only.
 *
 * The best candidate replaces the visually-hit key only when it wins
 * clearly — score ≥ [OVERRIDE_THRESHOLD] × the visual key's score — so
 * dead-centre taps can never change key. Visual key sizes never change;
 * only the invisible hit target moves.
 *
 * Pure JVM (operates on [KeyRect] geometry only) so it is unit-testable
 * and reusable from the simulation test that stands in for the on-device
 * wrong-key recorder.
 */
object TouchPredictionEngine {

    /** A challenger must beat the visual key by this factor to override it. */
    const val OVERRIDE_THRESHOLD: Float = 1.35f

    /** Candidates are keys whose centres are within this many key-widths. */
    const val CANDIDATE_RADIUS: Float = 1.6f

    /** Prior given to a letter the dictionary says cannot follow the prefix. */
    const val ABSENT_LETTER_PRIOR: Float = 0.02f

    /**
     * Resolves the flat index to register for a touch-down at ([x], [y]).
     *
     * @param rects full grid geometry (flat order).
     * @param letters flatIndex → lowercase letter for single-letter CHAR
     *   keys; keys absent from the map are prior-neutral.
     * @param visualIndex the key whose bounds contain the point (or -1).
     * @param priors max-normalised next-letter priors for the current
     *   composing prefix, or null for spatial-only selection.
     * @return the flat index to register — [visualIndex] unless a
     *   challenger clears the override threshold.
     */
    fun resolve(
        x: Float,
        y: Float,
        rects: List<KeyRect>,
        letters: Map<Int, Char>,
        visualIndex: Int,
        priors: Map<Char, Float>?,
        calibration: TouchCalibration,
        enabled: Boolean
    ): Int {
        if (!enabled) return visualIndex
        if (visualIndex < 0) {
            // The point fell in a gap between keys: bounds hit-testing
            // registers nothing at all (the tap is dropped). Prediction
            // expands the keys' invisible hit areas into the gaps, so the
            // best-scoring candidate in the window wins outright — there
            // is no visual key to override.
            return resolveGap(x, y, rects, letters, priors, calibration)
        }
        val visual = rects.getOrNull(visualIndex) ?: return visualIndex
        // Sigma and the candidate window are expressed in units of the
        // *visual* key's size (the standard letter-key size for letter
        // taps), per axis: keys are taller than they are wide, so the
        // gaussian is anisotropic (σx from key width, σy from key
        // height) — an isotropic σ in width units would score vertical
        // neighbours far too low, and using each candidate's own size
        // would give the very wide space bar an enormous gaussian and
        // make it a magnet for bottom-row letters.
        val refWidth = visual.width.toFloat()
        val refHeight = visual.height.toFloat()
        val visualScore = score(x, y, visual, letters[visualIndex], priors, calibration, refWidth, refHeight)

        var bestIndex = visualIndex
        var bestScore = visualScore
        for (rect in rects) {
            if (rect.flatIndex == visualIndex) continue
            // Candidate window: centres within 1.6 key-widths (x) /
            // 1.6 key-heights (y) of the point — an elliptical window.
            val dx = (x - rect.centerX) / (CANDIDATE_RADIUS * refWidth)
            val dy = (y - rect.centerY) / (CANDIDATE_RADIUS * refHeight)
            if (dx * dx + dy * dy > 1f) continue
            val s = score(x, y, rect, letters[rect.flatIndex], priors, calibration, refWidth, refHeight)
            if (s > bestScore) {
                bestScore = s
                bestIndex = rect.flatIndex
            }
        }
        return if (bestIndex != visualIndex && bestScore >= OVERRIDE_THRESHOLD * visualScore) {
            bestIndex
        } else {
            visualIndex
        }
    }

    /** Best-scoring candidate for a point no key's bounds contain, or -1
     *  when no key centre is inside the candidate window. Reference size
     *  comes from the nearest candidate (there is no visual key). */
    private fun resolveGap(
        x: Float,
        y: Float,
        rects: List<KeyRect>,
        letters: Map<Int, Char>,
        priors: Map<Char, Float>?,
        calibration: TouchCalibration
    ): Int {
        var nearest: KeyRect? = null
        var nearestDistSq = Float.MAX_VALUE
        for (rect in rects) {
            val dx = x - rect.centerX
            val dy = y - rect.centerY
            val d = dx * dx + dy * dy
            if (d < nearestDistSq) {
                nearestDistSq = d
                nearest = rect
            }
        }
        val ref = nearest ?: return -1
        val refWidth = ref.width.toFloat()
        val refHeight = ref.height.toFloat()
        var bestIndex = -1
        var bestScore = 0f
        for (rect in rects) {
            val dx = (x - rect.centerX) / (CANDIDATE_RADIUS * refWidth)
            val dy = (y - rect.centerY) / (CANDIDATE_RADIUS * refHeight)
            if (dx * dx + dy * dy > 1f) continue
            val s = score(x, y, rect, letters[rect.flatIndex], priors, calibration, refWidth, refHeight)
            if (s > bestScore) {
                bestScore = s
                bestIndex = rect.flatIndex
            }
        }
        return bestIndex
    }

    private fun score(
        x: Float,
        y: Float,
        rect: KeyRect,
        letter: Char?,
        priors: Map<Char, Float>?,
        calibration: TouchCalibration,
        refWidthPx: Float,
        refHeightPx: Float
    ): Float {
        val row = calibration.row(rect.rowIndex)
        val cx = rect.centerX + row.meanDxPx
        val cy = rect.centerY + row.meanDyPx
        val sigmaX = (row.sigmaScale * refWidthPx).coerceAtLeast(1f)
        val sigmaY = (row.sigmaScale * refHeightPx).coerceAtLeast(1f)
        val dx = x - cx
        val dy = y - cy
        val spatial = exp(-(dx * dx / (2f * sigmaX * sigmaX) + dy * dy / (2f * sigmaY * sigmaY)))
        val prior = when {
            priors == null -> 1f
            letter == null -> 1f // space/backspace/shift/etc: neutral per spec
            else -> priors[letter] ?: ABSENT_LETTER_PRIOR
        }
        return spatial * prior
    }
}

/**
 * Step 4: per-row personal touch calibration.
 *
 * For confident taps (taps that registered the key geometry said they
 * hit), the board records (touch point − key centre). Each row keeps a
 * running mean offset (dx, dy) and a sigma expressed as a fraction of key
 * width; both feed [TouchPredictionEngine]'s spatial model. Sigma starts
 * at [DEFAULT_SIGMA_SCALE] (0.32 × key width) and only personalises once
 * [MIN_SAMPLES_FOR_SIGMA] samples exist, so a couple of early taps cannot
 * shrink or widen the model wildly. Everything clamps to sane bounds.
 *
 * Persisted as one tiny DataStore string: one `dx,dy,sigma,count` group
 * per row, `;`-separated (floats rounded to 3 decimals).
 */
class TouchCalibration {

    class Row {
        var meanDxPx: Float = 0f
        var meanDyPx: Float = 0f
        var sigmaScale: Float = DEFAULT_SIGMA_SCALE
        var samples: Int = 0

        /** Running sum of squared radial residuals, in key-width units². */
        internal var residualSqSum: Double = 0.0
    }

    private val rows = Array(MAX_ROWS) { Row() }

    fun row(rowIndex: Int): Row = rows[rowIndex.coerceIn(0, MAX_ROWS - 1)]

    /**
     * Records one confident tap on a key in [rowIndex] whose centre the
     * touch missed by ([dxPx], [dyPx]); the key size normalises the
     * sigma estimate per axis so rows of different key sizes stay
     * comparable.
     */
    fun recordSample(rowIndex: Int, dxPx: Float, dyPx: Float, keyWidthPx: Int, keyHeightPx: Int) {
        if (keyWidthPx <= 0 || keyHeightPx <= 0) return
        val row = row(rowIndex)
        row.samples += 1
        val n = row.samples
        row.meanDxPx += (dxPx - row.meanDxPx) / n
        row.meanDyPx += (dyPx - row.meanDyPx) / n
        if (n >= MIN_SAMPLES_FOR_SIGMA) {
            val rx = (dxPx - row.meanDxPx) / keyWidthPx
            val ry = (dyPx - row.meanDyPx) / keyHeightPx
            row.residualSqSum += (rx * rx + ry * ry).toDouble()
            val sigma = sqrt((row.residualSqSum / (2.0 * n)).toFloat())
            row.sigmaScale = sigma.coerceIn(MIN_SIGMA_SCALE, MAX_SIGMA_SCALE)
        }
    }

    fun encode(): String = rows.joinToString(";") { r ->
        "${fmt(r.meanDxPx)},${fmt(r.meanDyPx)},${fmt(r.sigmaScale)},${r.samples}"
    }

    /** Replaces this calibration's contents from [encode]'s format.
     *  Malformed input resets to defaults rather than crashing. */
    fun loadFrom(encoded: String) {
        val fresh = decode(encoded)
        for (i in rows.indices) {
            rows[i].meanDxPx = fresh.rows[i].meanDxPx
            rows[i].meanDyPx = fresh.rows[i].meanDyPx
            rows[i].sigmaScale = fresh.rows[i].sigmaScale
            rows[i].samples = fresh.rows[i].samples
            rows[i].residualSqSum = fresh.rows[i].residualSqSum
        }
    }

    companion object {
        const val MAX_ROWS: Int = 8
        const val DEFAULT_SIGMA_SCALE: Float = 0.32f
        const val MIN_SIGMA_SCALE: Float = 0.15f
        const val MAX_SIGMA_SCALE: Float = 0.60f
        const val MIN_SAMPLES_FOR_SIGMA: Int = 8

        private fun fmt(v: Float): String =
            (kotlin.math.round(v * 1000f) / 1000f).toString()

        fun decode(encoded: String): TouchCalibration {
            val out = TouchCalibration()
            if (encoded.isBlank()) return out
            val groups = encoded.split(";")
            for (i in 0 until minOf(groups.size, MAX_ROWS)) {
                val parts = groups[i].split(",")
                if (parts.size != 4) continue
                val dx = parts[0].toFloatOrNull() ?: continue
                val dy = parts[1].toFloatOrNull() ?: continue
                val sigma = parts[2].toFloatOrNull() ?: continue
                val count = parts[3].toIntOrNull() ?: continue
                val row = out.rows[i]
                row.meanDxPx = dx.coerceIn(-100f, 100f)
                row.meanDyPx = dy.coerceIn(-100f, 100f)
                row.sigmaScale = sigma.coerceIn(MIN_SIGMA_SCALE, MAX_SIGMA_SCALE)
                row.samples = count.coerceIn(0, 1_000_000)
                // Rebuild a consistent residual sum for the stored sigma so
                // further samples keep refining from the persisted state.
                if (row.samples >= MIN_SAMPLES_FOR_SIGMA) {
                    val s = row.sigmaScale.toDouble()
                    row.residualSqSum = 2.0 * row.samples * s * s
                }
            }
            return out
        }
    }
}
