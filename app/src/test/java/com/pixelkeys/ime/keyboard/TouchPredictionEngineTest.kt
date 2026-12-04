package com.pixelkeys.ime.keyboard

import com.pixelkeys.ime.data.prefs.InputLanguage
import com.pixelkeys.ime.engine.DictionaryProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Step 4 tests: touch prediction (dynamic hit targets).
 *
 * The last two tests are the JVM stand-in for the spec's acceptance
 * recorder (200 fast-typed sentences, wrong-key rate before/after): a
 * synthetic typist with a systematic downward/rightward bias plus
 * gaussian touch noise types 200 sentence instances over the real
 * QWERTY geometry; the same points are resolved with plain bounds
 * hit-testing (before) and with the prediction engine (after).
 */
class TouchPredictionEngineTest {

    private fun twoKeyRects(): List<KeyRect> = listOf(
        KeyRect(flatIndex = 0, rowIndex = 0, colIndex = 0, left = 0, top = 0, width = 100, height = 100),
        KeyRect(flatIndex = 1, rowIndex = 0, colIndex = 1, left = 100, top = 0, width = 100, height = 100)
    )

    private val twoKeyLetters = mapOf(0 to 'e', 1 to 'r')

    /** Priors after composing "th": 'e' dominates (the/they/them/then…). */
    private fun thPriors(): Map<Char, Float> = DictionaryProvider.fromWords(
        listOf(
            "the", "they", "them", "then", "there", "these",
            "this", "that", "through", "three", "throw"
        )
    ).nextLetterPriors("th")

    @Test
    fun nearMissIntoNeighbourTowardLikelyLetterResolvesToLikelyLetter() {
        // Tap at x=104: just inside 'r' bounds (the visual key), but far
        // closer to the boundary than to 'r' centre — the classic
        // near-miss. After "th", 'e' is overwhelmingly likely, so the
        // prediction must override geometry and register 'e'.
        val resolved = TouchPredictionEngine.resolve(
            x = 104f, y = 50f,
            rects = twoKeyRects(),
            letters = twoKeyLetters,
            visualIndex = 1,
            priors = thPriors(),
            calibration = TouchCalibration(),
            enabled = true
        )
        assertEquals(0, resolved)
    }

    @Test
    fun deadCenterTapNeverChangesKey() {
        // Dead centre of 'r': no prior, however strong, may move the tap.
        val resolved = TouchPredictionEngine.resolve(
            x = 150f, y = 50f,
            rects = twoKeyRects(),
            letters = twoKeyLetters,
            visualIndex = 1,
            priors = thPriors(),
            calibration = TouchCalibration(),
            enabled = true
        )
        assertEquals(1, resolved)
    }

    @Test
    fun gapTapResolvesToBestCandidate() {
        // Keys with a 20px gap between them; the tap lands in the gap,
        // where plain hit-testing would register nothing. Spatially the
        // point is equidistant, so the linguistic prior decides: 'e'.
        val gapRects = listOf(
            KeyRect(flatIndex = 0, rowIndex = 0, colIndex = 0, left = 0, top = 0, width = 90, height = 100),
            KeyRect(flatIndex = 1, rowIndex = 0, colIndex = 1, left = 110, top = 0, width = 90, height = 100)
        )
        val resolved = TouchPredictionEngine.resolve(
            x = 100f, y = 50f,
            rects = gapRects,
            letters = twoKeyLetters,
            visualIndex = -1,
            priors = thPriors(),
            calibration = TouchCalibration(),
            enabled = true
        )
        assertEquals(0, resolved)
        // And with prediction off, the gap tap stays a no-op.
        assertEquals(
            -1,
            TouchPredictionEngine.resolve(
                x = 100f, y = 50f,
                rects = gapRects,
                letters = twoKeyLetters,
                visualIndex = -1,
                priors = thPriors(),
                calibration = TouchCalibration(),
                enabled = false
            )
        )
    }

