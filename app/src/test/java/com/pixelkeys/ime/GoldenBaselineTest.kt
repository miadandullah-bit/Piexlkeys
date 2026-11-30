package com.pixelkeys.ime

import com.pixelkeys.ime.data.prefs.InputLanguage
import com.pixelkeys.ime.engine.AvroPhoneticEngine
import com.pixelkeys.ime.engine.EnglishEngine
import com.pixelkeys.ime.keyboard.KeyboardLayer
import com.pixelkeys.ime.keyboard.KeyboardLayouts
import com.pixelkeys.ime.keyboard.ShiftState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Step 0 Golden Baseline Tests.
 *
 * Captures exact current outputs on unmodified `main` for:
 *  - EnglishEngine.suggestWithAutocorrect (50 prefixes)
 *  - AvroPhoneticEngine.transliterate (100 Banglish inputs)
 *  - KeyboardLayouts.getRows (all InputLanguage x KeyboardLayer x ShiftState combos + toggle variants)
 */
class GoldenBaselineTest {

    private fun readGoldenLines(resourcePath: String): List<String> {
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream(resourcePath)) {
            "Missing golden resource: $resourcePath"
        }
        return stream.bufferedReader(Charsets.UTF_8).use { reader ->
            reader.readLines().filter { it.isNotBlank() }
        }
    }

    @Test
    fun englishSuggestionsMatchGoldenBaseline() {
        val lines = readGoldenLines("golden/english_suggestions_golden.txt")
        assertEquals("Expected 50 English golden cases", 50, lines.size)

        for (line in lines) {
            val parts = line.split('\t')
            assertEquals("Malformed English golden line: $line", 3, parts.size)
            val prefix = parts[0]
            val expectedSuggestions = if (parts[1].isEmpty()) emptyList() else parts[1].split(',')
            val expectedAuto = if (parts[2] == "<null>") null else parts[2]

            val actual = EnglishEngine.suggestWithAutocorrect(prefix, autocorrectEnabled = true)
            assertEquals("Suggestions mismatch for '$prefix'", expectedSuggestions, actual.suggestions)
            assertEquals("Autocorrect mismatch for '$prefix'", expectedAuto, actual.autoCorrection)
        }
    }

    @Test
    fun avroTransliterationMatchesGoldenBaseline() {
        val lines = readGoldenLines("golden/avro_transliterate_golden.txt")
        assertEquals("Expected 100 Avro golden cases", 100, lines.size)

        for (line in lines) {
            val parts = line.split('\t')
            assertEquals("Malformed Avro golden line: $line", 2, parts.size)
            val roman = parts[0]
            val expectedBangla = parts[1]

            val actual = AvroPhoneticEngine.transliterate(roman)
            assertEquals("Avro transliteration mismatch for '$roman'", expectedBangla, actual)
        }
    }

    @Test
    fun keyboardLayoutsMatchGoldenBaseline() {
        val lines = readGoldenLines("golden/keyboard_layouts_golden.txt")
        assertEquals("Expected 29 KeyboardLayouts golden cases", 29, lines.size)

        for (line in lines) {
            val parts = line.split('\t')
            assertEquals("Malformed layout golden line: $line", 6, parts.size)
            val language = InputLanguage.valueOf(parts[0])
            val layer = KeyboardLayer.valueOf(parts[1])
            val shift = ShiftState.valueOf(parts[2])
            val showNumberRow = parts[3].toBooleanStrict()
            val showEmojiKey = parts[4].toBooleanStrict()
            val expectedSerialized = parts[5]

            val rows = KeyboardLayouts.getRows(
                language = language,
                layer = layer,
                shiftState = shift,
                showNumberRow = showNumberRow,
                showEmojiKey = showEmojiKey
            )
            val actualSerialized = rows.joinToString(" || ") { row ->
                row.joinToString(" ") { it.label }
            }
            assertNotNull(actualSerialized)
            assertEquals(
                "Layout mismatch for $language/$layer/$shift/num=$showNumberRow/emoji=$showEmojiKey",
                expectedSerialized,
                actualSerialized
            )
        }
    }
}
