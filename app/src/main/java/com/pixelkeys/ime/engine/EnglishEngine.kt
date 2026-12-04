package com.pixelkeys.ime.engine

import kotlin.math.hypot
import kotlin.math.min

data class SwipePoint(val x: Float, val y: Float)

data class EnglishSuggestionResult(
    val suggestions: List<String>,
    val autoCorrection: String?
)

/**
 * Offline English prediction, confidence-gated autocorrect, and swipe-path decoder.
 */
object EnglishEngine {

    private val qwertyCoords: Map<Char, Pair<Float, Float>> = buildMap {
        val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val rowOffsets = listOf(0f, 0.5f, 1.5f)
        rows.forEachIndexed { rowIdx, row ->
            row.forEachIndexed { colIdx, c ->
                put(c, Pair((colIdx + rowOffsets[rowIdx]) / 10f, rowIdx / 3f))
            }
        }
    }

    private val baseDictionary: List<String> = listOf(
        "the", "be", "to", "of", "and", "a", "in", "that", "have", "i",
        "it", "for", "not", "on", "with", "he", "as", "you", "do", "at",
        "this", "but", "his", "by", "from", "they", "we", "say", "her", "she",
        "or", "an", "will", "my", "one", "all", "would", "there", "their", "what",
        "so", "up", "out", "if", "about", "who", "get", "which", "go", "me",
        "when", "make", "can", "like", "time", "no", "just", "him", "know", "take",
        "people", "into", "year", "your", "good", "some", "could", "them", "see", "other",
        "than", "then", "now", "look", "only", "come", "its", "over", "think", "also",
        "back", "after", "use", "two", "how", "our", "work", "first", "well", "way",
        "even", "new", "want", "because", "any", "these", "give", "day", "most", "us",
        "hello", "hey", "hi", "thanks", "thank", "please", "sorry", "yes", "okay", "ok",
        "great", "awesome", "nice", "cool", "love", "happy", "today", "tomorrow", "night",
        "morning", "evening", "friend", "family", "home", "phone", "keyboard", "pixel", "keys", "android",
        "kotlin", "compose", "theme", "dark", "light", "minimal", "hardware", "typing", "swipe", "voice",
        "translate", "bangla", "english", "message", "send", "call", "later", "soon", "right", "left",
        "where", "why", "here", "always", "never", "maybe", "really", "very", "much", "more",
        "need", "help", "done", "ready", "start", "stop", "open", "close", "save", "delete",
        "copy", "paste", "clipboard", "emoji", "sound", "haptic", "fast", "clean", "design", "studio",
        "world", "life", "music", "photo", "video", "game", "play", "read", "write", "code",
        "build", "test", "app", "screen", "button", "space", "cursor", "trackpad", "word", "text",
        "because", "between", "change", "check", "could", "doing", "every", "feel", "find", "going",
        "group", "house", "important", "keep", "kind", "large", "last", "learn", "little", "long",
        "made", "many", "mean", "might", "move", "name", "next", "number", "often", "part",
        "place", "point", "problem", "put", "question", "quick", "run", "same", "school", "seem",
        "should", "show", "small", "something", "still", "story", "study", "such", "system", "tell",
        "things", "thought", "through", "together", "try", "turn", "under", "until", "using", "water",
        "while", "without", "words", "years", "young"
    )

    private val baseDictionaryDistinct: List<String> = baseDictionary.distinct()

    private class WordIndex(words: List<String>) {
        val allWords: List<String> = words
        val wordSet: HashSet<String> = words.toHashSet()
        val lowercaseSet: HashSet<String> = HashSet<String>(words.size * 2).apply {
            for (w in words) add(w.lowercase())
        }
        val maxWordLength: Int = words.maxOfOrNull { it.length } ?: 0

        // Pre-sorted by (length, lexicographical) per first character for zero-sort prefix lookup
        val byFirstCharSorted: Map<Char, List<String>> = words
            .filter { it.isNotEmpty() }
            .groupBy { it[0] }
            .mapValues { (_, list) ->
                list.sortedWith(compareBy<String> { it.length }.thenBy { it })
            }

