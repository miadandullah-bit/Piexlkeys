package com.pixelkeys.ime.keyboard

import com.pixelkeys.ime.ai.AiRepository
import com.pixelkeys.ime.ai.OnDeviceAi
import com.pixelkeys.ime.data.prefs.AiProvider
import com.pixelkeys.ime.data.prefs.InputLanguage
import com.pixelkeys.ime.data.prefs.KeyboardPreferences
import com.pixelkeys.ime.data.prefs.PreferencesRepository
import com.pixelkeys.ime.engine.AvroPhoneticEngine
import com.pixelkeys.ime.engine.BanglaFuzzyDictionary
import com.pixelkeys.ime.engine.EnglishEngine
import com.pixelkeys.ime.engine.NextWordModel
import com.pixelkeys.ime.engine.PersonalLearning
import com.pixelkeys.ime.engine.PersonalWordStore
import com.pixelkeys.ime.engine.SwipePoint
import com.pixelkeys.ime.haptics.HapticController
import com.pixelkeys.ime.ime.TextTargetAdapter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AiRefineState(
    val isLoading: Boolean = false,
    val previewText: String? = null,
    val errorMessage: String? = null,
    /** Step 7: progress line while the on-device path works (model download / inference). */
    val statusMessage: String? = null,
    /**
     * Step 7: true when neither on-device AI nor a BYOK key can run — the
     * drawer then shows the single "On-device AI not supported on this
     * phone — add an API key in Settings" line with a Settings shortcut.
     */
    val onDeviceUnsupported: Boolean = false
)

/**
 * Step 3: why the first suggestion chip is special, so the board can
 * highlight it (accent + SemiBold) without guessing. PERSONAL_FREQUENT =
 * a learned word typed at least [PersonalLearning.FREQUENT_THRESHOLD]
 * times; NEXT_WORD_PREDICTION = the bar is showing Step 2 predictions
 * while composing is empty.
 */
enum class TopSuggestionKind {
    NONE,
    PERSONAL_FREQUENT,
    NEXT_WORD_PREDICTION
}

data class KeyboardUiState(
    val layer: KeyboardLayer = KeyboardLayer.ALPHA,
    val shiftState: ShiftState = ShiftState.OFF,
    val activeDrawer: UtilityDrawer = UtilityDrawer.NONE,
    val composingWord: String = "",
    val suggestions: List<String> = emptyList(),
    val topSuggestionKind: TopSuggestionKind = TopSuggestionKind.NONE,
    val pendingAutoCorrection: String? = null,
    val isTrackpadMode: Boolean = false,
    val swipePoints: List<SwipePoint> = emptyList(),
    val userWords: List<String> = emptyList(),
    val aiRefine: AiRefineState = AiRefineState()
)

private data class SuggestionCacheKey(
    val composing: String,
    val lang: InputLanguage,
    val autocorrectEnabled: Boolean,
    val userWordsVersion: Int,
    val learningVersion: Int
)

private data class CachedSuggestionOutput(
    val displayComposing: String,
    val suggestions: List<String>,
    val autoCorrection: String?
)

private data class SuggestionRequest(
    val epoch: Long,
    val composing: String,
    val displayComposing: String,
    val lang: InputLanguage,
    val userWords: List<String>,
    val autocorrectEnabled: Boolean,
    val userWordFrequencies: Map<String, Int>,
    val suppressedCorrections: Set<String>,
    val cacheKey: SuggestionCacheKey
)

