package com.pixelkeys.ime.ime

import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pixelkeys.ime.PixelKeysApp
import com.pixelkeys.ime.data.local.CustomThemeEntity
import com.pixelkeys.ime.data.local.UserWordDao
import com.pixelkeys.ime.data.local.UserWordEntity
import com.pixelkeys.ime.data.prefs.KeyboardPreferences
import com.pixelkeys.ime.engine.AvroPhoneticEngine
import com.pixelkeys.ime.engine.BanglaFuzzyDictionary
import com.pixelkeys.ime.engine.DictionaryProvider
import com.pixelkeys.ime.engine.EnglishEngine
import com.pixelkeys.ime.engine.NextWordModel
import com.pixelkeys.ime.engine.PersonalLearning
import com.pixelkeys.ime.engine.PersonalWordStore
import com.pixelkeys.ime.engine.VoiceTypingController
import com.pixelkeys.ime.keyboard.KeyboardController
import com.pixelkeys.ime.keyboard.PixelKeysBoard
import com.pixelkeys.ime.theme.BuiltInThemes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

class PixelKeysImeService : InputMethodService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    private lateinit var keyboardController: KeyboardController
    private lateinit var voiceController: VoiceTypingController
    private lateinit var targetAdapter: InputConnectionTargetAdapter

    /**
     * Phase 4: the one preferences collection for the whole IME. The
     * serviceScope collector in onCreate feeds this StateFlow (and the
     * controller); the Compose tree observes it instead of opening a
     * second DataStore collection via preferencesFlow.collectAsState.
     */
    private val prefsState = MutableStateFlow(KeyboardPreferences())

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        val app = application as PixelKeysApp
        app.clipboardSyncManager.startListening()

        targetAdapter = InputConnectionTargetAdapter(
            inputConnectionProvider = { currentInputConnection },
            editorInfoProvider = { currentInputEditorInfo }
        )
        val adapter = targetAdapter
        keyboardController = KeyboardController(
            scope = serviceScope,
            prefsRepo = app.preferencesRepository,
            hapticController = app.hapticController,
            target = adapter,
            // Step 3: personal learning — the app-wide tracker plus its Room
            // bridge. The controller loads the top-200 learned words per
            // language in the background and flushes batched upserts on IO.
            learning = app.personalLearning,
            personalWordStore = DaoPersonalWordStore(app.database.userWordDao())
        )
        // Step 3: feed the tracker's session-only personal bigrams into
        // Step 2's prediction hook (the user_words schema stores single
        // words only, so pairs are deliberately not persisted).
        NextWordModel.personalProvider = NextWordModel.PersonalNextWordProvider { word, limit ->
            app.personalLearning.personalNextWords(word, limit)
        }
        voiceController = VoiceTypingController(this) { spoken ->
            keyboardController.commitTextDirectly(spoken)
        }

        serviceScope.launch(Dispatchers.Default) {
            // Step 1: load the real frequency-ranked dictionary from assets
            // off the main thread; until it lands, the bootstrap list serves.
            runCatching {
                assets.open(DictionaryProvider.ASSET_FILE_NAME).use { stream ->
                    EnglishEngine.installDictionary(DictionaryProvider.fromStream(stream))
                }
            }
            // Step 2: load the bigram next-word model from assets, same
            // off-main-thread warm-up; the hand-built core table serves
            // until it lands.
            runCatching {
                assets.open(NextWordModel.ASSET_FILE_NAME).use { stream ->
                    NextWordModel.installFromStream(stream)
                }
            }
            EnglishEngine.warmUp()
            AvroPhoneticEngine.warmUp()
            BanglaFuzzyDictionary.getInstance()
        }

        serviceScope.launch {
            app.preferencesRepository.preferencesFlow.collect { prefs ->
                prefsState.value = prefs
                keyboardController.updatePreferences(prefs)
                app.clipboardSyncManager.autoCaptureEnabled = prefs.clipboardAutoCapture
            }
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        // Phase 5: a new input target means any cached selection knowledge
        // in the adapter belongs to the previous editor — forget it.
        if (::targetAdapter.isInitialized) targetAdapter.invalidateSelectionCache()
        keyboardController.resetSession()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(
            oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd
        )
        // Phase 5: the editor just reported its selection, so refresh the
        // adapter's cache from it instead of paying an IPC
        // getSelectedText() on the next backspace press/tick.
        if (::targetAdapter.isInitialized) {
            if (newSelStart == newSelEnd) {
                targetAdapter.markSelectionEmpty()
            } else {
                targetAdapter.invalidateSelectionCache()
            }
        }
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        keyboardController.resetSession()
        (application as PixelKeysApp).clipboardSyncManager.syncNow()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        currentInputConnection?.finishComposingText()
        keyboardController.resetSession()
        voiceController.stopListening()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
    }

    override fun onCreateInputView(): View {
        val decorView = window?.window?.decorView
        decorView?.let {
            it.setViewTreeLifecycleOwner(this)
            it.setViewTreeViewModelStoreOwner(this)
            it.setViewTreeSavedStateRegistryOwner(this)
        }

        val app = application as PixelKeysApp
        return ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@PixelKeysImeService)
            setViewTreeViewModelStoreOwner(this@PixelKeysImeService)
            setViewTreeSavedStateRegistryOwner(this@PixelKeysImeService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)

            setContent {
                // Phase 4: observe the service's single prefs collection
                // (see prefsState) instead of collecting preferencesFlow a
                // second time here.
                val prefs by prefsState.collectAsState()

                // Phase 4: the custom-theme table is only queried when the
                // active theme id actually names a custom theme. Built-in
                // and Dynamic You resolutions never open Room for themes,
                // and the clipboard table is not queried here at all — the
                // board collects it only while the clipboard drawer is open.
                val customThemesFlow = remember(prefs.activeThemeId) {
                    val activeId = prefs.activeThemeId
                    if (activeId != "dynamic_you" &&
                        BuiltInThemes.allBuiltIns.none { it.id == activeId }
                    ) {
                        app.database.customThemeDao().observeAll()
                    } else {
                        flowOf(emptyList<CustomThemeEntity>())
                    }
                }
                val customThemes by customThemesFlow.collectAsState(initial = emptyList())

                val dynamicYou = BuiltInThemes.resolveDynamicYou(this@PixelKeysImeService)
                val theme = when (prefs.activeThemeId) {
                    "dynamic_you" -> dynamicYou
                    else -> BuiltInThemes.allBuiltIns.firstOrNull { it.id == prefs.activeThemeId }
                        ?: customThemes.firstOrNull { it.id == prefs.activeThemeId }?.toThemeSpec()
                        ?: BuiltInThemes.PixelBlock
                }

                PixelKeysBoard(
                    controller = keyboardController,
                    prefs = prefs,
                    prefsRepo = app.preferencesRepository,
                    theme = theme,
                    clipboardDao = app.database.clipboardDao(),
                    clipboardSyncManager = app.clipboardSyncManager,
                    voiceController = voiceController
                )
            }
        }
    }

    override fun onDestroy() {
        (application as PixelKeysApp).clipboardSyncManager.stopListening()
        voiceController.stopListening()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        serviceScope.cancel()
        super.onDestroy()
    }
}

/** Step 3: Room bridge for [PersonalLearning] over the user_words table. */
private class DaoPersonalWordStore(
    private val dao: UserWordDao
) : PersonalWordStore {
    override suspend fun loadTopWords(language: String): List<PersonalLearning.LearnedWord> =
        dao.getTopWords(language).map { entity ->
            PersonalLearning.LearnedWord(
                word = entity.word,
                language = entity.language,
                frequency = entity.frequency,
                lastUsedAt = entity.lastUsedAt
            )
        }

    override suspend fun upsertAll(words: List<PersonalLearning.LearnedWord>) {
        for (word in words) {
            dao.upsert(
                UserWordEntity(
                    word = word.word,
                    language = word.language,
                    frequency = word.frequency,
                    lastUsedAt = word.lastUsedAt
                )
            )
        }
    }
}