        // Preserves allWords order within each length bucket for deterministic fuzzy ranking
        val byLength: Array<List<String>> = Array<List<String>>(maxWordLength + 1) { emptyList() }.also { arr ->
            val buckets = Array(maxWordLength + 1) { mutableListOf<String>() }
            for (w in words) {
                buckets[w.length].add(w)
            }
            for (len in 0..maxWordLength) {
                if (buckets[len].isNotEmpty()) {
                    arr[len] = buckets[len]
                }
            }
        }
    }

    private val baseIndex: WordIndex by lazy(LazyThreadSafetyMode.PUBLICATION) {
        WordIndex(baseDictionaryDistinct)
    }

    @Volatile
    private var cachedUserWords: List<String> = emptyList()

    @Volatile
    private var cachedUserIndex: WordIndex? = null

    /**
     * Step 1: the real frequency-ranked dictionary, loaded from assets off the
     * main thread during IME warm-up. While null (briefly at startup, and in
     * unit tests) the bootstrap list above keeps suggestions working exactly
     * as before.
     */
    @Volatile
    private var dictionary: DictionaryProvider? = null

    /**
     * Installs the real dictionary. Any bootstrap-list words missing from it
     * (app-specific terms like "pixel", "bangla", "kotlin") are appended at
     * the lowest frequency rank so no previously suggestible word is lost.
     */
    fun installDictionary(provider: DictionaryProvider) {
        val extra = baseDictionaryDistinct.filter { !provider.contains(it) }
        dictionary = if (extra.isEmpty()) {
            provider
        } else {
            DictionaryProvider.fromWords(provider.words + extra)
        }
    }

    /** Removes the installed dictionary (tests only; production never calls this). */
    fun uninstallDictionary() {
        dictionary = null
    }

    /**
     * Step 3: true when [word] is a known English word — in the installed
     * real dictionary when present, or in the bootstrap list. Personal
     * learning uses this to tell dictionary words from brand-new words.
     */
    fun isKnownWord(word: String): Boolean {
        val lower = word.lowercase()
        if (lower.isEmpty()) return false
        val provider = dictionary
        if (provider != null && provider.contains(lower)) return true
        return lower in baseIndex.wordSet || lower in baseIndex.lowercaseSet
    }

    /** Word count of the installed dictionary, 0 when on the bootstrap list. */
    fun installedDictionarySize(): Int = dictionary?.size ?: 0

    /** Bootstrap dictionary as a provider, for priors before the real one loads. */
    private val baseProvider: DictionaryProvider by lazy(LazyThreadSafetyMode.PUBLICATION) {
        DictionaryProvider.fromWords(baseDictionaryDistinct)
    }

    /**
     * Step 4: next-letter priors for touch prediction, from the installed
     * dictionary (or the bootstrap list before it loads). See
     * [DictionaryProvider.nextLetterPriors].
     */
    fun nextLetterPriors(prefix: String): Map<Char, Float> =
        (dictionary ?: baseProvider).nextLetterPriors(prefix)

    private val dpBufferThreadLocal = object : ThreadLocal<IntArray>() {
        override fun initialValue(): IntArray = IntArray(64)
    }

    /** Pre-builds the dictionary index off the main thread during IME startup. */
    fun warmUp() {
        baseIndex
        qwertyCoords
    }

    private fun getWordIndex(userWords: List<String>): WordIndex {
        if (userWords.isEmpty()) return baseIndex
        val existing = cachedUserIndex
        if (existing != null && cachedUserWords == userWords) {
            return existing
        }
        val merged = (userWords + baseDictionaryDistinct).distinct()
        val built = WordIndex(merged)
        synchronized(this) {
            cachedUserWords = userWords.toList()
            cachedUserIndex = built
        }
        return built
    }

