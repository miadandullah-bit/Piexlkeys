package com.pixelkeys.ime.keyboard

/**
 * Step 6: skin-tone support, derived from the catalog itself.
 *
 * Unicode lists every skin-tone variant as its own fully-qualified entry in
 * emoji-test.txt (e.g. "👍" and "👍🏽"), so tone support needs no extra data:
 * entries that differ only by Fitzpatrick modifiers (U+1F3FB..U+1F3FF) and
 * the U+FE0F variation selector share a normalized key. A base emoji is
 * toneable when the catalog also contains a variant of it carrying exactly
 * one modifier; that variant becomes the *template* — generating another
 * tone is just swapping the modifier codepoint in the template string, so
 * the produced sequence is always an exact Unicode-listed sequence
 * (including ZWJ person emojis like 🧑🏻‍💻). Multi-person sequences whose
 * variants carry two modifiers (kiss/couple combinations) intentionally
 * get no template: keyboards don't offer single-tone popups for them.
 *
 * Pure JVM — unit-testable off-device.
 */
object EmojiSkinTones {

    /** Fitzpatrick modifier codepoints, light → dark. */
    val TONE_CODE_POINTS: List<Int> = listOf(0x1F3FB, 0x1F3FC, 0x1F3FD, 0x1F3FE, 0x1F3FF)

    private const val VARIATION_SELECTOR = 0xFE0F

    fun codePointsOf(s: String): IntArray {
        val out = IntArray(s.codePointCount(0, s.length))
        var i = 0
        var offset = 0
        while (offset < s.length) {
            val cp = s.codePointAt(offset)
            out[i++] = cp
            offset += Character.charCount(cp)
        }
        return out
    }

    fun stringOf(codePoints: IntArray): String {
        val sb = StringBuilder(codePoints.size)
        for (cp in codePoints) sb.appendCodePoint(cp)
        return sb.toString()
    }

    fun isTone(cp: Int): Boolean = cp in 0x1F3FB..0x1F3FF

    fun toneCount(emoji: String): Int = codePointsOf(emoji).count { isTone(it) }

    /** Index into [TONE_CODE_POINTS] of the (first) modifier in [emoji], or -1. */
    fun toneIndexOf(emoji: String): Int {
        for (cp in codePointsOf(emoji)) {
            val idx = TONE_CODE_POINTS.indexOf(cp)
            if (idx >= 0) return idx
        }
        return -1
    }

    /** [emoji] with all Fitzpatrick modifiers and variation selectors removed.
     *  Two catalog entries are tone variants of each other iff their keys match. */
    fun normalizedKey(emoji: String): String =
        stringOf(codePointsOf(emoji).filter { !isTone(it) && it != VARIATION_SELECTOR }.toIntArray())

    /**
     * Builds base-emoji → tone-template for every toneable base in [entries].
     * The template is the catalog's own light-tone variant when present
     * (otherwise any single-modifier variant) — see the file header.
     */
    fun buildTemplates(entries: List<EmojiEntry>): Map<String, String> {
        val byKey = entries.groupBy { normalizedKey(it.emoji) }
        val result = HashMap<String, String>()
        for (group in byKey.values) {
            val base = group.firstOrNull { toneCount(it.emoji) == 0 } ?: continue
            val singleTone = group.filter { toneCount(it.emoji) == 1 }
            if (singleTone.isEmpty()) continue
            val template = singleTone.firstOrNull { toneIndexOf(it.emoji) == 0 }
                ?: singleTone.first()
            result[base.emoji] = template.emoji
        }
        return result
    }

    /** [template] with its modifier replaced by tone #[toneIndex] (0..4). */
    fun applyTone(template: String, toneIndex: Int): String {
        require(toneIndex in TONE_CODE_POINTS.indices) { "toneIndex out of range: $toneIndex" }
        val cps = codePointsOf(template)
        val idx = cps.indexOfFirst { isTone(it) }
        if (idx < 0) return template
        cps[idx] = TONE_CODE_POINTS[toneIndex]
        return stringOf(cps)
    }

    /** The popup row for [base]: the base itself followed by the 5 tones. */
    fun variants(base: String, template: String): List<String> =
        listOf(base) + TONE_CODE_POINTS.indices.map { applyTone(template, it) }
}
