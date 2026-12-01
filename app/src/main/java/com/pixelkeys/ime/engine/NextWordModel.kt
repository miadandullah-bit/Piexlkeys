package com.pixelkeys.ime.engine

import java.io.InputStream

/**
 * Step 2: next-word prediction (bigram model).
 *
 * After a word is committed with a space, the suggestion bar shows likely
 * NEXT words instead of going empty — like Gboard. Prediction is a single
 * map lookup: no scanning on the keystroke path.
 *
 * Data: assets/english_bigrams.txt — "word<TAB>next1,next2,..." lines,
 * derived from Peter Norvig's published bigram counts (Google Books
 * corpus), filtered to the Step 1 dictionary vocabulary, top 5 next words
 * per head word, with a small hand-built common-phrase override set merged
 * in. See assets/english_bigrams_NOTICE.txt for source/licence details.
 * The IME service installs the asset off the main thread during warm-up;
 * until then (and in unit tests) a small hand-built [CORE] table serves,
 * mirroring EnglishEngine's bootstrap-dictionary pattern.
 *
 * Personal bigrams (Step 3 learning) are NOT part of this step. The
 * [personalProvider] hook is the merge point: when Step 3 lands it can
 * install a provider whose predictions are merged ahead of the built-in
 * table. It defaults to null (no personal predictions).
 *
 * This class is deliberately Android-free so unit tests can feed an
 * in-memory table without touching app assets.
 */
object NextWordModel {

    const val ASSET_FILE_NAME = "english_bigrams.txt"

    /** Maximum next words stored per head word in the asset. */
    const val MAX_NEXT_WORDS = 5

    /**
     * Step 3 merge point: personal (learned) next-word predictions.
     * Implementations receive the normalized word and a limit, and return
     * personal predictions in priority order.
     */
    fun interface PersonalNextWordProvider {
        fun nextWords(word: String, limit: Int): List<String>
    }

    /** Personal bigram source; null until Step 3 installs one. */
    @Volatile
    var personalProvider: PersonalNextWordProvider? = null

    @Volatile
    private var installed: Map<String, List<String>>? = null

    fun install(table: Map<String, List<String>>) {
        installed = table
    }

    fun installFromLines(lines: Iterable<String>) {
        installed = parseLines(lines)
    }

    fun installFromStream(stream: InputStream) {
        stream.bufferedReader(Charsets.UTF_8).use { reader ->
            installed = parseLines(reader.readLines())
        }
    }

    /** Removes the installed table (tests only; production never calls this). */
    fun uninstall() {
        installed = null
    }

    /** Head-word count of the installed table, 0 when on the core table. */
    fun installedHeadCount(): Int = installed?.size ?: 0

    /**
     * Predicts up to [limit] next words for [word] (the last committed
     * word). Personal predictions (Step 3 hook) come first, then the
     * installed bigram table, then the hand-built [CORE] table when the
     * installed table has no entry (this is also how the Bangla core pairs
     * keep working after the English asset is installed). Unknown words
     * return an empty list. Lookup is one map hit per source.
     */
    fun predict(word: String, limit: Int = 3): List<String> {
        if (limit <= 0) return emptyList()
        val key = normalize(word)
        if (key.isEmpty()) return emptyList()

        val out = ArrayList<String>(limit)

        personalProvider?.let { provider ->
            val personal = runCatching { provider.nextWords(key, limit) }
                .getOrDefault(emptyList())
            for (candidate in personal) {
                if (!addUnique(out, candidate, limit)) return out
            }
        }

        val table = installed
        val fromTable = if (table != null) table[key].orEmpty() else CORE[key].orEmpty()
        for (candidate in fromTable) {
            if (!addUnique(out, candidate, limit)) return out
        }
        if (fromTable.isEmpty() && table != null) {
            for (candidate in CORE[key].orEmpty()) {
                if (!addUnique(out, candidate, limit)) return out
            }
        }
        return out
    }