    fun suggest(
        composing: String,
        userWords: List<String> = emptyList(),
        autocorrectEnabled: Boolean = true,
        userWordFrequencies: Map<String, Int> = emptyMap(),
        suppressedCorrections: Set<String> = emptySet()
    ): List<String> = suggestWithAutocorrect(
        composing, userWords, autocorrectEnabled, userWordFrequencies, suppressedCorrections
    ).suggestions

    /**
     * Returns up to 3 suggestions and an optional high-confidence autoCorrection.
     * Banglish / unknown words that aren't very close to an English word will NOT be
     * auto-corrected on Space; instead the exact typed word is preserved.
     *
     * Step 3 inputs (only used by the installed-dictionary path):
     * [userWordFrequencies] maps lowercase learned words to their commit
     * counts and adds a log(frequency) bonus to prefix ranking;
     * [suppressedCorrections] holds lowercase words the user has un-corrected
     * before, which are never autocorrected again.
     */
    fun suggestWithAutocorrect(
        composing: String,
        userWords: List<String> = emptyList(),
        autocorrectEnabled: Boolean = true,
        userWordFrequencies: Map<String, Int> = emptyMap(),
        suppressedCorrections: Set<String> = emptySet()
    ): EnglishSuggestionResult {
        if (composing.isBlank()) return EnglishSuggestionResult(emptyList(), null)
        val lower = composing.lowercase()
        val provider = dictionary
        if (provider != null) {
            return suggestWithProvider(
                composing, lower, userWords, autocorrectEnabled, provider,
                userWordFrequencies, suppressedCorrections
            )
        }
        val index = getWordIndex(userWords)
        val isExactKnown = lower in index.wordSet || lower in index.lowercaseSet

        val prefixCandidates = index.byFirstCharSorted[lower[0]].orEmpty()
        val prefixMatches = ArrayList<String>(3)
        for (word in prefixCandidates) {
            if (word.startsWith(lower)) {
                prefixMatches.add(word)
                if (prefixMatches.size == 3) break
            }
        }

        if (isExactKnown) {
            return EnglishSuggestionResult(
                suggestions = if (prefixMatches.isEmpty()) listOf(composing) else prefixMatches,
                autoCorrection = null
            )
        }

        // When >= 2 prefix matches exist and composing isn't exact known,
        // [composing] + prefixMatches already fills all 3 suggestion chips and autocorrect cannot trigger.
        if (prefixMatches.size >= 2) {
            return EnglishSuggestionResult(
                suggestions = listOf(composing, prefixMatches[0], prefixMatches[1]),
                autoCorrection = null
            )
        }

        // Scan only length buckets within edit distance 2 in strictly increasing length order.
        // Preserves exact (editDistance, length, dictionaryOrder) ranking without sorting or Pair allocs.
        val minLen = (lower.length - 2).coerceAtLeast(1)
        val maxLen = (lower.length + 2).coerceAtMost(index.maxWordLength)
        val dist1 = ArrayList<String>(3)
        val dist2 = ArrayList<String>(3)

        for (len in minLen..maxLen) {
            val bucket = index.byLength[len]
            if (bucket.isEmpty()) continue
            for (word in bucket) {
                if (word in prefixMatches) continue
                val d = editDistance(lower, word)
                if (d == 1) {
                    dist1.add(word)
                    if (prefixMatches.isNotEmpty() || dist1.size >= 3) break
                } else if (d == 2 && dist2.size < 3) {
                    dist2.add(word)
                }
            }
            if ((prefixMatches.isNotEmpty() && dist1.isNotEmpty()) || dist1.size >= 3) {
                break
            }
        }

        val bestFuzzyWord: String?
        val bestFuzzyDist: Int
        if (dist1.isNotEmpty()) {
            bestFuzzyWord = dist1[0]
            bestFuzzyDist = 1
        } else if (dist2.isNotEmpty()) {
            bestFuzzyWord = dist2[0]
            bestFuzzyDist = 2
        } else {
            bestFuzzyWord = null
            bestFuzzyDist = Int.MAX_VALUE
        }

        val shouldAutocorrect = autocorrectEnabled &&
            prefixMatches.isEmpty() &&
            bestFuzzyWord != null &&
            (bestFuzzyDist == 1 ||
                (bestFuzzyDist == 2 && lower.length >= 6 && bestFuzzyWord.firstOrNull() == lower.firstOrNull()))

        val chipCandidates = ArrayList<String>(3)
        fun addUnique(w: String) {
            if (chipCandidates.size < 3 && w !in chipCandidates) {
                chipCandidates.add(w)
            }
        }

        if (!shouldAutocorrect) {
            addUnique(composing)
        }
        for (w in prefixMatches) addUnique(w)
        for (w in dist1) addUnique(w)
        for (w in dist2) addUnique(w)

        return EnglishSuggestionResult(
            suggestions = chipCandidates,
            autoCorrection = if (shouldAutocorrect) bestFuzzyWord else null
        )
    }

