package com.pixelkeys.ime.keyboard

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Step 6: lazy, cached access to the full emoji catalog.
 *
 * The ~185 KB asset is parsed off the main thread the first time the emoji
 * drawer opens and cached in memory for the process lifetime, so later
 * opens are instant and typing is never blocked on catalog I/O. Skin-tone
 * templates ([EmojiSkinTones.buildTemplates]) are derived in the same pass.
 */
object EmojiLibrary {

    @Volatile
    private var cached: EmojiCatalogData? = null

    @Volatile
    private var cachedToneTemplates: Map<String, String>? = null

    /** The catalog if it has already been loaded in this process. */
    fun cachedOrNull(): EmojiCatalogData? = cached

    /** Base-emoji → tone template map, available once [load] has run. */
    fun toneTemplatesOrNull(): Map<String, String>? = cachedToneTemplates

    /** Loads (once) and returns the catalog; safe to call on every open. */
    suspend fun load(context: Context): EmojiCatalogData {
        cached?.let { return it }
        return withContext(Dispatchers.IO) {
            cached ?: synchronized(this@EmojiLibrary) {
                cached ?: run {
                    val lines = context.applicationContext.assets
                        .open(EmojiCatalog.ASSET_FILE_NAME)
                        .bufferedReader()
                        .use { it.readLines() }
                    val data = EmojiCatalog.parse(lines)
                    cachedToneTemplates = EmojiSkinTones.buildTemplates(data.entries)
                    data.also { cached = it }
                }
            }
        }
    }
}