    @Test
    fun symbolsLayerNeverUsesLinguisticPrior() {
        // priors == null (symbol/number layers): spatial only, so the
        // same near-miss point stays on the visual key.
        val resolved = TouchPredictionEngine.resolve(
            x = 104f, y = 50f,
            rects = twoKeyRects(),
            letters = twoKeyLetters,
            visualIndex = 1,
            priors = null,
            calibration = TouchCalibration(),
            enabled = true
        )
        assertEquals(1, resolved)
    }

    @Test
    fun toggleOffMeansExactBounds() {
        val resolved = TouchPredictionEngine.resolve(
            x = 104f, y = 50f,
            rects = twoKeyRects(),
            letters = twoKeyLetters,
            visualIndex = 1,
            priors = thPriors(),
            calibration = TouchCalibration(),
            enabled = false
        )
        assertEquals(1, resolved)
    }

    @Test
    fun calibrationLearnsRowOffsetAndPersists() {
        val calibration = TouchCalibration()
        repeat(20) { calibration.recordSample(rowIndex = 0, dxPx = 10f, dyPx = 14f, keyWidthPx = 100, keyHeightPx = 100) }
        val row = calibration.row(0)
        assertEquals(10f, row.meanDxPx, 0.01f)
        assertEquals(14f, row.meanDyPx, 0.01f)
        assertEquals(20, row.samples)

        val restored = TouchCalibration.decode(calibration.encode())
        assertEquals(10f, restored.row(0).meanDxPx, 0.01f)
        assertEquals(14f, restored.row(0).meanDyPx, 0.01f)
        assertEquals(row.sigmaScale, restored.row(0).sigmaScale, 0.01f)
        assertEquals(20, restored.row(0).samples)

        // A tap exactly on the learned (shifted) centre of the visual key
        // resolves to that key even with a strong-prior neighbour.
        val resolved = TouchPredictionEngine.resolve(
            x = 160f, y = 64f,
            rects = twoKeyRects(),
            letters = twoKeyLetters,
            visualIndex = 1,
            priors = thPriors(),
            calibration = calibration,
            enabled = true
        )
        assertEquals(1, resolved)
    }

    @Test
    fun priorsFromDictionaryIndex() {
        val priors = thPriors()
        assertEquals(1.0f, priors.getValue('e'), 0.001f)
        assertTrue(priors.getValue('r') < priors.getValue('e'))
        assertTrue('z' !in priors)
    }

    // ------------------------------------------------------------------
    // Acceptance simulation (stand-in for the on-device recorder)
    // ------------------------------------------------------------------

    private val simWords = listOf(
        "the", "of", "and", "a", "to", "in", "is", "you", "that", "it", "he", "was", "for", "on",
        "are", "as", "with", "his", "they", "i", "at", "be", "this", "have", "from", "or", "one",
        "had", "by", "but", "not", "what", "all", "were", "we", "when", "your", "can", "said",
        "there", "use", "an", "each", "which", "she", "do", "how", "their", "if", "will", "up",
        "other", "about", "out", "many", "then", "them", "these", "so", "some", "her", "would",
        "make", "like", "him", "into", "time", "has", "look", "two", "more", "go", "see", "no",
        "way", "could", "people", "my", "than", "first", "been", "call", "who", "now", "find",
        "long", "down", "day", "did", "get", "come", "made", "may", "part", "home", "send",
        "file", "today", "going", "market", "late", "seen", "want", "working", "coming", "house",
        "try", "water", "cold", "morning", "good", "well", "back", "much", "before", "line",
        "right", "too", "mean", "old", "any", "same", "tell", "boy", "follow", "came", "want",
        "show", "also", "around", "form", "three", "small", "set", "put", "end", "does", "another",
        "well", "large", "must", "big", "even", "such", "because", "turn", "here", "why", "ask",
        "went", "men", "read", "need", "land", "different", "home", "us", "move", "try", "kind",
        "hand", "picture", "again", "change", "off", "play", "spell", "air", "away", "animal"
    )

    private val simSentences = listOf(
        "i will call you when i get home",
        "can you send me the file today",
        "we are going to the market now",
        "she said that she will be late",
        "this is the first time i have seen it",
        "what do you want to do today",
        "he has been working all day long",
        "they are coming to my house now",
        "you can make it if you try",
        "the water is cold in the morning",
        "i do not know what you mean",
        "she has a small house by the sea",
        "we need to go back home now",
        "he came home late in the day",
        "this is the right way to do it",
        "they have been here all day",
        "can i call you in the morning",
        "you said you would come today",
        "it is a good day to go out",
        "we will see what we can do"
    )

