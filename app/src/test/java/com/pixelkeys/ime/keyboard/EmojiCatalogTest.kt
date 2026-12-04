package com.pixelkeys.ime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Step 6: full emoji catalog parsing, keyword search and skin-tone logic.
 *
 * The catalog tests run against the real generated asset
 * (assets/emoji_catalog.txt, Unicode 18.0) so a bad regeneration fails CI;
 * the tone tests additionally pin exact codepoint sequences.
 */
class EmojiCatalogTest {

    private fun loadRealCatalog(): EmojiCatalogData {
        val candidates = listOf(
            File("src/main/assets/emoji_catalog.txt"),
            File("app/src/main/assets/emoji_catalog.txt")
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError(
                "emoji_catalog.txt not found from ${File("").absolutePath}"
            )
        return EmojiCatalog.parse(Files.readAllLines(file.toPath(), Charsets.UTF_8))
    }

    @Test
    fun assetParsesWithFullUnicodeSet() {
        val data = loadRealCatalog()
        assertTrue(
            "expected the full Unicode set (>= 3600), got ${data.entries.size}",
            data.entries.size >= 3600
        )
        // Every entry resolves to a real group/subgroup and a CLDR name.
        assertTrue(data.entries.all { it.name.isNotBlank() })
        assertTrue(data.entries.all { it.emoji.isNotBlank() })
        assertEquals(data.entries.size, data.byEmoji.size)
    }

    @Test
    fun everyGroupIsPresentAndNonEmpty() {
        val data = loadRealCatalog()
        val expected = listOf(
            "Smileys & Emotion", "People & Body", "Animals & Nature",
            "Food & Drink", "Travel & Places", "Activities", "Objects",
            "Symbols", "Flags"
        )
        assertEquals(expected, data.groups.map { it.name })
        for (group in data.groups) {
            assertTrue("group ${group.name} is empty", group.entries.isNotEmpty())
        }
    }

    @Test
    fun parseSkipsCommentsAndMalformedLines() {
        val data = EmojiCatalog.parse(
            listOf(
                "# a comment",
                "G\tTest Group",
                "S\ttest-sub",
                "E\t0,0\t😀\tgrinning face",
                "E\t9,0\t💥\tbad group index",
                "E\t0\t💥\tmissing fields",
                "garbage line"
            )
        )
        assertEquals(1, data.entries.size)
        assertEquals("😀", data.entries[0].emoji)
        assertEquals("test-sub", data.subgroupOf(data.entries[0]))
    }

    @Test
    fun searchCatReturnsCatFaceInFirstRows() {
        val data = loadRealCatalog()
        val results = data.search("cat")
        assertTrue(results.isNotEmpty())
        val firstFive = results.take(5).map { it.emoji }
        assertTrue("🐱 should be in the first rows for 'cat', got $firstFive", "🐱" in firstFive)
        assertTrue("🐈 should match 'cat'", results.any { it.emoji == "🐈" })
    }

    @Test
    fun searchMatchesNameKeywords() {
        val data = loadRealCatalog()
        assertTrue(data.search("heart").any { it.emoji == "❤️" })
        assertTrue(data.search("food").isNotEmpty())
        assertTrue(data.search("thumbs up").first().emoji == "👍")
        assertTrue(data.search("").isEmpty())
        assertTrue(data.search("zzzznotaword").isEmpty())
    }

    @Test
    fun skinToneTemplateProducesExactCodepoints() {
        val data = loadRealCatalog()
        val templates = EmojiSkinTones.buildTemplates(data.entries)

        val thumbsUp = templates["👍"]
        assertNotNull("👍 should be toneable", thumbsUp)
        val medium = EmojiSkinTones.applyTone(thumbsUp!!, 2)
        assertEquals("👍🏽", medium)
        assertEquals(
            listOf(0x1F44D, 0x1F3FD),
            EmojiSkinTones.codePointsOf(medium).toList()
        )

        val variants = EmojiSkinTones.variants("👍", thumbsUp)
        assertEquals(6, variants.size)
        assertEquals("👍", variants[0])
        assertEquals("👍🏻", variants[1])
        assertEquals("👍🏿", variants[5])
    }

    @Test
    fun skinToneZwjSequenceKeepsStructure() {
        val data = loadRealCatalog()
        val templates = EmojiSkinTones.buildTemplates(data.entries)
        val technologist = templates["🧑‍💻"]
        assertNotNull("🧑‍💻 should be toneable", technologist)
        val light = EmojiSkinTones.applyTone(technologist!!, 0)
        assertEquals("🧑🏻‍💻", light)
        assertEquals(
            listOf(0x1F9D1, 0x1F3FB, 0x200D, 0x1F4BB),
            EmojiSkinTones.codePointsOf(light).toList()
        )
    }

    @Test
    fun nonToneableEmojisHaveNoTemplate() {
        val data = loadRealCatalog()
        val templates = EmojiSkinTones.buildTemplates(data.entries)
        assertNull(templates["😀"])
        assertNull(templates["❤️"])
        assertNull(templates["🐱"])
        assertFalse(templates.isEmpty())
    }
}