    private class FuzzyCandidate(val word: String, val distance: Int, val rank: Int)

    private const val MAX_FUZZY_WORD_LENGTH = 40
    private const val MAX_FUZZY_EVALUATIONS = 600

    /** Short words (<= 3 chars) autocorrect via transposition only to a top-100 word. */
    private const val SHORT_TRANSPOSITION_MAX_RANK = 100

    /**
     * Step 1 suggestion path, used once the real dictionary is installed.
     *
     * Ranking: personal words first, then prefix matches in dictionary
     * frequency order, then fuzzy candidates by frequency rank and finally
     * edit distance. Autocorrect stays conservative (Banglish-safe): it only
     * fires when there is no prefix match, for a distance-1 candidate
     * (distance-2 only for words of length >= 6 sharing the first letter), or
     * for a known contraction (distance-0). Very short words only autocorrect
     * via an adjacent transposition to a top-100 word, so Banglish words like
     * "ami" are never rewritten to "am" / "aim".
     */
    private fun suggestWithProvider(
        composing: String,
        lower: String,
        userWords: List<String>,
        autocorrectEnabled: Boolean,
        provider: DictionaryProvider,
        userWordFrequencies: Map<String, Int> = emptyMap(),
        suppressedCorrections: Set<String> = emptySet()
    ): EnglishSuggestionResult {
        // Step 3: a word the user once un-corrected is never autocorrected again.
        val correctionSuppressed = lower in suppressedCorrections

        // Contractions count as distance-0 corrections.
        val contraction = provider.correctionFor(lower)
        if (contraction != null) {
            return EnglishSuggestionResult(
                suggestions = listOf(contraction),
                autoCorrection = if (autocorrectEnabled && !correctionSuppressed) contraction else null
            )
        }

        val userLower = HashSet<String>(userWords.size * 2)
        for (w in userWords) userLower.add(w.lowercase())

        val isExactKnown = provider.contains(lower) || lower in userLower

        // Prefix matches: with Step 3 frequencies, personal and dictionary
        // candidates merge under one score (log-frequency bonus on top of
        // the dictionary frequency score); without them, the Step 1 order
        // stands — personal words first, then dictionary frequency order.
        val prefixMatches = if (userWordFrequencies.isEmpty()) {
            val list = ArrayList<String>(3)
            fun addPrefix(word: String) {
                if (list.size < 3 && word !in list) list.add(word)
            }
            for (w in userWords) {
                if (w.isNotEmpty() && w.lowercase().startsWith(lower)) addPrefix(w)
            }
            for (w in provider.prefixMatches(lower, 3)) addPrefix(w)
            list
        } else {
            scoredPrefixMatches(lower, userWords, userWordFrequencies, provider)
        }

        if (isExactKnown) {
            return EnglishSuggestionResult(
                suggestions = if (prefixMatches.isEmpty()) listOf(composing) else prefixMatches,
                autoCorrection = null
            )
        }

        // With 3 prefix matches the chips are pure frequency-ranked predictions.
        if (prefixMatches.size >= 3) {
            return EnglishSuggestionResult(suggestions = prefixMatches, autoCorrection = null)
        }

        // Fuzzy scan: length buckets within +-2, but only candidates sharing
        // the first letter or within length +-1 get a distance computation,
        // and the number of evaluations is capped. The full word list is
        // never copied on the keystroke path; the index was built at load.
        val candidates = ArrayList<FuzzyCandidate>()
        if (lower.length <= MAX_FUZZY_WORD_LENGTH) {
            var evaluated = 0
            val minLen = (lower.length - 2).coerceAtLeast(1)
            val maxLen = (lower.length + 2).coerceAtMost(provider.maxWordLength)
            scan@ for (len in minLen..maxLen) {
                for (word in provider.lengthBucket(len)) {
                    if (word in prefixMatches) continue
                    if (word[0] != lower[0] && kotlin.math.abs(word.length - lower.length) > 1) continue
                    if (++evaluated > MAX_FUZZY_EVALUATIONS) break@scan
                    val d = damerauDistance(lower, word)
                    if (d in 1..2) {
                        candidates.add(FuzzyCandidate(word, d, provider.rankOf(word)))
                    }
                }
            }
        }

        val best = candidates.minWithOrNull(
            compareBy<FuzzyCandidate> { it.distance }.thenBy { it.rank }
        )

        val shouldAutocorrect = autocorrectEnabled &&
            !correctionSuppressed &&
            prefixMatches.isEmpty() &&
            best != null &&
            when (best.distance) {
                1 -> lower.length >= 4 ||
                    (isAdjacentTransposition(lower, best.word) && best.rank < SHORT_TRANSPOSITION_MAX_RANK)
                2 -> lower.length >= 6 && best.word.firstOrNull() == lower.firstOrNull()
                else -> false
            }

        val chipCandidates = ArrayList<String>(3)
        fun addUnique(w: String) {
            if (chipCandidates.size < 3 && w !in chipCandidates) chipCandidates.add(w)
        }
        if (!shouldAutocorrect) addUnique(composing)
        for (w in prefixMatches) addUnique(w)
        if (shouldAutocorrect && best != null) addUnique(best.word)
        for (c in candidates.sortedWith(compareBy<FuzzyCandidate> { it.rank }.thenBy { it.distance })) {
            addUnique(c.word)
        }

        return EnglishSuggestionResult(
            suggestions = chipCandidates,
            autoCorrection = if (shouldAutocorrect) best?.word else null
        )
    }

