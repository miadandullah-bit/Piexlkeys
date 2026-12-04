package com.pixelkeys.ime.keyboard

/**
 * Step 6: the full Unicode emoji catalog, parsed from
 * `assets/emoji_catalog.txt` (generated from Unicode 18.0 `emoji-test.txt`,
 * fully-qualified entries only — see `assets/emoji_catalog_NOTICE.txt` and
 * `tools/generate_emoji_catalog.py`).
 *
 * This file is pure JVM (no Android imports) so parsing and search are
 * unit-testable off-device. The Android side (lazy asset loading + in-memory
 * caching) lives in [EmojiLibrary].
 *
 * Asset format (TAB-separated, '#' lines are comments):
 *   G<TAB><group name>            — group table, index = order of appearance
 *   S<TAB><subgroup name>         — subgroup table, index = order of appearance
 *   E<TAB><groupIdx>,<subgroupIdx><TAB><emoji><TAB><CLDR short name>
 */

/** One emoji from the catalog. [groupIndex]/[subgroupIndex] index into
 *  [EmojiCatalogData.groups] / [EmojiCatalogData.subgroups]. */
data class EmojiEntry(
    val emoji: String,
    val name: String,
    val groupIndex: Int,
    val subgroupIndex: Int
)

/** A top-level Unicode group ("Smileys & Emotion", "Flags", ...) with the
 *  chip presentation the drawer has always used: an [icon] plus a label.
 *  [shortLabel] keeps the chip row compact; [name] is the full group name. */
data class EmojiGroup(
    val name: String,
    val shortLabel: String,
    val icon: String,
    val entries: List<EmojiEntry>
)

/** Parsed catalog: groups in Unicode order, every entry, and a lookup map. */
class EmojiCatalogData(
    val groups: List<EmojiGroup>,
    val subgroups: List<String>,
    val entries: List<EmojiEntry>
) {
    val byEmoji: Map<String, EmojiEntry> = entries.associateBy { it.emoji }

    fun subgroupOf(entry: EmojiEntry): String = subgroups[entry.subgroupIndex]

    /**
     * Keyword search over CLDR short names. The query is split into tokens;
     * an entry matches when every token is a prefix of some word of its name
     * (so "cat" hits "cat face" and "cat", "heart" hits "heart suit" and
     * "two hearts"). Exact-name and name-prefix matches rank first, then
     * matches keep catalog order — the most common reading of a keyword
     * (e.g. 🐱 for "cat") therefore lands in the first rows.
     */
    fun search(query: String, limit: Int = 300): List<EmojiEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        val scored = ArrayList<Pair<Int, EmojiEntry>>()
        for (entry in entries) {
            val name = entry.name.lowercase()
            val words = name.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            var score = 0
            if (name == q) score += 100
            if (name.startsWith(q)) score += 40
            var allTokensMatched = true
            for (token in tokens) {
                if (words.any { it.startsWith(token) }) {
                    score += 10
                } else {
                    allTokensMatched = false
                    break
                }
            }
            if (!allTokensMatched) {
                // Substring fallback so partial typing ("hea") still finds
                // candidates, ranked below true word matches.
                if (name.contains(q)) {
                    scored += (1 to entry)
                }
                continue
            }
            scored += (score to entry)
        }
        // Stable sort: equal scores keep catalog order.
        return scored.sortedByDescending { it.first }.take(limit).map { it.second }
    }
}

object EmojiCatalog {
    const val ASSET_FILE_NAME = "emoji_catalog.txt"

    /** Chip presentation per Unicode group: short label + icon glyph.
     *  Groups missing here fall back to their full name and "🙂". */
    private val GROUP_UI: Map<String, Pair<String, String>> = mapOf(
        "Smileys & Emotion" to ("Smileys" to "😀"),
        "People & Body" to ("People" to "👋"),
        "Animals & Nature" to ("Animals" to "🐶"),
        "Food & Drink" to ("Food" to "🍔"),
        "Travel & Places" to ("Travel" to "🚗"),
        "Activities" to ("Activities" to "⚽"),
        "Objects" to ("Objects" to "💡"),
        "Symbols" to ("Symbols" to "♻️"),
        "Flags" to ("Flags" to "🚩")
    )

    /** Parses the asset format described at the top of this file. Malformed
     *  lines are skipped rather than failing the whole catalog. */
    fun parse(lines: List<String>): EmojiCatalogData {
        val groupNames = ArrayList<String>()
        val subgroupNames = ArrayList<String>()
        val entries = ArrayList<EmojiEntry>()
        for (raw in lines) {
            val line = raw.trimEnd('\n', '\r')
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split('\t')
            when (parts[0]) {
                "G" -> if (parts.size >= 2) groupNames += parts[1]
                "S" -> if (parts.size >= 2) subgroupNames += parts[1]
                "E" -> {
                    if (parts.size < 4) continue
                    val idx = parts[1].split(',')
                    val g = idx.getOrNull(0)?.toIntOrNull() ?: continue
                    val s = idx.getOrNull(1)?.toIntOrNull() ?: continue
                    if (g !in groupNames.indices || s !in subgroupNames.indices) continue
                    entries += EmojiEntry(
                        emoji = parts[2],
                        name = parts[3],
                        groupIndex = g,
                        subgroupIndex = s
                    )
                }
            }
        }
        val byGroup = entries.groupBy { it.groupIndex }
        val groups = groupNames.mapIndexed { index, name ->
            val (shortLabel, icon) = GROUP_UI[name] ?: (name to "🙂")
            EmojiGroup(
                name = name,
                shortLabel = shortLabel,
                icon = icon,
                entries = byGroup[index].orEmpty()
            )
        }
        return EmojiCatalogData(groups, subgroupNames, entries)
    }
}
