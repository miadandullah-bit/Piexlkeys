package com.pixelkeys.ime.keyboard

import com.pixelkeys.ime.data.local.EmojiRecent
import com.pixelkeys.ime.data.local.EmojiRecentsTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * Step 6: emoji recents ordering — most-recent first, frequency breaks
 * ties, capped at [EmojiRecentsTracker.MAX_RECENTS]; persistence flushes
 * are batched (Step 3 pattern).
 */
class EmojiRecentsTest {

    private fun trackerWithTickingClock(): EmojiRecentsTracker {
        val tick = AtomicLong(1_000)
        return EmojiRecentsTracker(clock = { tick.getAndIncrement() })
    }

    @Test
    fun recentsAreMostRecentFirst() {
        val tracker = trackerWithTickingClock()
        tracker.recordUse("😀")
        tracker.recordUse("😂")
        tracker.recordUse("🔥")
        assertEquals(listOf("🔥", "😂", "😀"), tracker.recents())

        // Re-using an emoji moves it back to the front.
        tracker.recordUse("😀")
        assertEquals(listOf("😀", "🔥", "😂"), tracker.recents())
    }

    @Test
    fun frequencyBreaksTimestampTies() {
        // Fixed clock: every use shares one timestamp, so only frequency
        // can separate the entries.
        val tracker = EmojiRecentsTracker(clock = { 42L })
        tracker.recordUse("🍕")
        tracker.recordUse("🍔")
        tracker.recordUse("🍕")
        assertEquals(listOf("🍕", "🍔"), tracker.recents())
        val snapshot = tracker.snapshot()
        assertEquals(2, snapshot.first { it.emoji == "🍕" }.frequency)
        assertEquals(1, snapshot.first { it.emoji == "🍔" }.frequency)
    }

    @Test
    fun recentsAreCappedAtMax() {
        val tracker = trackerWithTickingClock()
        val pool = listOf("😀", "😂", "🔥", "🍕", "🐱", "🚗", "⚽", "💡", "🚩", "♻️")
        repeat(EmojiRecentsTracker.MAX_RECENTS + 5) { i ->
            tracker.recordUse(pool[i % pool.size] + "x".repeat(i / pool.size))
        }
        assertEquals(EmojiRecentsTracker.MAX_RECENTS, tracker.recents().size)
        assertEquals(EmojiRecentsTracker.MAX_RECENTS, tracker.snapshot().size)
    }

    @Test
    fun flushIsDueEveryFiveUses() {
        val tracker = trackerWithTickingClock()
        repeat(EmojiRecentsTracker.FLUSH_EVERY_USES - 1) {
            assertFalse(tracker.recordUse("😀"))
        }
        assertTrue(tracker.hasUnflushedChanges)
        assertTrue(tracker.recordUse("😀"))
        tracker.markFlushed()
        assertFalse(tracker.hasUnflushedChanges)
        assertFalse(tracker.recordUse("😀"))
    }

    @Test
    fun persistedRecentsAreRestoredInOrder() {
        val tracker = EmojiRecentsTracker()
        tracker.loadPersisted(
            listOf(
                EmojiRecent("😀", frequency = 3, lastUsedAt = 100),
                EmojiRecent("🔥", frequency = 1, lastUsedAt = 300),
                EmojiRecent("😂", frequency = 9, lastUsedAt = 200)
            )
        )
        assertEquals(listOf("🔥", "😂", "😀"), tracker.recents())
    }
}
