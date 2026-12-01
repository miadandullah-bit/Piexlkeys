package com.pixelkeys.ime.engine

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Step 3: personal learning — the two-session new-word rule, chip-tap
 * learning, batched persistence, the learning toggle, autocorrect
 * suppression, session bigrams, and the log(frequency) ranking bonus in
 * the Step 1 suggestion path.
 *
 * The tracker is pure JVM (its dictionary check is injected), and the
 * engine tests install a small in-memory DictionaryProvider, so no
 * Android assets or Room are needed.
 */
class PersonalLearningTest {

    private val en = "EN_US"

    @After
    fun tearDown() {
        EnglishEngine.uninstallDictionary()
        NextWordModel.uninstall()
        NextWordModel.personalProvider = null
    }

    private fun tracker(known: Set<String> = emptySet()): PersonalLearning =
        PersonalLearning(isKnownWord = { it in known })

    // ─── New-word rule ───────────────────────────────────────────────────────

    @Test
    fun newWordLearnedOnlyAfterCommitsInTwoSessions() {
        val learning = tracker()
        learning.beginSession()
        learning.recordCommit("xyzq", en)
        learning.recordCommit("xyzq", en)
        assertFalse("one session is not enough", learning.isLearned("xyzq", en))
        assertTrue(learning.topWords(en).isEmpty())
        assertEquals(0, learning.pendingCount())

        learning.beginSession()
        learning.recordCommit("xyzq", en)
        assertTrue(learning.isLearned("xyzq", en))
        assertEquals(3, learning.frequencyOf("xyzq", en))
        assertEquals(listOf("xyzq"), learning.topWords(en))
        assertEquals(1, learning.pendingCount())
    }

    @Test
    fun chipTapLearnsNewWordImmediately() {
        val learning = tracker()
        learning.beginSession()
        assertTrue(learning.recordChipSelection("qwix", en))
        assertTrue(learning.isLearned("qwix", en))
        assertEquals(1, learning.frequencyOf("qwix", en))
    }

    @Test
    fun chipTapOfKnownWordIsNotCountedAsTypedWord() {
        val learning = tracker(known = setOf("hello"))
        assertFalse(learning.recordChipSelection("hello", en))
        assertFalse(learning.isLearned("hello", en))
        assertEquals(0, learning.frequencyOf("hello", en))
    }

    // ─── Frequency + batched persistence ─────────────────────────────────────

    @Test
    fun knownWordCommitsAccumulateAndDrainAsOneBatchEntry() {
        val learning = tracker(known = setOf("hello"))
        repeat(3) { learning.recordCommit("hello", en) }
        assertEquals(3, learning.frequencyOf("hello", en))
        assertEquals(1, learning.pendingCount())

        val batch = learning.drainPending()
        assertEquals(1, batch.size)
        assertEquals("hello", batch[0].word)
        assertEquals(en, batch[0].language)
        assertEquals(3, batch[0].frequency)
        assertEquals(0, learning.pendingCount())
        assertTrue(learning.drainPending().isEmpty())
    }

    @Test
    fun loadPersistedSeedsFrequenciesAndTopWordsOrder() {
        val learning = tracker()
        learning.loadPersisted(
            en,
            listOf(
                PersonalLearning.LearnedWord("dhaka", en, 3, 200L),
                PersonalLearning.LearnedWord("bangla", en, 12, 100L)
            )
        )
        assertEquals(listOf("bangla", "dhaka"), learning.topWords(en))
        assertEquals(12, learning.frequencyOf("bangla", en))
        assertEquals(mapOf("bangla" to 12, "dhaka" to 3), learning.frequencyMap(en))
        assertTrue(
            "bangla clears the highlight threshold",
            learning.frequencyOf("bangla", en) >= PersonalLearning.FREQUENT_THRESHOLD
        )
    }

    // ─── Toggle + clear ──────────────────────────────────────────────────────

    @Test
    fun disabledLearningRecordsNothing() {
        val learning = tracker(known = setOf("hello"))
        learning.enabled = false
        assertFalse(learning.recordCommit("hello", en))
        assertFalse(learning.recordChipSelection("qwix", en))
        assertEquals(0, learning.frequencyOf("hello", en))
        assertEquals(0, learning.pendingCount())
        assertTrue(learning.topWords(en).isEmpty())
    }