    private fun addUnique(out: ArrayList<String>, candidate: String, limit: Int): Boolean {
        val value = candidate.trim()
        if (value.isNotEmpty() && out.none { it.equals(value, ignoreCase = true) }) {
            out.add(value)
        }
        return out.size < limit
    }

    /**
     * Normalizes a committed word into a lookup key: trimmed, trailing
     * sentence punctuation stripped, lowercased. Bangla words pass through
     * unchanged apart from trimming (lowercase is a no-op for them).
     */
    internal fun normalize(word: String): String =
        word.trim().trimEnd('.', ',', '!', '?', '…', ':', ';').lowercase()

    /**
     * Parses asset lines: "word<TAB>next1,next2,..." (a ':' or whitespace
     * separator is also accepted). Blank lines and '#' comments are
     * skipped; duplicates keep the first occurrence; each entry is capped
     * at [MAX_NEXT_WORDS].
     */
    internal fun parseLines(lines: Iterable<String>): Map<String, List<String>> {
        val table = LinkedHashMap<String, List<String>>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val sep = line.indexOfFirst { it == '\t' || it == ':' || it == ' ' }
            if (sep <= 0) continue
            val key = normalize(line.substring(0, sep))
            if (key.isEmpty() || table.containsKey(key)) continue
            val next = line.substring(sep + 1)
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_NEXT_WORDS)
            if (next.isNotEmpty()) table[key] = next
        }
        return table
    }

    /**
     * Hand-built core table: the most common English phrase continuations
     * plus a few Bangla pairs whose words come from the Avro phrase
     * dictionary vocabulary. Used before the asset installs, in unit
     * tests, and as the fallback for head words the asset lacks (which
     * is where the Bangla pairs live — there is no Bangla asset).
     */
    private val CORE: Map<String, List<String>> = mapOf(
        "i" to listOf("am", "will", "hope", "think", "know"),
        "you" to listOf("are", "can", "will", "know", "have"),
        "we" to listOf("are", "will", "can", "have", "need"),
        "they" to listOf("are", "will", "have", "were", "can"),
        "he" to listOf("is", "was", "will", "has", "said"),
        "she" to listOf("is", "was", "will", "has", "said"),
        "it" to listOf("is", "was", "will", "would", "can"),
        "thank" to listOf("you"),
        "thanks" to listOf("for", "a"),
        "good" to listOf("morning", "night", "evening", "afternoon", "luck"),
        "how" to listOf("are", "do", "is", "was", "much"),
        "what" to listOf("is", "are", "do", "a", "about"),
        "where" to listOf("is", "are", "do", "you"),
        "when" to listOf("is", "are", "do", "you"),
        "why" to listOf("is", "do", "are", "did"),
        "let" to listOf("me", "us", "know"),
        "see" to listOf("you"),
        "talk" to listOf("to", "later"),
        "call" to listOf("me", "you", "later"),
        "take" to listOf("care"),
        "happy" to listOf("birthday", "new"),
        "merry" to listOf("christmas"),
        "welcome" to listOf("to"),
        "please" to listOf("let", "note"),
        "sorry" to listOf("for", "about"),
        "congratulations" to listOf("on"),
        "get" to listOf("well", "ready", "back"),
        "my" to listOf("name", "friend", "phone"),
        "your" to listOf("name", "phone"),
        "the" to listOf("same", "first", "best", "other"),
        "to" to listOf("be", "do", "get", "the", "a"),
        "of" to listOf("the", "a"),
        "and" to listOf("the", "i", "you"),
        "a" to listOf("lot", "few", "good", "new"),
        // Bangla (Avro) core pairs — words from AvroPhoneticEngine's phrase
        // dictionary vocabulary; hand-built common continuations.
        "আমি" to listOf("চাই", "যাবো", "আসবো", "করবো"),
        "তুমি" to listOf("আছো", "যাবে", "আসবে"),
        "আমরা" to listOf("যাবো", "করবো", "আছি"),
        "সে" to listOf("যাবে", "আসবে", "করে"),
        "কেমন" to listOf("আছো", "আছে")
    )
}
