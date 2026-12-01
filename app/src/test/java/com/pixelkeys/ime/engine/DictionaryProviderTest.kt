package com.pixelkeys.ime.engine

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Step 1: DictionaryProvider parsing/index behaviour and the frequency-ranked
 * suggestion path it enables in EnglishEngine.
 *
 * The provider is fed a small in-memory frequency-ordered list (most frequent
 * first), so no Android assets are needed. "aim"/"am" are deliberately placed
 * past rank 100: short-word transposition autocorrect only fires for top-100
 * words, which is what keeps Banglish "ami" safe.
 */
class DictionaryProviderTest {

    private val testWords = listOf(
        "the", "of", "and", "a", "to", "in", "is", "you", "that", "it",
        "he", "was", "for", "on", "are", "as", "with", "his", "if", "i",
        "at", "be", "this", "have", "from", "or", "one", "had", "by", "but",
        "not", "what", "all", "we", "when", "your", "can", "said", "there", "they",
        "an", "each", "which", "she", "do", "how", "their", "use", "will", "up",
        "other", "about", "out", "many", "then", "them", "these", "so", "some", "her",
        "would", "make", "like", "him", "into", "time", "has", "look", "two", "more",
        "write", "go", "see", "number", "no", "way", "could", "people", "my", "than",
        "first", "been", "call", "who", "now", "find", "long", "down", "day", "did",
        "get", "come", "made", "may", "part", "hello", "help", "world", "think", "thing",
        "three", "those", "through", "thanks", "keyboard", "key", "keys", "ten", "aim", "am",
        "don't"
    )

    private lateinit var provider: DictionaryProvider

    @Before
    fun setUp() {
        provider = DictionaryProvider.fromWords(testWords)
        EnglishEngine.installDictionary(provider)
    }

    @After
    fun tearDown() {
        EnglishEngine.uninstallDictionary()
    }

    // ─── DictionaryProvider itself ────────────────────────────────────────────

    @Test
    fun providerParsesWordfreqLinesAndDeduplicates() {
        val parsed = DictionaryProvider.fromLines(
            listOf(
                "the 22761659",
                "of 12014552",
                "the 999",
                "hello-world 12",
                "  ",
                "keys"
            )
        )
        assertEquals(listOf("the", "of", "keys"), parsed.words)
        assertEquals(0, parsed.rankOf("the"))
        assertEquals(1, parsed.rankOf("of"))
        assertTrue(parsed.contains("keys"))
    }

    @Test
    fun providerParsesStream() {
        val parsed = DictionaryProvider.fromStream(
            ByteArrayInputStream("alpha 10\nbeta 5\nalpha 3\n".toByteArray(Charsets.UTF_8))
        )
        assertEquals(listOf("alpha", "beta"), parsed.words)
    }

    @Test
    fun providerPrefixMatchesFollowFrequencyOrder() {
        val matches = provider.prefixMatches("th", 3)
        assertEquals(listOf("the", "that", "this"), matches)
    }

    @Test
    fun providerContractionsExcludeAmbiguousRealWords() {
        assertEquals("don't", provider.correctionFor("dont"))
        assertEquals("can't", provider.correctionFor("cant"))
        assertEquals("I'm", provider.correctionFor("im"))
        // Real standalone words must never be "corrected" away.
        assertNull(provider.correctionFor("its"))
        assertNull(provider.correctionFor("were"))
        assertNull(provider.correctionFor("well"))
        assertTrue(DictionaryProvider.CONTRACTIONS.size >= 80)
    }

    // ─── EnglishEngine provider path ──────────────────────────────────────────

    @Test
    fun thSuggestionsAreFrequencyRanked() {
        val result = EnglishEngine.suggestWithAutocorrect("th", autocorrectEnabled = true)
        assertEquals("the", result.suggestions.first())
        assertEquals(setOf("the", "this", "that"), result.suggestions.toSet())
        assertTrue(
            "that outranks this in the frequency list",
            result.suggestions.indexOf("that") < result.suggestions.indexOf("this")
        )
        assertNull(result.autoCorrection)
    }

    @Test
    fun tehAutocorrectsToTheViaTransposition() {
        val result = EnglishEngine.suggestWithAutocorrect("teh", autocorrectEnabled = true)
        assertEquals("the", result.autoCorrection)
    }

    @Test
    fun banglishAmiIsNotAutocorrected() {
        val result = EnglishEngine.suggestWithAutocorrect("ami", autocorrectEnabled = true)
        assertNull(result.autoCorrection)
        assertTrue(result.suggestions.contains("ami"))
    }

    @Test
    fun dontContractsToDont() {
        val result = EnglishEngine.suggestWithAutocorrect("dont", autocorrectEnabled = true)
        assertEquals("don't", result.autoCorrection)
        assertEquals("don't", result.suggestions.first())

        val disabled = EnglishEngine.suggestWithAutocorrect("dont", autocorrectEnabled = false)
        assertNull(disabled.autoCorrection)
        assertEquals("don't", disabled.suggestions.first())
    }

    @Test
    fun heloAutocorrectsToClosestFrequentWord() {
        val result = EnglishEngine.suggestWithAutocorrect("helo", autocorrectEnabled = true)
        assertEquals("hello", result.autoCorrection)
    }

    @Test
    fun installDictionaryKeepsBootstrapWordsReachable() {
        // "pixel" is not in the test dictionary; installDictionary appends
        // bootstrap-list words so nothing previously suggestible is lost.
        assertTrue(EnglishEngine.installedDictionarySize() > provider.size)
        val result = EnglishEngine.suggestWithAutocorrect("pix", autocorrectEnabled = true)
        assertTrue(result.suggestions.contains("pixel"))
    }
}
