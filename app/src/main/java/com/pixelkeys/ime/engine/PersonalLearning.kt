package com.pixelkeys.ime.engine

import kotlin.math.ln

/**
 * Persistence bridge for [PersonalLearning]. Implemented by the IME service
 * on top of the Room `user_words` table; the tracker itself never touches
 * Android or Room so it stays unit-testable on the JVM.
 */
interface PersonalWordStore {
    /** Top learned words for [language], most frequent first. */
    suspend fun loadTopWords(language: String): List<PersonalLearning.LearnedWord>

    /** Batched upserts drained from the tracker (IO dispatcher, off the keystroke path). */
    suspend fun upsertAll(words: List<PersonalLearning.LearnedWord>)
}

/**
 * Step 3: on-device personal learning.
 *
 * Words the user commits with space/enter are counted per language. Known
 * words (dictionary words and already-learned words) gain frequency
 * immediately; brand-new words are only promoted to "learned" after being
 * committed in two different sessions, or immediately when the user picks
 * them from the suggestion bar — so a one-off typo never pollutes the
 * personal dictionary. Frequencies feed the Step 1 ranking through a
 * log(frequency) bonus (see [scoreBonus]) and drive the suggestion-bar
 * highlight at [FREQUENT_THRESHOLD].
 *
 * Personal bigrams are SESSION-ONLY: the `user_words` schema stores single
 * words only and this step deliberately avoids a Room migration, so word
 * pairs live in memory and are forgotten when the process dies. They are
 * exposed through [personalNextWords] for NextWordModel's Step 2 hook.
 *
 * Autocorrect suppressions: when autocorrect changes a word and the user
 * immediately deletes the correction and retypes the original, the original
 * is recorded here and the engine stops autocorrecting it.
 *
 * Everything is in-memory in this class; persistence happens only through
 * [drainPending] batches handed to a [PersonalWordStore]. When [enabled]
 * is false (Settings → Typing → Personal Learning off) nothing is recorded
 * at all. All public methods are synchronized; callers sit on the main
 * thread (commits) and the suggestion worker thread (ranking lookups).
 */
