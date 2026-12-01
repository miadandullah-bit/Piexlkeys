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
        autocorrectEnabled: Boolean = true
    ): List<String> = suggestWithAutocorrect(composing, userWords, autocorrectEnabled).suggestions

    /**
     * Returns up to 3 suggestions and an optional high-confidence autoCorrection.
     * Banglish / unknown words that aren't very close to an English word will NOT be
     * auto-corrected on Space; instead the exact typed word is preserved.
     */
    fun suggestWithAutocorrect(
        composing: String,
        userWords: List<String> = emptyList(),
        autocorrectEnabled: Boolean = true
    ): EnglishSuggestionResult {
        if (composing.isBlank()) return EnglishSuggestionResult(emptyList(), null)
        val lower = composing.lowercase()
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