class KeyboardController(
    private val scope: CoroutineScope,
    private val prefsRepo: PreferencesRepository,
    private val hapticController: HapticController,
    private var target: TextTargetAdapter,
    private val suggestionDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val learning: PersonalLearning = PersonalLearning(),
    private val personalWordStore: PersonalWordStore? = null
) {
    private val _uiState = MutableStateFlow(KeyboardUiState())
    val uiState: StateFlow<KeyboardUiState> = _uiState.asStateFlow()

    private var currentPrefs = KeyboardPreferences()
    private var lastShiftTapMs = 0L
    private var trackpadAccumulatedPx = 0f
    private var userWordsVersion = 0
    private var suggestionEpoch = 0L
    private var suggestionsReadyEpoch = 0L
    // Step 2: last word committed with a trailing space, kept as the
    // next-word prediction key. Session-only; resetSession clears it.
    private var lastCommittedWord: String? = null
    // Step 3: bumped whenever learning state that feeds ranking changes, so
    // cached suggestion output never serves a stale personal ranking.
    private var learningVersion = 0
    private var loadedUserWordsLanguage: InputLanguage? = null

    /** An autocorrection the user may be about to undo (see handleBackspace). */
    private data class CorrectionUndo(
        val original: String,
        val corrected: String,
        var deletesRemaining: Int
    )

    private var pendingCorrectionUndo: CorrectionUndo? = null

    /** Original word whose retype (after a full undo) records a suppression. */
    private var retypeOriginal: String? = null
    private var suggestionWorkerJob: Job? = null
    private val suggestionChannel = Channel<SuggestionRequest>(Channel.CONFLATED)

    private val suggestionCache = object : LinkedHashMap<SuggestionCacheKey, CachedSuggestionOutput>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SuggestionCacheKey, CachedSuggestionOutput>?): Boolean =
            size > 32
    }

    fun updateTarget(newTarget: TextTargetAdapter) {
        target = newTarget
    }

    fun updatePreferences(prefs: KeyboardPreferences) {
        currentPrefs = prefs
        // Step 3: the Settings toggle gates every learning write.
        learning.enabled = prefs.learningEnabled
        maybeLoadUserWords()
    }

    /**
     * Step 3: loads the top-200 learned words for the active language from
     * Room in the background, seeds the tracker, and feeds the words to the
     * engines through [updateUserWords]. Runs once per language change;
     * typing never waits on it.
     */
    private fun maybeLoadUserWords() {
        val store = personalWordStore ?: return
        val lang = currentPrefs.activeLanguage
        if (lang == loadedUserWordsLanguage) return
        loadedUserWordsLanguage = lang
        scope.launch(Dispatchers.IO) {
            val persisted = runCatching { store.loadTopWords(lang.name) }
                .getOrDefault(emptyList())
            learning.loadPersisted(lang.name, persisted)
            refreshUserWordsFromTracker()
        }
    }

    /** Pushes the tracker's top words for the active language into the UI state. */
    private fun refreshUserWordsFromTracker() {
        updateUserWords(learning.topWords(currentPrefs.activeLanguage.name))
    }

    /** Persists drained learning batches on IO; never blocks a keystroke. */
    private fun flushLearning() {
        val store = personalWordStore ?: run {
            learning.drainPending()
            return
        }
        val batch = learning.drainPending()
        if (batch.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            runCatching { store.upsertAll(batch) }
        }
    }

    private fun maybeFlushLearning() {
        if (learning.pendingCount() >= FLUSH_EVERY_COMMITS) flushLearning()
    }

    /**
     * Step 3: records a word the user committed as typed (space/enter, or
     * its own chip). Refreshes the engine-facing word list when the
     * tracker's ranking state actually changed.
     */
    private fun recordTypedCommit(word: String, language: InputLanguage) {
        val previous = lastCommittedWord
        if (learning.recordCommit(word, language.name, previousWord = previous)) {
            learningVersion++
            if (language == currentPrefs.activeLanguage) refreshUserWordsFromTracker()
        }
        maybeFlushLearning()
    }

    fun updateUserWords(words: List<String>) {
        if (words != _uiState.value.userWords) {
            userWordsVersion++
            synchronized(suggestionCache) {
                suggestionCache.clear()
            }
            _uiState.update { it.copy(userWords = words) }
        }
    }

    fun resetSession() {
        trackpadAccumulatedPx = 0f
        lastCommittedWord = null
        // Step 3: a new input session starts (the two-session new-word rule
        // counts these), the previous session's pending learning is flushed,
        // and any half-finished autocorrect-undo watch is dropped.
        learning.beginSession()
        flushLearning()
        pendingCorrectionUndo = null
        retypeOriginal = null
        // Learned words may have been cleared from Settings meanwhile.
        refreshUserWordsFromTracker()
        suggestionEpoch++
        suggestionsReadyEpoch = suggestionEpoch
        _uiState.update {
            it.copy(
                composingWord = "",
                suggestions = emptyList(),
                topSuggestionKind = TopSuggestionKind.NONE,
                pendingAutoCorrection = null,
                isTrackpadMode = false,
                swipePoints = emptyList(),
                shiftState = ShiftState.OFF,
                activeDrawer = UtilityDrawer.NONE
            )
        }
    }

    /**
     * Step 5: key haptics (and the click sound) fire on touch DOWN from
     * the grid's touch handler, not on tap-up — see
     * [com.pixelkeys.ime.haptics.HapticController.performKeyDown]. Also
     * (re)arms the backspace-repeat first-tick haptic for this press.
     */
    fun onKeyDownHaptic(key: KeySpec, view: android.view.View?) {
        if (key.type == KeyType.BACKSPACE) backspaceTicksThisPress = 0
        hapticController.performKeyDown(
            view = view,
            durationMs = currentPrefs.hapticStrengthMs,
            style = currentPrefs.hapticStyle,
            soundEnabled = currentPrefs.soundEnabled
        )
    }

    fun onKeyTap(key: KeySpec) {
        // Step 5: no haptic call here — it moved to touch-down
        // (onKeyDownHaptic); calling it here as well would double-buzz.
        when (key.type) {
            KeyType.CHAR -> handleCharInput(key.output)
            KeyType.SHIFT -> handleShiftTap()
            KeyType.BACKSPACE -> handleBackspace()
            KeyType.SYMBOLS -> handleSymbolsToggle(key.id)
            KeyType.EMOJI -> openDrawer(UtilityDrawer.EMOJI_KAOMOJI)
            KeyType.LANGUAGE -> handleLanguageCycle()
            KeyType.SPACE -> handleSpaceTap()
            KeyType.ACTION -> handleActionTap()
        }
    }

    // Step 4: next-letter priors for touch prediction, cached per
    // composing prefix (the prefix changes on nearly every keystroke, but
    // a touch-down never needs a fresher map than the last keystroke's).
    private var cachedPriorPrefix: String? = null
    private var cachedPriors: Map<Char, Float> = emptyMap()

    /** Priors for the letter most likely to follow the current composing
     *  prefix; empty when nothing is composing (the provider then yields
     *  the first-letter distribution). Called from the board's touch-down
     *  path only. */
    fun nextLetterPriors(): Map<Char, Float> {
        val composing = _uiState.value.composingWord
        val prefix = composing.takeLastWhile { it.isLetter() }.lowercase()
        if (prefix != cachedPriorPrefix) {
            cachedPriors = EnglishEngine.nextLetterPriors(prefix)
            cachedPriorPrefix = prefix
        }
        return cachedPriors
    }

    fun onSecondaryCharTap(secondaryChar: String) {
        // Step 5: no haptic here either — this press already buzzed on
        // touch-down; a second buzz on the secondary commit would double.
        commitPendingComposing()
        target.commitText(secondaryChar)
    }

    /** Step 5: ticks seen for the current backspace hold. */
    private var backspaceTicksThisPress: Int = 0

    fun onBackspaceRepeatTick() {
        // Step 5: haptic on the FIRST repeat tick only (it confirms the
        // auto-repeat started) — not on every 45 ms tick.
        if (backspaceTicksThisPress == 0) {
            hapticController.performKeyPress(
                durationMs = (currentPrefs.hapticStrengthMs / 2).coerceAtLeast(6),
                style = currentPrefs.hapticStyle,
                soundEnabled = false
            )
        }
        backspaceTicksThisPress++
        handleBackspace()
    }

    private fun handleCharInput(charText: String) {
        val lang = currentPrefs.activeLanguage
        if (_uiState.value.layer == KeyboardLayer.ALPHA &&
            (lang == InputLanguage.EN_US || lang == InputLanguage.AVRO_BN) &&
            charText.length == 1 &&
            charText[0].isLetter()
        ) {
            // Step 3: typing on means the user is not undoing the last
            // autocorrection; if they are retyping it, the watch survives
            // only while the new composing stays a prefix of the original.
            pendingCorrectionUndo = null
            val retype = retypeOriginal
            val newComposing = _uiState.value.composingWord + charText
            if (retype != null && !retype.lowercase().startsWith(newComposing.lowercase())) {
                retypeOriginal = null
            }
            applyComposingWord(newComposing, lang, clearShiftOnce = true)
        } else {
            val hadComposing = _uiState.value.composingWord.isNotEmpty()
            commitPendingComposing()
            target.commitText(charText)
            if (!hadComposing) {
                // A digit/punctuation committed straight into the target ends
                // the word context: drop next-word predictions with it.
                lastCommittedWord = null
                pendingCorrectionUndo = null
                retypeOriginal = null
                if (_uiState.value.suggestions.isNotEmpty()) {
                    _uiState.update {
                        it.copy(suggestions = emptyList(), topSuggestionKind = TopSuggestionKind.NONE)
                    }
                }
            }
            if (_uiState.value.shiftState == ShiftState.ONCE) {
                _uiState.update { it.copy(shiftState = ShiftState.OFF) }
            }
        }
    }

    private fun handleShiftTap() {
        val now = System.currentTimeMillis()
        val next = when (_uiState.value.shiftState) {
            ShiftState.OFF -> ShiftState.ONCE
            ShiftState.ONCE -> if (now - lastShiftTapMs < 350L) ShiftState.CAPS_LOCK else ShiftState.OFF
            ShiftState.CAPS_LOCK -> ShiftState.OFF
        }
        lastShiftTapMs = now
        _uiState.update { it.copy(shiftState = next) }
    }

    private fun handleBackspace() {
        val composing = _uiState.value.composingWord
        if (composing.isNotEmpty()) {
            val trimmed = composing.dropLast(1)
            if (trimmed.isEmpty()) {
                suggestionEpoch++
                suggestionsReadyEpoch = suggestionEpoch
                target.setComposingText("")
                target.finishComposingText()
                // Step 2: composing backspaced to empty — the word before it
                // in this session becomes the prediction context again.
                val predictions = predictionsFor(lastCommittedWord)
                _uiState.update {
                    it.copy(
                        composingWord = "",
                        suggestions = predictions,
                        topSuggestionKind = predictionKind(predictions),
                        pendingAutoCorrection = null
                    )
                }
            } else {
                applyComposingWord(trimmed, currentPrefs.activeLanguage, clearShiftOnce = false)
            }
        } else {
            // Step 3: count deletes against a just-applied autocorrection —
            // deleting the whole corrected word (+ its space) arms the
            // retype watch for the original word.
            val undo = pendingCorrectionUndo
            if (undo != null) {
                undo.deletesRemaining--
                if (undo.deletesRemaining <= 0) {
                    retypeOriginal = undo.original
                    pendingCorrectionUndo = null
                }
            }
            // Deleting text already in the target: its new last word cannot be
            // read back through TextTargetAdapter, so do not guess from stale
            // session state — clear the prediction context instead.
            lastCommittedWord = null
            if (_uiState.value.suggestions.isNotEmpty()) {
                _uiState.update {
                    it.copy(suggestions = emptyList(), topSuggestionKind = TopSuggestionKind.NONE)
                }
            }
            target.deleteBackward(1)
        }
    }

    private fun handleSymbolsToggle(keyId: String) {
        _uiState.update { state ->
            val nextLayer = when {
                keyId == "sym_page" && state.layer == KeyboardLayer.SYMBOLS_1 -> KeyboardLayer.SYMBOLS_2
                keyId == "sym_page" && state.layer == KeyboardLayer.SYMBOLS_2 -> KeyboardLayer.SYMBOLS_1
                state.layer == KeyboardLayer.ALPHA -> KeyboardLayer.SYMBOLS_1
                else -> KeyboardLayer.ALPHA
            }
            state.copy(layer = nextLayer)
        }
    }

    private fun handleLanguageCycle() {
        commitPendingComposing()
        scope.launch {
            prefsRepo.cycleLanguage(currentPrefs.activeLanguage)
        }
    }

    private fun handleSpaceTap() {
        val state = _uiState.value
        val composing = state.composingWord
        if (composing.isNotEmpty()) {
            val lang = currentPrefs.activeLanguage
            val suggestionsCurrent = suggestionsReadyEpoch == suggestionEpoch
            // Step 3: the user deleted an autocorrection and retyped the
            // original word — it commits exactly as typed, never corrected.
            val isRetypedOriginal = lang == InputLanguage.EN_US &&
                retypeOriginal != null &&
                composing.equals(retypeOriginal, ignoreCase = true)
            val toCommit = when (lang) {
                InputLanguage.AVRO_BN -> {
                    if (suggestionsCurrent) {
                        state.suggestions.firstOrNull() ?: AvroPhoneticEngine.transliterate(composing)
                    } else {
                        val key = SuggestionCacheKey(
                            composing, lang, currentPrefs.autocorrectEnabled,
                            userWordsVersion, learningVersion
                        )
                        val cached = synchronized(suggestionCache) { suggestionCache[key] }
                        cached?.suggestions?.firstOrNull()
                            ?: AvroPhoneticEngine.getCandidates(composing).firstOrNull()
                            ?: AvroPhoneticEngine.transliterate(composing)
                    }
                }
                InputLanguage.EN_US -> if (currentPrefs.autocorrectEnabled && suggestionsCurrent && !isRetypedOriginal) {
                    state.pendingAutoCorrection ?: composing
                } else {
                    composing
                }
                InputLanguage.BENGALI_NATIVE -> composing
            }
            suggestionEpoch++
            suggestionsReadyEpoch = suggestionEpoch
            target.commitText("$toCommit ")

            // Step 3 learning: only words committed as typed are learned. An
            // autocorrection substitution is not learned — it arms the undo
            // watch instead, so a full delete + retype can suppress it.
            val wasAutoCorrected = lang == InputLanguage.EN_US && toCommit != composing
            if (wasAutoCorrected) {
                pendingCorrectionUndo = CorrectionUndo(
                    original = composing,
                    corrected = toCommit,
                    deletesRemaining = toCommit.length + 1
                )
            } else {
                pendingCorrectionUndo = null
                if (isRetypedOriginal) {
                    learning.recordSuppressedCorrection(composing, lang.name)
                    learningVersion++
                }
                when (lang) {
                    InputLanguage.EN_US -> recordTypedCommit(composing, lang)
                    // Avro commits the transliterated Bangla word; that is
                    // the word its suggestion bar shows, so that is what learns.
                    InputLanguage.AVRO_BN -> recordTypedCommit(toCommit, lang)
                    InputLanguage.BENGALI_NATIVE -> recordTypedCommit(composing, lang)
                }
            }
            retypeOriginal = null

            // Step 2: the committed word becomes the next-word context; the
            // bar shows its predictions instead of going empty.
            lastCommittedWord = NextWordModel.normalize(toCommit).ifEmpty { null }
            val predictions = predictionsFor(lastCommittedWord)
            _uiState.update {
                it.copy(
                    composingWord = "",
                    suggestions = predictions,
                    topSuggestionKind = predictionKind(predictions),
                    pendingAutoCorrection = null
                )
            }
        } else {
            pendingCorrectionUndo = null
            target.commitText(" ")
        }
    }

    private fun handleActionTap() {
        // Step 3: an enter commit counts for learning just like a space
        // commit. commitPendingComposing never autocorrects, so the typed
        // word (or its Avro transliteration) is what was committed.
        val composing = _uiState.value.composingWord
        if (composing.isNotEmpty()) {
            when (currentPrefs.activeLanguage) {
                InputLanguage.AVRO_BN ->
                    recordTypedCommit(AvroPhoneticEngine.transliterate(composing), InputLanguage.AVRO_BN)
                else -> recordTypedCommit(composing, currentPrefs.activeLanguage)
            }
        }
        commitPendingComposing()
        target.performEditorAction()
    }

    fun onSuggestionSelected(word: String) {
        hapticController.performKeyPress(
            durationMs = currentPrefs.hapticStrengthMs,
            style = currentPrefs.hapticStyle,
            soundEnabled = currentPrefs.soundEnabled
        )
        // Step 3 learning: tapping the chip that IS the typed word (or a
        // next-word chip, when nothing is composing) is a normal commit; a
        // different chip is a correction — it only teaches the tracker when
        // the word is brand-new, which the tap explicitly confirms.
        val lang = currentPrefs.activeLanguage
        val composing = _uiState.value.composingWord
        when {
            composing.isEmpty() || word.equals(composing, ignoreCase = true) ->
                recordTypedCommit(word, lang)
            learning.recordChipSelection(word, lang.name) -> {
                learningVersion++
                if (lang == currentPrefs.activeLanguage) refreshUserWordsFromTracker()
                maybeFlushLearning()
            }
        }
        pendingCorrectionUndo = null
        retypeOriginal = null
        suggestionEpoch++
        suggestionsReadyEpoch = suggestionEpoch
        target.commitText("$word ")
        // Step 2: chain — the tapped word (composing suggestion or next-word
        // chip alike) becomes the context for the next predictions.
        lastCommittedWord = NextWordModel.normalize(word).ifEmpty { null }
        val predictions = predictionsFor(lastCommittedWord)
        _uiState.update {
            it.copy(
                composingWord = "",
                suggestions = predictions,
                topSuggestionKind = predictionKind(predictions),
                pendingAutoCorrection = null
            )
        }
    }

    fun commitTextDirectly(text: String) {
        commitPendingComposing()
        target.commitText(text)
    }

    private fun commitPendingComposing() {
        val composing = _uiState.value.composingWord
        if (composing.isNotEmpty()) {
            // Committed without a trailing space (language switch, editor
            // action, drawer commit...): the prediction context no longer
            // matches the text, so drop it rather than restore stale words.
            lastCommittedWord = null
            suggestionEpoch++
            suggestionsReadyEpoch = suggestionEpoch
            val text = if (currentPrefs.activeLanguage == InputLanguage.AVRO_BN) {
                AvroPhoneticEngine.transliterate(composing)
            } else {
                composing
            }
            target.commitText(text)
            _uiState.update {
                it.copy(
                    composingWord = "",
                    suggestions = emptyList(),
                    topSuggestionKind = TopSuggestionKind.NONE,
                    pendingAutoCorrection = null
                )
            }
        }
    }

    // ── AI Refine & Translate (Module 4) ──────────────────────────────────────

    /** Step 7: the in-flight refine call, so the drawer can cancel it. */
    private var aiRefineJob: Job? = null

    /**
     * Step 7: text immediately before the cursor (up to [maxChars]), used by
     * the AI Refine / Translate drawers to prefill their input box when the
     * user hasn't typed anything into it.
     */
    fun getTextBeforeCursor(maxChars: Int): String = target.getTextBeforeCursor(maxChars)

    /**
     * Initiates an AI refinement/translation of the given [text].
     * Result is stored in [KeyboardUiState.aiRefine] for the UI to display
     * in the inline preview bar. Call [commitAiRefineResult] or [discardAiRefineResult]
     * to act on it.
     *
     * Step 7 routing: when the user has configured a BYOK key (or a custom
     * endpoint), the cloud provider handles the request exactly as before.
     * With no key, the on-device path is the default: ML Kit Translate for
     * TRANSLATE, Gemini Nano for the tone modes, and the local Avro
     * transliteration as the Clean Bangla fallback. When nothing can run,
     * the state flags [AiRefineState.onDeviceUnsupported] so the drawer
     * shows the one clear instruction instead of failing silently.
     */
    fun requestAiRefine(text: String, mode: AiRepository.ToneMode) {
        if (text.isBlank()) return
        aiRefineJob?.cancel()
        _uiState.update { it.copy(aiRefine = AiRefineState(isLoading = true)) }
        aiRefineJob = scope.launch {
            val outcome = runAiRefine(text, mode)
            if (!isActive) return@launch
            _uiState.update { state -> state.copy(aiRefine = outcome) }
        }
    }

    /** Step 7: cancels the in-flight refine call and clears the loading state. */
    fun cancelAiRefine() {
        aiRefineJob?.cancel()
        aiRefineJob = null
        _uiState.update { it.copy(aiRefine = AiRefineState()) }
    }

    private suspend fun runAiRefine(text: String, mode: AiRepository.ToneMode): AiRefineState {
        val hasByokKey = currentPrefs.apiKeyFor().isNotBlank() ||
            currentPrefs.aiProvider == AiProvider.CUSTOM
        if (hasByokKey) {
            val result = AiRepository.refineText(
                text = text,
                mode = mode,
                prefs = currentPrefs
            )
            return AiRefineState(
                previewText = result.getOrNull(),
                errorMessage = result.exceptionOrNull()?.message
            )
        }

        // No key configured → on-device is the default path.
        val result = OnDeviceAi.refine(text, mode) { status -> updateAiRefineStatus(status) }
        return when {
            result.isSuccess -> AiRefineState(previewText = result.getOrNull())
            result.exceptionOrNull() is OnDeviceAi.UnavailableException -> {
                if (mode == AiRepository.ToneMode.CLEAN_BANGLA) {
                    // Best-effort local fallback: Avro transliteration.
                    AiRefineState(previewText = OnDeviceAi.cleanBanglaFallback(text))
                } else {
                    AiRefineState(onDeviceUnsupported = true)
                }
            }
            else -> AiRefineState(
                errorMessage = result.exceptionOrNull()?.message ?: "On-device AI failed."
            )
        }
    }

    private fun updateAiRefineStatus(message: String) {
        _uiState.update { state ->
            if (state.aiRefine.isLoading) {
                state.copy(aiRefine = state.aiRefine.copy(statusMessage = message))
            } else {
                state
            }
        }
    }

    /**
     * Replaces the original text (of [originalLength] characters) with the
     * AI preview. Commits via InputConnection and closes the preview.
     *
     * Step 7: the original span is removed with ONE deleteBeforeCursor call
     * (a single deleteSurroundingText on a real InputConnection), not a
     * per-character delete loop.
     */
    fun commitAiRefineResult(originalLength: Int) {
        val preview = _uiState.value.aiRefine.previewText ?: return
        commitPendingComposing()
        // Step 7 (AI path) + Phase 5 (cost): ONE counted delete of exactly
        // the span that was refined — deleteBeforeCursor issues a single
        // deleteSurroundingText(originalLength, 0), so there is no
        // per-character delete loop and no per-character IPC check.
        if (originalLength > 0) target.deleteBeforeCursor(originalLength)
        target.commitText(preview)
        _uiState.update { it.copy(aiRefine = AiRefineState()) }
    }

    /** Dismisses the AI preview bar without modifying the text. */
    fun discardAiRefineResult() {
        _uiState.update { it.copy(aiRefine = AiRefineState()) }
    }

    // Spacebar Cursor Trackpad
    fun onTrackpadStart() {
        commitPendingComposing()
        trackpadAccumulatedPx = 0f
        hapticController.performTrackpadPulse()
        _uiState.update { it.copy(isTrackpadMode = true) }
    }

    fun onTrackpadDrag(deltaX: Float) {
        trackpadAccumulatedPx += deltaX
        val stepPx = 18f
        while (trackpadAccumulatedPx >= stepPx) {
            target.moveCursor(1)
            trackpadAccumulatedPx -= stepPx
        }
        while (trackpadAccumulatedPx <= -stepPx) {
            target.moveCursor(-1)
            trackpadAccumulatedPx += stepPx
        }
    }

    fun onTrackpadEnd() {
        trackpadAccumulatedPx = 0f
        _uiState.update { it.copy(isTrackpadMode = false) }
    }

    // Swipe Typing
    fun onSwipeUpdate(normalizedX: Float, normalizedY: Float) {
        if (!currentPrefs.swipeTypingEnabled || _uiState.value.layer != KeyboardLayer.ALPHA) return
        _uiState.update {
            it.copy(swipePoints = it.swipePoints + SwipePoint(normalizedX, normalizedY))
        }
    }

    fun onSwipeEnd() {
        val points = _uiState.value.swipePoints
        _uiState.update { it.copy(swipePoints = emptyList()) }
        if (points.size < 4 || currentPrefs.activeLanguage != InputLanguage.EN_US) return

        suggestionEpoch++
        suggestionsReadyEpoch = suggestionEpoch
        val decoded = EnglishEngine.decodeSwipe(points, _uiState.value.userWords)
        val best = decoded.firstOrNull() ?: return
        target.commitText("$best ")
        _uiState.update {
            it.copy(
                composingWord = "",
                suggestions = decoded,
                topSuggestionKind = personalKind(decoded),
                pendingAutoCorrection = null
            )
        }
    }

    // Utility Drawers
    fun toggleUtilityStrip() {
        _uiState.update {
            val next = if (it.activeDrawer == UtilityDrawer.NONE) UtilityDrawer.UTILITIES else UtilityDrawer.NONE
            it.copy(activeDrawer = next)
        }
    }

    fun openDrawer(drawer: UtilityDrawer) {
        _uiState.update {
            val next = if (it.activeDrawer == drawer) UtilityDrawer.NONE else drawer
            it.copy(activeDrawer = next)
        }
    }

    private fun applyComposingWord(
        newComposing: String,
        lang: InputLanguage,
        clearShiftOnce: Boolean
    ) {
        val autocorrect = currentPrefs.autocorrectEnabled
        val cacheKey = SuggestionCacheKey(newComposing, lang, autocorrect, userWordsVersion, learningVersion)
        val cached = synchronized(suggestionCache) { suggestionCache[cacheKey] }
        if (cached != null) {
            val epoch = ++suggestionEpoch
            suggestionsReadyEpoch = epoch
            target.setComposingText(cached.displayComposing)
            _uiState.update {
                it.copy(
                    composingWord = newComposing,
                    suggestions = cached.suggestions,
                    topSuggestionKind = personalKind(cached.suggestions),
                    pendingAutoCorrection = cached.autoCorrection,
                    shiftState = if (clearShiftOnce && it.shiftState == ShiftState.ONCE) ShiftState.OFF else it.shiftState
                )
            }
            return
        }

        val displayComposing = if (lang == InputLanguage.AVRO_BN) {
            AvroPhoneticEngine.transliterate(newComposing)
        } else {
            newComposing
        }
        // Commit composing text to InputConnection immediately; never block typing on suggestions.
        target.setComposingText(displayComposing)
        val epoch = ++suggestionEpoch
        val userWordsSnapshot = _uiState.value.userWords
        // Step 3: snapshot the ranking inputs (learned frequencies and
        // suppressed corrections) with the request, like userWords.
        val frequenciesSnapshot = if (lang == InputLanguage.EN_US) {
            learning.frequencyMap(lang.name)
        } else {
            emptyMap()
        }
        val suppressedSnapshot = if (lang == InputLanguage.EN_US) {
            learning.suppressedCorrections(lang.name)
        } else {
            emptySet()
        }
        _uiState.update {
            it.copy(
                composingWord = newComposing,
                topSuggestionKind = personalKind(it.suggestions),
                pendingAutoCorrection = null,
                shiftState = if (clearShiftOnce && it.shiftState == ShiftState.ONCE) ShiftState.OFF else it.shiftState
            )
        }
        ensureSuggestionWorker()
        suggestionChannel.trySend(
            SuggestionRequest(
                epoch = epoch,
                composing = newComposing,
                displayComposing = displayComposing,
                lang = lang,
                userWords = userWordsSnapshot,
                autocorrectEnabled = autocorrect,
                userWordFrequencies = frequenciesSnapshot,
                suppressedCorrections = suppressedSnapshot,
                cacheKey = cacheKey
            )
        )
    }

    private fun ensureSuggestionWorker() {
        if (suggestionWorkerJob?.isActive == true) return
        suggestionWorkerJob = scope.launch {
            for (req in suggestionChannel) {
                val (newSuggestions, autoCorrection) = withContext(suggestionDispatcher) {
                    computeSuggestions(
                        req.composing, req.lang, req.userWords, req.autocorrectEnabled,
                        req.userWordFrequencies, req.suppressedCorrections
                    )
                }
                if (req.epoch != suggestionEpoch ||
                    _uiState.value.composingWord != req.composing ||
                    currentPrefs.activeLanguage != req.lang
                ) {
                    continue
                }
                synchronized(suggestionCache) {
                    suggestionCache[req.cacheKey] = CachedSuggestionOutput(
                        displayComposing = req.displayComposing,
                        suggestions = newSuggestions,
                        autoCorrection = autoCorrection
                    )
                }
                suggestionsReadyEpoch = req.epoch
                _uiState.update {
                    it.copy(
                        suggestions = newSuggestions,
                        topSuggestionKind = personalKind(newSuggestions),
                        pendingAutoCorrection = autoCorrection
                    )
                }
            }
        }
    }

    /**
     * Step 2: next-word predictions for the suggestion bar while composing is
     * empty. Synchronous on purpose: [NextWordModel.predict] is a map hit
     * (plus the Step 3 personal hook), never a scan, so it does not need the
     * suggestion worker channel. Max 3 chips, same as composing suggestions.
     */
    private fun predictionsFor(word: String?): List<String> {
        if (word.isNullOrEmpty()) return emptyList()
        return NextWordModel.predict(word, limit = 3)
    }

    /**
     * Step 3: highlight reason for composing-mode suggestions — the first
     * chip is a personal word typed at least [PersonalLearning.FREQUENT_THRESHOLD]
     * times. (Prediction bars use [predictionKind] instead.)
     */
    private fun personalKind(suggestions: List<String>): TopSuggestionKind {
        val first = suggestions.firstOrNull() ?: return TopSuggestionKind.NONE
        val frequency = learning.frequencyOf(first, currentPrefs.activeLanguage.name)
        return if (frequency >= PersonalLearning.FREQUENT_THRESHOLD) {
            TopSuggestionKind.PERSONAL_FREQUENT
        } else {
            TopSuggestionKind.NONE
        }
    }

    /** Step 3: highlight reason for Step 2 next-word prediction bars. */
    private fun predictionKind(predictions: List<String>): TopSuggestionKind =
        if (predictions.isEmpty()) TopSuggestionKind.NONE else TopSuggestionKind.NEXT_WORD_PREDICTION

    private fun computeSuggestions(
        composing: String,
        lang: InputLanguage,
        userWords: List<String>,
        autocorrectEnabled: Boolean,
        userWordFrequencies: Map<String, Int> = emptyMap(),
        suppressedCorrections: Set<String> = emptySet()
    ): Pair<List<String>, String?> {
        return when (lang) {
            InputLanguage.EN_US -> {
                val res = EnglishEngine.suggestWithAutocorrect(
                    composing = composing,
                    userWords = userWords,
                    autocorrectEnabled = autocorrectEnabled,
                    userWordFrequencies = userWordFrequencies,
                    suppressedCorrections = suppressedCorrections
                )
                res.suggestions to res.autoCorrection
            }
            InputLanguage.AVRO_BN -> {
                val avroCandidates = AvroPhoneticEngine.getCandidates(composing)
                val fuzzyCandidates = BanglaFuzzyDictionary.getInstance().lookup(composing, maxResults = 5)
                val merged = LinkedHashSet<String>()
                merged.addAll(avroCandidates)
                merged.addAll(fuzzyCandidates)
                merged.take(5).toList() to null
            }
            InputLanguage.BENGALI_NATIVE -> emptyList<String>() to null
        }
    }

    private companion object {
        /** Step 3: pending learning is flushed to Room at most every 5 commits (and on session end). */
        const val FLUSH_EVERY_COMMITS = 5
    }
}