    @Test
    fun clearForgetsWordsSuppressionsAndPendingWrites() {
        val learning = tracker(known = setOf("hello"))
        learning.recordCommit("hello", en, previousWord = "say")
        learning.recordSuppressedCorrection("recieve", en)
        learning.clear()
        assertTrue(learning.topWords(en).isEmpty())
        assertEquals(0, learning.frequencyOf("hello", en))
        assertEquals(0, learning.pendingCount())
        assertTrue(learning.suppressedCorrections(en).isEmpty())
        assertTrue(learning.personalNextWords("say", 3).isEmpty())
    }

    // ─── Session bigrams (Step 2 personal hook) ──────────────────────────────

    @Test
    fun sessionBigramsRankByCountAndFeedNextWordModel() {
        val learning = tracker(known = setOf("thank", "you", "so"))
        learning.recordCommit("you", en, previousWord = "thank")
        learning.recordCommit("you", en, previousWord = "thank")
        learning.recordCommit("so", en, previousWord = "thank")
        assertEquals(listOf("you", "so"), learning.personalNextWords("thank", 3))

        NextWordModel.installFromLines(listOf("thank\tfor,so"))
        NextWordModel.personalProvider = NextWordModel.PersonalNextWordProvider { word, limit ->
            learning.personalNextWords(word, limit)
        }
        // Personal pairs merge ahead of the built-in table, deduplicated.
        assertEquals(listOf("you", "so", "for"), NextWordModel.predict("thank", limit = 3))
    }

    // ─── Ranking integration (Step 1 path + Step 3 frequencies) ─────────────

    private fun installBaDictionary() {
        EnglishEngine.installDictionary(
            DictionaryProvider.fromWords(
                listOf(
                    "bake", "bald", "ball", "band", "bank", "bar", "base",
                    "basic", "bath", "battle", "bay", "be", "the", "of", "and"
                )
            )
        )
    }

    @Test
    fun frequentPersonalWordOutranksDictionaryWordForSamePrefix() {
        installBaDictionary()
        val result = EnglishEngine.suggestWithAutocorrect(
            composing = "ba",
            userWords = listOf("bazaar"),
            autocorrectEnabled = true,
            userWordFrequencies = mapOf("bazaar" to 8)
        )
        assertEquals("bazaar", result.suggestions.firstOrNull())
    }

    @Test
    fun rarelyTypedPersonalWordDoesNotBeatTopDictionaryWord() {
        installBaDictionary()
        val result = EnglishEngine.suggestWithAutocorrect(
            composing = "ba",
            userWords = listOf("bazaar"),
            autocorrectEnabled = true,
            userWordFrequencies = mapOf("bazaar" to 1)
        )
        // log(2) ≈ 0.69 < rank-0 dictionary score 1.0, but > rank-1's 0.5.
        assertEquals("bake", result.suggestions.firstOrNull())
        assertEquals("bazaar", result.suggestions.getOrNull(1))
    }

    @Test
    fun scoreBonusIsLogScaled() {
        assertEquals(0.0, PersonalLearning.scoreBonus(0), 0.0)
        assertTrue(PersonalLearning.scoreBonus(1) > 0.5)
        assertTrue(PersonalLearning.scoreBonus(PersonalLearning.FREQUENT_THRESHOLD) > 1.0)
    }

    // ─── Autocorrect suppression ─────────────────────────────────────────────

    @Test
    fun suppressedWordIsNeverAutocorrectedAgain() {
        EnglishEngine.installDictionary(
            DictionaryProvider.fromWords(
                listOf("the", "of", "and", "receive", "receipt", "deceive", "perceive")
            )
        )
        val learning = tracker()
        learning.recordSuppressedCorrection("recieve", en)
        assertTrue(learning.isSuppressed("recieve", en))

        val corrected = EnglishEngine.suggestWithAutocorrect(
            composing = "recieve",
            autocorrectEnabled = true
        )
        assertEquals("receive", corrected.autoCorrection)

        val suppressed = EnglishEngine.suggestWithAutocorrect(
            composing = "recieve",
            autocorrectEnabled = true,
            suppressedCorrections = learning.suppressedCorrections(en)
        )
        assertNull(suppressed.autoCorrection)
        assertEquals("recieve", suppressed.suggestions.firstOrNull())
    }
}
