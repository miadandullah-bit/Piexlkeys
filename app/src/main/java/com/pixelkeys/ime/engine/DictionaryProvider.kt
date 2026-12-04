package com.pixelkeys.ime.engine

import java.io.InputStream

/**
 * Step 1: real, frequency-ranked English dictionary.
 *
 * Wordlist source: FrequencyWords (hermitdave/FrequencyWords) `en_50k.txt`,
 * derived from the OpenSubtitles2018 English corpus
 * (http://opus.nlpl.eu/OpenSubtitles2018.php).
 * Licence: content CC BY-SA 4.0 (code MIT). See assets/english_words.txt —
 * the top 20,000 alphabetic entries, one word per line, in frequency order
 * (line number = frequency rank, most frequent first).
 *
 * The provider is deliberately Android-free: it is built from an [InputStream]
 * or an in-memory list of lines, so unit tests can feed a small dictionary
 * without touching app assets. The IME service loads the real asset off the
 * main thread during warm-up and installs the result into [EnglishEngine].
 *
 * Index memory target: < 6 MB for the 20k list (words + rank map + buckets
 * share the same String instances; no per-word wrapper objects).
 */
class DictionaryProvider private constructor(
    /** All words in frequency order; index in this list is the frequency rank. */
    val words: List<String>
) {

    val size: Int get() = words.size

    private val rankByWord: Map<String, Int> = HashMap<String, Int>(words.size * 2).apply {
        words.forEachIndexed { index, word -> put(word, index) }
    }

    private val wordSet: Set<String> = rankByWord.keys

    /** Words grouped by first letter, frequency order preserved. */
    private val byFirstChar: Map<Char, List<String>> = words
        .filter { it.isNotEmpty() }
        .groupBy { it[0] }

    /** Words grouped by their first two letters, frequency order preserved. */
    private val byFirstTwo: Map<String, List<String>> = words
        .filter { it.length >= 2 }
        .groupBy { it.substring(0, 2) }

    val maxWordLength: Int = words.maxOfOrNull { it.length } ?: 0

    /** Length buckets in frequency order (index = word length). */
    private val byLength: Array<List<String>> = Array<List<String>>(maxWordLength + 1) { emptyList() }.also { arr ->
        val buckets = Array(maxWordLength + 1) { mutableListOf<String>() }
        for (w in words) buckets[w.length].add(w)
        for (len in 0..maxWordLength) {
            if (buckets[len].isNotEmpty()) arr[len] = buckets[len]
        }
    }

    fun contains(word: String): Boolean = word in wordSet

    /** Frequency rank (0 = most frequent), or [Int.MAX_VALUE] when unknown. */
    fun rankOf(word: String): Int = rankByWord[word] ?: Int.MAX_VALUE

    fun lengthBucket(length: Int): List<String> =
        if (length in 0..maxWordLength) byLength[length] else emptyList()

    /**
     * Prefix matches in frequency order, at most [limit]. Uses the two-letter
     * bucket so the scan stays small; never allocates a filtered copy of the
     * whole list.
     */
    fun prefixMatches(prefix: String, limit: Int): List<String> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        val bucket = if (prefix.length >= 2) {
            byFirstTwo[prefix.substring(0, 2)].orEmpty()
        } else {
            byFirstChar[prefix[0]].orEmpty()
        }
        val out = ArrayList<String>(limit)
        for (word in bucket) {
            if (word.startsWith(prefix)) {
                out.add(word)
                if (out.size == limit) break
            }
        }
        return out
    }

    /**
     * Step 4: next-letter priors for touch prediction — for each letter,
     * the total frequency weight of dictionary words that continue
     * [prefix] with that letter (weight = 1/(rank + 20), so common words
     * dominate), max-normalised so the most likely letter is 1.0. Letters
     * no word continues with are absent from the map (the caller applies
     * its own floor). An empty prefix yields the first-letter
     * distribution. One pass over the bucket for the prefix's first two
     * letters (or the whole list for an empty prefix); called at most
     * once per touch-down and cached by the controller per prefix.
     */
    fun nextLetterPriors(prefix: String): Map<Char, Float> {
        val p = prefix.lowercase()
        val bucket: List<String> = when {
            p.length >= 2 -> byFirstTwo[p.substring(0, 2)].orEmpty()
            p.length == 1 -> byFirstChar[p[0]].orEmpty()
            else -> words
        }
        val weights = HashMap<Char, Double>()
        for (word in bucket) {
            if (word.length <= p.length || !word.startsWith(p)) continue
            val rank = rankByWord[word] ?: continue
            val letter = word[p.length]
            weights[letter] = (weights[letter] ?: 0.0) + 1.0 / (rank + 20.0)
        }
        if (weights.isEmpty()) return emptyMap()
        val max = weights.values.max()
        if (max <= 0.0) return emptyMap()
        val out = HashMap<Char, Float>(weights.size)
        for ((letter, w) in weights) out[letter] = (w / max).toFloat()
        return out
    }

    /** Distance-0 contraction correction ("dont" -> "don't"), or null. */
    fun correctionFor(word: String): String? = CONTRACTIONS[word]

    companion object {

        const val ASSET_FILE_NAME = "english_words.txt"

        /**
         * Unambiguous contraction corrections (~85 entries). Forms that are
         * also real standalone words are deliberately EXCLUDED so they are
         * never "corrected" away: its (possessive), were, well, hell, shed,
         * ill, id, lets, wed, shell.
         */
        val CONTRACTIONS: Map<String, String> = mapOf(
            "dont" to "don't",
            "cant" to "can't",
            "wont" to "won't",
            "didnt" to "didn't",
            "doesnt" to "doesn't",
            "isnt" to "isn't",
            "arent" to "aren't",
            "wasnt" to "wasn't",
            "werent" to "weren't",
            "havent" to "haven't",
            "hasnt" to "hasn't",
            "hadnt" to "hadn't",
            "couldnt" to "couldn't",
            "wouldnt" to "wouldn't",
            "shouldnt" to "shouldn't",
            "mustnt" to "mustn't",
            "neednt" to "needn't",
            "darent" to "daren't",
            "oughtnt" to "oughtn't",
            "mightnt" to "mightn't",
            "shant" to "shan't",
            "aint" to "ain't",
            "im" to "I'm",
            "ive" to "I've",
            "youre" to "you're",
            "youve" to "you've",
            "youll" to "you'll",
            "youd" to "you'd",
            "theyre" to "they're",
            "theyve" to "they've",
            "theyll" to "they'll",
            "theyd" to "they'd",
            "weve" to "we've",
            "hes" to "he's",
            "shes" to "she's",
            "itll" to "it'll",
            "itd" to "it'd",
            "thats" to "that's",
            "thatll" to "that'll",
            "thatd" to "that'd",
            "whats" to "what's",
            "whatll" to "what'll",
            "whatd" to "what'd",
            "whatre" to "what're",
            "whatve" to "what've",
            "wheres" to "where's",
            "whered" to "where'd",
            "whereve" to "where've",
            "whens" to "when's",
            "whys" to "why's",
            "whyd" to "why'd",
            "hows" to "how's",
            "howd" to "how'd",
            "wholl" to "who'll",
            "whod" to "who'd",
            "whove" to "who've",
            "whos" to "who's",
            "theres" to "there's",
            "thered" to "there'd",
            "therell" to "there'll",
            "heres" to "here's",
            "herell" to "here'll",
            "couldve" to "could've",
            "wouldve" to "would've",
            "shouldve" to "should've",
            "mightve" to "might've",
            "mustve" to "must've",
            "yall" to "y'all",
            "oclock" to "o'clock",
            "maam" to "ma'am",
            "cmon" to "c'mon",
            "someones" to "someone's",
            "anyones" to "anyone's",
            "everyones" to "everyone's",
            "somethings" to "something's",
            "nothings" to "nothing's",
            "childrens" to "children's",
            "mens" to "men's",
            "womens" to "women's",
            "todays" to "today's",
            "tomorrows" to "tomorrow's",
            "yesterdays" to "yesterday's"
        )

        private val WORD_PATTERN = Regex("[a-z]+('[a-z]+)?")

        /**
         * Builds a provider from raw lines. Each line may be a bare word
         * ("the") or wordfreq format ("the 22761659") — only the first token
         * is used. Lines are taken in order, so the input must already be in
         * frequency order. Invalid tokens are skipped, duplicates removed
         * (first occurrence wins).
         */
        fun fromLines(lines: Iterable<String>): DictionaryProvider {
            val seen = HashSet<String>()
            val words = ArrayList<String>()
            for (line in lines) {
                val token = line.trim().split(WHITESPACE).firstOrNull()?.lowercase().orEmpty()
                if (token.isEmpty() || !WORD_PATTERN.matches(token)) continue
                if (seen.add(token)) words.add(token)
            }
            return DictionaryProvider(words)
        }

        /**
         * Builds a provider from an already-clean word list (lowercase, valid),
         * deduplicated with first occurrence winning. Used when merging word
         * sources at install time and by tests.
         */
        fun fromWords(words: List<String>): DictionaryProvider =
            DictionaryProvider(words.distinct())

        /** Builds a provider from a stream of lines (see [fromLines]). */
        fun fromStream(stream: InputStream): DictionaryProvider =
            stream.bufferedReader(Charsets.UTF_8).use { reader -> fromLines(reader.readLines()) }

        private val WHITESPACE = Regex("\\s+")
    }
}