class PersonalLearning(
    private val isKnownWord: (String) -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    /** One learned word as persisted in the `user_words` table. */
    data class LearnedWord(
        val word: String,
        val language: String,
        val frequency: Int,
        val lastUsedAt: Long
    )

    private class Entry(
        var display: String,
        var frequency: Int,
        var lastUsedAt: Long
    )

    private class Candidate(
        var display: String,
        var totalCommits: Int,
        val sessions: MutableSet<Int> = HashSet()
    )

    private val lock = Any()

    /** Master switch from the learningEnabled pref; false = record nothing. */
    @Volatile
    var enabled: Boolean = true

    private var sessionId = 0

    // language -> lowercase word -> entry
    private val learned = HashMap<String, LinkedHashMap<String, Entry>>()

    // language -> lowercase word -> candidate (new word not yet promoted)
    private val candidates = HashMap<String, HashMap<String, Candidate>>()

    // (language, lowercase word) -> snapshot awaiting persistence
    private val pending = LinkedHashMap<Pair<String, String>, LearnedWord>()

    // language -> lowercase original words whose autocorrection is suppressed
    private val suppressed = HashMap<String, HashSet<String>>()

    // Session-only bigrams: normalized previous word -> normalized next word -> count
    private val sessionBigrams = LinkedHashMap<String, LinkedHashMap<String, Int>>()

    /** Starts a new input session (drives the two-session new-word rule). */
    fun beginSession() {
        synchronized(lock) { sessionId++ }
    }

    /** Seeds the tracker with words loaded from persistence at session start. */
    fun loadPersisted(language: String, words: List<LearnedWord>) {
        synchronized(lock) {
            val map = learned.getOrPut(language) { LinkedHashMap() }
            for (w in words) {
                val key = keyOf(w.word)
                if (key.isEmpty()) continue
                val existing = map[key]
                if (existing == null) {
                    map[key] = Entry(w.word, w.frequency, w.lastUsedAt)
                } else if (w.frequency > existing.frequency) {
                    existing.frequency = w.frequency
                    existing.lastUsedAt = w.lastUsedAt
                }
                candidates[language]?.remove(key)
            }
        }
    }

    /**
     * Records a word committed with space/enter as typed (never a machine
     * substitution). [previousWord] is the word committed before it, used
     * for session bigrams. Returns true when the tracker's ranking-relevant
     * state changed.
     */
    fun recordCommit(word: String, language: String, previousWord: String? = null): Boolean {
        if (!enabled) return false
        val display = word.trim()
        if (!isLearnable(display)) return false
        val key = keyOf(display)
        synchronized(lock) {
            recordBigramLocked(previousWord, display)
            val map = learned.getOrPut(language) { LinkedHashMap() }
            val existing = map[key]
            if (existing != null || isKnownWord(key)) {
                val entry = existing ?: Entry(display, 0, 0L).also { map[key] = it }
                entry.display = display
                entry.frequency += 1
                entry.lastUsedAt = clock()
                queuePendingLocked(language, key, entry)
                return true
            }
            // Brand-new word: candidate until seen in a second session.
            val candidate = candidates.getOrPut(language) { HashMap() }
                .getOrPut(key) { Candidate(display, 0) }
            candidate.display = display
            candidate.totalCommits += 1
            candidate.sessions.add(sessionId)
            if (candidate.sessions.size >= 2) {
                promoteLocked(language, key, candidate)
                return true
            }
            return false
        }
    }

    /**
     * Records a suggestion-bar tap. A NEW word tapped in the bar is learned
     * immediately (the user explicitly confirmed it); a known-word chip that
     * merely corrects the typed word does not bump frequency — that commit
     * was a correction, not the user's own word choice.
     */
    fun recordChipSelection(word: String, language: String): Boolean {
        if (!enabled) return false
        val display = word.trim()
        if (!isLearnable(display)) return false
        val key = keyOf(display)
        synchronized(lock) {
            val map = learned.getOrPut(language) { LinkedHashMap() }
            if (map.containsKey(key) || isKnownWord(key)) return false
            val candidate = candidates[language]?.remove(key)
            val entry = Entry(display, maxOf(1, candidate?.totalCommits ?: 0), clock())
            map[key] = entry
            queuePendingLocked(language, key, entry)
            return true
        }
    }

    /** Records that [original] must never be autocorrected again (per language). */
    fun recordSuppressedCorrection(original: String, language: String) {
        val key = keyOf(original.trim())
        if (key.isEmpty()) return
        synchronized(lock) {
            suppressed.getOrPut(language) { HashSet() }.add(key)
        }
    }

    /** Lowercase originals whose autocorrection is suppressed for [language]. */
    fun suppressedCorrections(language: String): Set<String> = synchronized(lock) {
        suppressed[language]?.toSet() ?: emptySet()
    }

    fun isSuppressed(word: String, language: String): Boolean = synchronized(lock) {
        suppressed[language]?.contains(keyOf(word)) == true
    }

    /** Learned frequency of [word] in [language], 0 when not learned. */
    fun frequencyOf(word: String, language: String): Int = synchronized(lock) {
        learned[language]?.get(keyOf(word))?.frequency ?: 0
    }

    fun isLearned(word: String, language: String): Boolean = synchronized(lock) {
        learned[language]?.containsKey(keyOf(word)) == true
    }

    /** Top learned words for [language]: frequency desc, then most recent. */
    fun topWords(language: String, limit: Int = 200): List<String> = synchronized(lock) {
        learned[language]?.values
            ?.sortedWith(compareByDescending<Entry> { it.frequency }.thenByDescending { it.lastUsedAt })
            ?.take(limit)
            ?.map { it.display }
            ?: emptyList()
    }

    /** Snapshot of lowercase word -> frequency for [language] (ranking input). */
    fun frequencyMap(language: String): Map<String, Int> = synchronized(lock) {
        learned[language]?.entries?.associate { (key, entry) -> key to entry.frequency } ?: emptyMap()
    }

    /**
     * Session-bigram predictions for NextWordModel's personalProvider hook:
     * words committed right after [word] in this session, most frequent
     * first. Both sides are normalized with NextWordModel's rules so the
     * keys match what predict() looks up.
     */
    fun personalNextWords(word: String, limit: Int): List<String> {
        if (limit <= 0) return emptyList()
        val key = NextWordModel.normalize(word)
        if (key.isEmpty()) return emptyList()
        return synchronized(lock) {
            sessionBigrams[key]?.entries
                ?.sortedByDescending { it.value }
                ?.take(limit)
                ?.map { it.key }
                ?: emptyList()
        }
    }

    /** Number of learned-word snapshots waiting to be persisted. */
    fun pendingCount(): Int = synchronized(lock) { pending.size }

    /** Drains the pending persistence batch (at most one entry per word). */
    fun drainPending(): List<LearnedWord> = synchronized(lock) {
        if (pending.isEmpty()) return emptyList()
        val out = pending.values.toList()
        pending.clear()
        out
    }

    /** Forgets everything in memory: learned words, candidates, suppressions, bigrams, pending writes. */
    fun clear() {
        synchronized(lock) {
            learned.clear()
            candidates.clear()
            pending.clear()
            suppressed.clear()
            sessionBigrams.clear()
        }
    }

    private fun promoteLocked(language: String, key: String, candidate: Candidate) {
        candidates[language]?.remove(key)
        val entry = Entry(candidate.display, candidate.totalCommits, clock())
        learned.getOrPut(language) { LinkedHashMap() }[key] = entry
        queuePendingLocked(language, key, entry)
    }

    private fun queuePendingLocked(language: String, key: String, entry: Entry) {
        pending[language to key] = LearnedWord(entry.display, language, entry.frequency, entry.lastUsedAt)
    }

    private fun recordBigramLocked(previousWord: String?, word: String) {
        val prev = previousWord?.let { NextWordModel.normalize(it) }.orEmpty()
        val next = NextWordModel.normalize(word)
        if (prev.isEmpty() || next.isEmpty() || prev == next) return
        val inner = sessionBigrams.getOrPut(prev) { LinkedHashMap() }
        inner[next] = (inner[next] ?: 0) + 1
    }

    private fun isLearnable(word: String): Boolean =
        word.isNotEmpty() && word.length <= MAX_WORD_LENGTH && word.any { it.isLetter() } &&
            word.none { it.isWhitespace() }

    private fun keyOf(word: String): String = word.lowercase()

    companion object {
        /** First-chip highlight threshold: personal words typed at least this often. */
        const val FREQUENT_THRESHOLD = 5

        /** Words longer than this are never learned (mirrors the engine's fuzzy cap). */
        const val MAX_WORD_LENGTH = 40

        /**
         * Ranking bonus for a learned word in the Step 1 suggestion path:
         * log(frequency). A word typed 5+ times (ln 6 ≈ 1.79) outweighs any
         * pure dictionary-frequency score (max 1.0 at rank 0), so a frequent
         * personal word wins its prefix; a once-typed word (ln 2 ≈ 0.69)
         * only edges out mid-rank dictionary words.
         */
        fun scoreBonus(frequency: Int): Double = if (frequency <= 0) 0.0 else ln(1.0 + frequency)
    }
}
