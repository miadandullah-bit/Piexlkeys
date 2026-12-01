package com.pixelkeys.ime

import android.app.Application
import com.pixelkeys.ime.data.local.ClipboardSyncManager
import com.pixelkeys.ime.data.local.PixelKeysDatabase
import com.pixelkeys.ime.data.prefs.PreferencesRepository
import com.pixelkeys.ime.engine.EnglishEngine
import com.pixelkeys.ime.engine.PersonalLearning
import com.pixelkeys.ime.haptics.HapticController

class PixelKeysApp : Application() {
    val database: PixelKeysDatabase by lazy { PixelKeysDatabase.getInstance(this) }
    val preferencesRepository: PreferencesRepository by lazy { PreferencesRepository(this) }
    val hapticController: HapticController by lazy { HapticController(this) }
    val clipboardSyncManager: ClipboardSyncManager by lazy {
        ClipboardSyncManager(this, database.clipboardDao())
    }

    /**
     * Step 3: the one personal-learning tracker for the process. The IME's
     * KeyboardController records into it, and Settings' "Clear learned
     * words" clears this same instance so the running keyboard forgets too.
     */
    val personalLearning: PersonalLearning by lazy {
        PersonalLearning(isKnownWord = { word -> EnglishEngine.isKnownWord(word) })
    }
}
