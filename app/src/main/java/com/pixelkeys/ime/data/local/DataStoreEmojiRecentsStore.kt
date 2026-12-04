package com.pixelkeys.ime.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

/**
 * Step 6: [EmojiRecentsStore] on its own DataStore file ("pixel_keys_emoji"),
 * separate from the main preferences store. DataStore was chosen over a new
 * Room table so this step needs no database version bump / migration for
 * what is tiny, self-contained data (≤40 recents + tone choices).
 *
 * Encodings (emoji strings never contain TAB or newline, so both are safe):
 *   recents:    one line per entry — `emoji<TAB>frequency<TAB>lastUsedAt`
 *   tone prefs: one line per entry — `baseEmoji<TAB>toneIndex`
 * All reads/writes are suspending DataStore calls — callers run them on IO.
 */
private val Context.emojiDataStore: DataStore<Preferences> by preferencesDataStore(name = "pixel_keys_emoji")

class DataStoreEmojiRecentsStore(context: Context) : EmojiRecentsStore {

    private val dataStore = context.applicationContext.emojiDataStore

    private object Keys {
        val RECENTS = stringPreferencesKey("emoji_recents_v1")
        val TONE_PREFS = stringPreferencesKey("emoji_tone_prefs_v1")
    }

    override suspend fun loadRecents(): List<EmojiRecent> {
        val raw = dataStore.data.first()[Keys.RECENTS] ?: return emptyList()
        return decodeRecents(raw)
    }

    override suspend fun saveRecents(items: List<EmojiRecent>) {
        val encoded = encodeRecents(items)
        dataStore.edit { it[Keys.RECENTS] = encoded }
    }

    override suspend fun loadTonePreferences(): Map<String, Int> {
        val raw = dataStore.data.first()[Keys.TONE_PREFS] ?: return emptyMap()
        return decodeTonePreferences(raw)
    }

    override suspend fun saveTonePreferences(prefs: Map<String, Int>) {
        val encoded = encodeTonePreferences(prefs)
        dataStore.edit { it[Keys.TONE_PREFS] = encoded }
    }

    companion object {
        fun encodeRecents(items: List<EmojiRecent>): String =
            items.joinToString("\n") { "${it.emoji}\t${it.frequency}\t${it.lastUsedAt}" }

        fun decodeRecents(raw: String): List<EmojiRecent> =
            raw.split('\n').mapNotNull { line ->
                if (line.isEmpty()) return@mapNotNull null
                val parts = line.split('\t')
                if (parts.size != 3) return@mapNotNull null
                val frequency = parts[1].toIntOrNull() ?: return@mapNotNull null
                val lastUsedAt = parts[2].toLongOrNull() ?: return@mapNotNull null
                EmojiRecent(parts[0], frequency, lastUsedAt)
            }

        fun encodeTonePreferences(prefs: Map<String, Int>): String =
            prefs.entries.joinToString("\n") { "${it.key}\t${it.value}" }

        fun decodeTonePreferences(raw: String): Map<String, Int> =
            raw.split('\n').mapNotNull { line ->
                if (line.isEmpty()) return@mapNotNull null
                val parts = line.split('\t')
                if (parts.size != 2) return@mapNotNull null
                val tone = parts[1].toIntOrNull() ?: return@mapNotNull null
                parts[0] to tone
            }.toMap()
    }
}