    /**
     * Step 3 prefix ranking: one merged candidate set scored by
     * score(word) = log(1 + personal frequency) + dictionary score, where
     * the dictionary score is 1 / (1 + frequency rank) — so a frequently
     * typed personal word beats a same-prefix dictionary word, a rarely
     * typed one only edges out low-rank dictionary words, and pure
     * dictionary words keep their Step 1 frequency order between
     * themselves. Dedupes by lowercase, preferring the personal display
     * form. Returns at most 3 chips, best first.
     */
    private fun scoredPrefixMatches(
        lower: String,
        userWords: List<String>,
        userWordFrequencies: Map<String, Int>,
        provider: DictionaryProvider
    ): List<String> {
        class Scored(val display: String, val score: Double, val rank: Int)

        val byLower = LinkedHashMap<String, Scored>()
        fun offer(display: String, personalFrequency: Int) {
            if (display.isEmpty()) return
            val key = display.lowercase()
            if (!key.startsWith(lower)) return
            val rank = provider.rankOf(key)
            val dictScore = if (rank == Int.MAX_VALUE) 0.0 else 1.0 / (1.0 + rank)
            val score = PersonalLearning.scoreBonus(personalFrequency) + dictScore
            val existing = byLower[key]
            if (existing == null || score > existing.score) {
                byLower[key] = Scored(display, score, rank)
            }
        }
        for (w in userWords) {
            offer(w, userWordFrequencies[w.lowercase()] ?: 0)
        }
        for (w in provider.prefixMatches(lower, 10)) {
            offer(w, userWordFrequencies[w.lowercase()] ?: 0)
        }
        return byLower.values
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.rank })
            .take(3)
            .map { it.display }
    }

    private class DamerauBuffers {
        var prevPrev = IntArray(64)
        var prev = IntArray(64)
        var cur = IntArray(64)
    }

    private val damerauBuffersThreadLocal = object : ThreadLocal<DamerauBuffers>() {
        override fun initialValue(): DamerauBuffers = DamerauBuffers()
    }

    /**
     * Optimal-string-alignment Damerau-Levenshtein distance: one adjacent
     * transposition ("teh" -> "the") costs a single edit.
     */
    private fun damerauDistance(a: String, b: String): Int {
        val buffers = damerauBuffersThreadLocal.get() ?: DamerauBuffers()
        val needed = b.length + 1
        if (buffers.cur.size < needed) {
            buffers.prevPrev = IntArray(needed)
            buffers.prev = IntArray(needed)
            buffers.cur = IntArray(needed)
        }
        var prevPrev = buffers.prevPrev
        var prev = buffers.prev
        var cur = buffers.cur
        for (j in 0..b.length) prev[j] = j
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = min(prev[j] + 1, min(cur[j - 1] + 1, prev[j - 1] + cost))
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = min(best, prevPrev[j - 2] + 1)
                }
                cur[j] = best
            }
            val tmp = prevPrev
            prevPrev = prev
            prev = cur
            cur = tmp
        }
        val result = prev[b.length]
        buffers.prevPrev = prevPrev
        buffers.prev = prev
        buffers.cur = cur
        return result
    }

    /** True when [b] is [a] with exactly one pair of adjacent letters swapped. */
    private fun isAdjacentTransposition(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var first = -1
        var second = -1
        for (i in a.indices) {
            if (a[i] != b[i]) {
                if (first < 0) {
                    first = i
                } else if (second < 0) {
                    second = i
                } else {
                    return false
                }
            }
        }
        return first >= 0 && second == first + 1 && a[first] == b[second] && a[second] == b[first]
    }

    fun decodeSwipe(
        points: List<SwipePoint>,
        userWords: List<String> = emptyList()
    ): List<String> {
        if (points.size < 3) return emptyList()
        val start = points.first()
        val end = points.last()

        val startChars = nearestKeys(start, 2)
        val endChars = nearestKeys(end, 2)

        val allWords = getWordIndex(userWords).allWords
        return allWords.asSequence()
            .filter { it.length >= 2 }
            .filter { word -> word.first() in startChars && word.last() in endChars }
            .map { word -> word to pathScore(word, points) }
            .sortedBy { it.second }
            .map { it.first }
            .take(3)
            .toList()
    }

    private fun nearestKeys(point: SwipePoint, count: Int): Set<Char> {
        return qwertyCoords.entries
            .sortedBy { (_, coord) -> hypot(coord.first - point.x, coord.second - point.y) }
            .take(count)
            .map { it.key }
            .toSet()
    }

    private fun pathScore(word: String, points: List<SwipePoint>): Float {
        var total = 0f
        var searchIdx = 0
        for (ch in word) {
            val target = qwertyCoords[ch] ?: continue
            var bestDist = Float.MAX_VALUE
            var bestIdx = searchIdx
            for (i in searchIdx until points.size) {
                val p = points[i]
                val d = hypot(target.first - p.x, target.second - p.y)
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = i
                }
            }
            total += bestDist
            searchIdx = bestIdx
        }
        return total / word.length.coerceAtLeast(1)
    }

    private fun editDistance(a: String, b: String): Int {
        val needed = b.length + 1
        var dp = dpBufferThreadLocal.get() ?: IntArray(64)
        if (dp.size < needed) {
            dp = IntArray(needed)
            dpBufferThreadLocal.set(dp)
        }
        for (j in 0..b.length) {
            dp[j] = j
        }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                dp[j] = if (a[i - 1] == b[j - 1]) {
                    prev
                } else {
                    1 + min(prev, min(dp[j], dp[j - 1]))
                }
                prev = temp
            }
        }
        return dp[b.length]
    }
}
