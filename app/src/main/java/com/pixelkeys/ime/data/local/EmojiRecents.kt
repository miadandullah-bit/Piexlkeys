package com.pixelkeys.ime.data.local

/**
 * Step 6: emoji recents + skin-tone preferences.
 *
 * [EmojiRecentsTracker] is the pure-JVM core (unit-testable, no Android):
 * it keeps the last-used emojis in memory, ordered most-recent first with
 * frequency breaking ties, capped at [EmojiRecentsTracker.MAX_RECENTS].
 * Persistence goes through [EmojiRecentsStore] and follows the Step 3
 * batching pattern: selections only touch memory; the drawer flushes a
 * snapshot on IO after every [EmojiRecentsTracker.FLUSH_EVERY_USES] uses
 * or when it closes — a keystroke/selection never blocks on storage.
 */

/** One persisted recent: the emoji exactly as inserted (tone included). */
data class EmojiRecent(
    val emoji: String,
    val frequency: Int,
    val lastUsedAt: Long
)

/** Persistence bridge for emoji recents and per-base skin-tone choices. */
interface EmojiRecentsStore {
    suspend fun loadRecents(): List<EmojiRecent>
    suspend fun saveRecents(items: List<EmojiRecent>)

    /** Base emoji → preferred tone index (0..4 into EmojiSkinTones.TONE_CODE_POINTS). */
    suspend fun loadTonePreferences(): Map<String, Int>
    suspend fun saveTonePreferences(prefs: Map<String, Int>)
}

class EmojiRecentsTracker(
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val MAX_RECENTS = 40
        const val FLUSH_EVERY_USES = 5

        /** Most-recent first; frequency breaks ties (equal timestamps). */
        val ORDER: Comparator<EmojiRecent> =
            compareByDescending<EmojiRecent> { it.lastUsedAt }
                .thenByDescending { it.frequency }
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, EmojiRecent>()
    private var usesSinceFlush = 0

    @Volatile
    var hasUnflushedChanges: Boolean = false
        private set

    /** Seeds the tracker from persistence (call once, before first use). */
    fun loadPersisted(items: List<EmojiRecent>) {
        synchronized(lock) {
            entries.clear()
            for (item in items.sortedWith(ORDER).take(MAX_RECENTS)) {
                entries[item.emoji] = item
            }
        }
    }

    /**
     * Records one inserted emoji. Returns true when a persistence flush is
     * due (every [FLUSH_EVERY_USES] uses); the caller then persists
     * [snapshot] on IO and calls [markFlushed].
     */
    fun recordUse(emoji: String): Boolean {
        if (emoji.isEmpty()) return false
        synchronized(lock) {
            val existing = entries[emoji]
            entries[emoji] = EmojiRecent(
                emoji = emoji,
                frequency = (existing?.frequency ?: 0) + 1,
                lastUsedAt = clock()
            )
            usesSinceFlush++
            hasUnflushedChanges = true
            return usesSinceFlush >= FLUSH_EVERY_USES
        }
    }

    /** Recents in display order (most-recent first), capped at [MAX_RECENTS]. */
    fun recents(): List<String> = synchronized(lock) {
        entries.values.sortedWith(ORDER).take(MAX_RECENTS).map { it.emoji }
    }

    /** The full snapshot to persist, in display order. */
    fun snapshot(): List<EmojiRecent> = synchronized(lock) {
        entries.values.sortedWith(ORDER).take(MAX_RECENTS)
    }

    fun markFlushed() {
        synchronized(lock) {
            usesSinceFlush = 0
            hasUnflushedChanges = false
        }
    }
}