    private class SimResult(val baselineWrong: Int, val predictedWrong: Int, val total: Int)

    private fun runSimulation(noiseSigmaScale: Double, biasX: Float, biasY: Float): SimResult {
        val rows = KeyboardLayouts.getRows(
            language = InputLanguage.EN_US,
            layer = KeyboardLayer.ALPHA,
            shiftState = ShiftState.OFF,
            showNumberRow = false,
            showEmojiKey = true
        )
        val rects = KeyGridGeometry.compute(
            rows = rows, widthPx = 1080, keyHeightPx = 170, rowGapPx = 18, colGapPx = 15
        )
        val flatKeys = rows.flatten()
        val letters = HashMap<Int, Char>()
        val rectByChar = HashMap<Char, KeyRect>()
        var spaceRect: KeyRect? = null
        flatKeys.forEachIndexed { i, key ->
            val rect = rects[i]
            if (key.type == KeyType.CHAR && key.output.length == 1) {
                letters[i] = key.output[0].lowercaseChar()
                rectByChar[key.output[0].lowercaseChar()] = rect
            }
            if (key.type == KeyType.SPACE) spaceRect = rect
        }
        val provider = DictionaryProvider.fromWords(simWords)
        val calibration = TouchCalibration()
        val random = Random(42)

        var baselineWrong = 0
        var predictedWrong = 0
        var total = 0

        // 20 sentences × 10 passes = 200 fast-typed sentence instances.
        repeat(10) {
            for (sentence in simSentences) {
                var prefix = ""
                for (ch in sentence) {
                    val intended = if (ch == ' ') spaceRect else rectByChar[ch]
                    if (intended == null) {
                        prefix = ""
                        continue
                    }
                    val noiseX = (random.nextGaussian() * noiseSigmaScale * intended.width).toFloat()
                    val noiseY = (random.nextGaussian() * noiseSigmaScale * intended.height).toFloat()
                    val x = intended.centerX + biasX * intended.width + noiseX
                    val y = intended.centerY + biasY * intended.height + noiseY

                    val visual = KeyGridGeometry.hitTest(rects, x, y)
                    if (visual != intended.flatIndex) baselineWrong++

                    val priors = if (ch == ' ') null else provider.nextLetterPriors(prefix)
                    val resolved = TouchPredictionEngine.resolve(
                        x = x, y = y,
                        rects = rects,
                        letters = letters,
                        visualIndex = visual,
                        priors = priors,
                        calibration = calibration,
                        enabled = true
                    )
                    if (resolved != intended.flatIndex) predictedWrong++
                    total++
                    prefix = if (ch == ' ') "" else prefix + ch
                }
            }
        }
        return SimResult(baselineWrong, predictedWrong, total)
    }

    @Test
    fun simulationReducesWrongKeysByAtLeast30Percent() {
        val result = runSimulation(noiseSigmaScale = 0.30, biasX = 0.05f, biasY = 0.12f)
        assertTrue("baseline should contain errors", result.baselineWrong > 0)
        assertTrue(
            "predicted wrong (${result.predictedWrong}) must be ≤ 70% of baseline (${result.baselineWrong})",
            result.predictedWrong <= (0.70 * result.baselineWrong).roundToInt()
        )
    }

    @Test
    fun simulationDeadCenterAccuracyUnchanged() {
        val result = runSimulation(noiseSigmaScale = 0.0, biasX = 0f, biasY = 0f)
        assertEquals(0, result.baselineWrong)
        assertEquals(0, result.predictedWrong)
        assertTrue(result.total > 0)
    }
}

private fun Random.nextGaussian(): Double {
    // Box–Muller; kotlin.random has no gaussian before 2.0 stdlib extras.
    var u = 0.0
    while (u == 0.0) u = nextDouble()
    return kotlin.math.sqrt(-2.0 * kotlin.math.ln(u)) * kotlin.math.cos(2.0 * Math.PI * nextDouble())
}
