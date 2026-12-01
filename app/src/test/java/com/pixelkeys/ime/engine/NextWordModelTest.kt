package com.pixelkeys.ime.engine

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Step 2: NextWordModel bigram parsing, prediction order, the Step 3
 * personal-provider merge hook, and the hand-built core fallback.
 *
 * The model is fed a small in-memory table in the asset format
 * ("word<TAB>next1,next2,..."), so no Android assets are needed.
 */
class NextWordModelTest {

    private val testLines = listOf(
        "thank\tyou,so,much",
        "good\tmorning,night,day",
        "how\tare,do,is",
        "i\tam,will,can",
        "see\tyou,later"
    )

    @Before
    fun setUp() {
        NextWordModel.installFromLines(testLines)
    }

    @After
    fun tearDown() {
        NextWordModel.uninstall()
        NextWordModel.personalProvider = null
    }

    @Test
    fun `thank predicts you first`() {
        assertEquals("you", NextWordModel.predict("thank").firstOrNull())
    }

    @Test
    fun `good predicts morning`() {
        assertTrue(NextWordModel.predict("good").contains("morning"))
        assertEquals("morning", NextWordModel.predict("good").firstOrNull())
    }

    @Test
    fun `unknown word predicts nothing`() {
        assertTrue(NextWordModel.predict("zxqwunknown").isEmpty())
        assertTrue(NextWordModel.predict("").isEmpty())
        assertTrue(NextWordModel.predict("   ").isEmpty())
    }

    @Test
    fun `prediction respects limit and order`() {
        assertEquals(listOf("morning", "night"), NextWordModel.predict("good", limit = 2))
        assertEquals(listOf("morning"), NextWordModel.predict("good", limit = 1))
        assertTrue(NextWordModel.predict("good", limit = 0).isEmpty())
    }

    @Test
    fun `lookup normalizes case and trailing punctuation`() {
        assertEquals("you", NextWordModel.predict("Thank").firstOrNull())
        assertEquals("you", NextWordModel.predict("thank.").firstOrNull())
        assertEquals("you", NextWordModel.predict("  thank  ").firstOrNull())
    }

    @Test
    fun `personal provider merges ahead and dedupes`() {
        NextWordModel.personalProvider = NextWordModel.PersonalNextWordProvider { _, _ ->
            listOf("morning", "vibes")
        }
        // "morning" is personal-first (deduped against the table hit),
        // then the table fills the remaining slots in order.
        assertEquals(listOf("morning", "vibes", "night"), NextWordModel.predict("good"))
    }

    @Test
    fun `personal provider alone does not invent table entries`() {
        NextWordModel.personalProvider = NextWordModel.PersonalNextWordProvider { word, _ ->
            if (word == "customword") listOf("nextone") else emptyList()
        }
        assertEquals(listOf("nextone"), NextWordModel.predict("customword"))
        assertTrue(NextWordModel.predict("otherunknown").isEmpty())
    }

    @Test
    fun `core fallback serves before install`() {
        NextWordModel.uninstall()
        assertEquals("you", NextWordModel.predict("thank").firstOrNull())
        assertTrue(NextWordModel.predict("good").contains("morning"))
        assertTrue(NextWordModel.predict("zxqwunknown").isEmpty())
    }

    @Test
    fun `core bangla pairs survive asset install`() {
        // The installed asset is English-only; Bangla core pairs must still
        // resolve through the fallback for Avro mode.
        assertTrue(NextWordModel.predict("আমি").contains("চাই"))
    }

    @Test
    fun `parse skips comments blanks and duplicates, caps at five`() {
        val table = NextWordModel.parseLines(
            listOf(
                "# comment",
                "",
                "word\tone,two,three,four,five,six",
                "word\tother",
                "no-separator-here",
                "see\tyou, later ,you"
            )
        )
        assertEquals(listOf("one", "two", "three", "four", "five"), table["word"])
        assertEquals(listOf("you", "later"), table["see"])
        assertEquals(2, table.size)
    }

    @Test
    fun `install from stream parses asset format`() {
        val csv = "thank\tyou,so\nbye\tnow,then\n"
        NextWordModel.installFromStream(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        assertEquals(2, NextWordModel.installedHeadCount())
        assertEquals("you", NextWordModel.predict("thank").firstOrNull())
        assertEquals(listOf("now", "then"), NextWordModel.predict("bye"))
    }
}
