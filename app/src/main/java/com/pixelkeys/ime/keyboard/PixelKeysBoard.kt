package com.pixelkeys.ime.keyboard

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import com.pixelkeys.ime.ui.PixelKeysIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.pixelkeys.ime.data.local.ClipboardDao
import com.pixelkeys.ime.data.local.ClipboardItemEntity
import com.pixelkeys.ime.data.local.ClipboardSyncManager
import com.pixelkeys.ime.data.prefs.InputLanguage
import com.pixelkeys.ime.data.prefs.KeyboardPreferences
import com.pixelkeys.ime.data.prefs.OneHandedMode
import com.pixelkeys.ime.data.prefs.PreferencesRepository
import com.pixelkeys.ime.engine.VoiceTypingController
import com.pixelkeys.ime.theme.DotMatrixText
import com.pixelkeys.ime.theme.KeyboardThemeSpec
import com.pixelkeys.ime.theme.contrastTextOn
import kotlinx.coroutines.delay

@Composable
fun PixelKeysBoard(
    controller: KeyboardController,
    prefs: KeyboardPreferences,
    prefsRepo: PreferencesRepository,
    theme: KeyboardThemeSpec,
    clipboardDao: ClipboardDao,
    clipboardSyncManager: ClipboardSyncManager,
    voiceController: VoiceTypingController,
    modifier: Modifier = Modifier
) {
    // Phase 4: the board used to split uiState into six separate
    // map + distinctUntilChanged flows (plus a seventh, aiRefine, whose
    // value was never even read here), each with its own collector and
    // derived-flow allocation. The controller's StateFlow already
    // conflates unchanged states via data-class equality, and Phase 3A's
    // stable theme/model types keep recomposition scoped to the fields
    // that actually changed — so the board now collects the single
    // uiState flow and reads the fields it needs.
    val uiState by controller.uiState.collectAsState()
    val suggestions = uiState.suggestions
    // Step 3: the controller marks WHY the first chip is special (frequent
    // personal word or next-word prediction); the bar just renders it.
    val topSuggestionKind = uiState.topSuggestionKind
    val activeDrawer = uiState.activeDrawer
    val layer = uiState.layer
    val shiftState = uiState.shiftState
    val isTrackpadMode = uiState.isTrackpadMode

    // Phase 4: clipboard history is queried only while the clipboard
    // drawer is open — previously the IME collected observeAll() for the
    // whole lifetime of the input view, opening Room on every keyboard
    // start even if the drawer was never opened. The last loaded items
    // are kept (not cleared) when the drawer closes, so the close
    // animation renders exactly what it did before; only the query stops.
    var clipboardItems by remember { mutableStateOf<List<ClipboardItemEntity>>(emptyList()) }
    LaunchedEffect(activeDrawer, clipboardDao) {
        if (activeDrawer == UtilityDrawer.CLIPBOARD) {
            clipboardDao.observeAll().collect { clipboardItems = it }
        }
    }

    val rows = remember(prefs.activeLanguage, layer, shiftState, prefs.showNumberRow, prefs.showEmojiKey) {
        KeyboardLayouts.getRows(
            language = prefs.activeLanguage,
            layer = layer,
            shiftState = shiftState,
            showNumberRow = prefs.showNumberRow,
            showEmojiKey = prefs.showEmojiKey
        )
    }

    // Step 8: ResizeDrawer live preview without per-tick persistence.
    // While the resize drawer is open its sliders report drag values
    // here (and persist only on release — Step 8 item 4); the grid
    // renders the override until the persisted value catches up. An
    // override clears the moment prefs reach it, or when the drawer
    // closes, so the rendered size never jumps.
    var resizeHeightOverride by remember { mutableStateOf<Float?>(null) }
    var resizeFontOverride by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(prefs.heightScale) {
        if (resizeHeightOverride == prefs.heightScale) resizeHeightOverride = null
    }
    LaunchedEffect(prefs.keyFontSizeSp) {
        if (resizeFontOverride == prefs.keyFontSizeSp) resizeFontOverride = null
    }
    LaunchedEffect(activeDrawer) {
        if (activeDrawer != UtilityDrawer.RESIZE) {
            resizeHeightOverride = null
            resizeFontOverride = null
        }
    }

    val boardWidthFraction = if (prefs.oneHandedMode == OneHandedMode.NONE) 1f else 0.86f
    val boardAlignment = when (prefs.oneHandedMode) {
        OneHandedMode.LEFT -> Alignment.CenterStart
        OneHandedMode.RIGHT -> Alignment.CenterEnd
        OneHandedMode.NONE -> Alignment.Center
    }

    val previewHolder = remember { KeyPreviewHolder() }

    // Step 4: touch prediction calibration. The holder lives here; the
    // grid records confident-tap samples into it and bumps the version,
    // and persistence to DataStore is debounced so a burst of typing
    // writes at most once per pause. The persisted string is loaded back
    // whenever it changes (including Settings → Reset).
    val touchCalibration = remember { TouchCalibration() }
    LaunchedEffect(prefs.touchCalibrationData) {
        touchCalibration.loadFrom(prefs.touchCalibrationData)
    }
    var touchCalibVersion by remember { mutableStateOf(0) }
    LaunchedEffect(touchCalibVersion) {
        if (touchCalibVersion > 0) {
            delay(1500)
            prefsRepo.setTouchCalibrationData(touchCalibration.encode())
        }
    }
    // Linguistic priors apply only on the ALPHA layer in English/Avro
    // (the composing prefix is Latin there); every other layer/language
    // gets spatial-only prediction.
    val useLinguisticPriors = layer == KeyboardLayer.ALPHA &&
        (prefs.activeLanguage == InputLanguage.EN_US ||
            prefs.activeLanguage == InputLanguage.AVRO_BN)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(theme.boardBackground)
            .padding(bottom = 8.dp)
            .onGloballyPositioned { previewHolder.rootCoords = it },
        contentAlignment = boardAlignment
    ) {
        Column(modifier = Modifier.fillMaxWidth(boardWidthFraction)) {
            TopSuggestionBar(
                theme = theme,
                suggestions = suggestions,
                highlightFirst = topSuggestionKind != TopSuggestionKind.NONE,
                isDrawerOpen = activeDrawer != UtilityDrawer.NONE,
                onToggleUtility = { controller.toggleUtilityStrip() },
                onSuggestionClick = { controller.onSuggestionSelected(it) },
                onClipboardClick = { controller.openDrawer(UtilityDrawer.CLIPBOARD) }
            )

            AnimatedContent(targetState = activeDrawer, label = "drawer_anim") { drawer ->
                when (drawer) {
                    UtilityDrawer.NONE -> Spacer(Modifier.height(0.dp))
                    UtilityDrawer.UTILITIES -> UtilityStripDrawer(theme, prefs, prefsRepo, controller)
                    UtilityDrawer.EMOJI_KAOMOJI -> EmojiKaomojiDrawer(theme) {
                        controller.commitTextDirectly(it)
                    }
                    UtilityDrawer.CLIPBOARD -> ClipboardDrawer(
                        theme = theme,
                        items = clipboardItems,
                        clipboardDao = clipboardDao,
                        clipboardSyncManager = clipboardSyncManager
                    ) {
                        controller.commitTextDirectly(it)
                    }
                    UtilityDrawer.RESIZE -> ResizeDrawer(
                        theme = theme,
                        prefs = prefs,
                        prefsRepo = prefsRepo,
                        onHeightPreview = { resizeHeightOverride = it },
                        onFontPreview = { resizeFontOverride = it }
                    )
                    UtilityDrawer.VOICE -> VoiceDrawer(theme, prefs, voiceController)
                    UtilityDrawer.TRANSLATE -> TranslateDrawer(
                        theme = theme,
                        prefs = prefs,
                        // Step 7: before-cursor prefill for the Translate
                        // drawer (one-line wiring; key grid untouched).
                        textBeforeCursorProvider = { controller.getTextBeforeCursor(500) }
                    ) {
                        controller.commitTextDirectly(it)
                    }
                    UtilityDrawer.AI_REFINE -> AiRefineDrawer(
                        theme = theme,
                        prefs = prefs,
                        controller = controller
                    )
                }
            }

            val keyHeight = (54f * (resizeHeightOverride ?: prefs.heightScale)).dp

            // Phase 3B: the whole key grid is one Canvas with one gesture
            // handler (CanvasKeyGrid) instead of a Row/Column tree of
            // per-key composables. The container keeps the old key Column's
            // exact padding, so grid coordinates line up with the geometry
            // the Rows produced.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 5.dp, vertical = 4.dp)
            ) {
                CanvasKeyGrid(
                    rows = rows,
                    theme = theme,
                    keyFontSizeSp = resizeFontOverride ?: prefs.keyFontSizeSp,
                    keyHeight = keyHeight,
                    isTrackpadMode = isTrackpadMode,
                    shiftState = shiftState,
                    previewHolder = previewHolder,
                    onTap = { controller.onKeyTap(it) },
                    onSecondaryTap = { controller.onSecondaryCharTap(it) },
                    onBackspaceRepeatTick = { controller.onBackspaceRepeatTick() },
                    onTrackpadStart = { controller.onTrackpadStart() },
                    onTrackpadDrag = { controller.onTrackpadDrag(it) },
                    onTrackpadEnd = { controller.onTrackpadEnd() },
                    modifier = Modifier.fillMaxWidth(),
                    touchPredictionEnabled = prefs.smartTouchTargetsEnabled,
                    touchCalibration = touchCalibration,
                    touchPriorsProvider = if (useLinguisticPriors) {
                        { controller.nextLetterPriors() }
                    } else {
                        null
                    },
                    onTouchCalibrationSample = { touchCalibVersion++ },
                    onKeyDown = { key, view -> controller.onKeyDownHaptic(key, view) },
                    // Step 8: swipe typing. The grid only starts a glide
                    // under exactly the conditions the controller itself
                    // enforces (toggle on, ALPHA layer, EN_US) — the
                    // controller re-checks them in onSwipeUpdate /
                    // onSwipeEnd, so the two can never disagree.
                    swipeEnabled = prefs.swipeTypingEnabled &&
                        layer == KeyboardLayer.ALPHA &&
                        prefs.activeLanguage == InputLanguage.EN_US,
                    onSwipeUpdate = { x, y -> controller.onSwipeUpdate(x, y) },
                    onSwipeEnd = { controller.onSwipeEnd() }
                )
            }
        }

        // Zero-lag Compose key preview bubble, in its own overlay composable
        // so showing/hiding it never recomposes the board above.
        KeyPreviewOverlay(holder = previewHolder, theme = theme)
    }
}

@Composable
private fun BoxScope.KeyPreviewOverlay(
    holder: KeyPreviewHolder,
    theme: KeyboardThemeSpec
) {
    val preview = holder.activePreview ?: return
    val density = LocalDensity.current
    val bubbleW = 46.dp
    val bubbleH = 46.dp
    val bubbleWPx = with(density) { bubbleW.roundToPx() }
    val bubbleHPx = with(density) { bubbleH.roundToPx() }
    val gapPx = with(density) { 4.dp.roundToPx() }
    val rootW = holder.rootCoords?.size?.width ?: 1080
    val offsetX = (preview.centerX - bubbleWPx / 2).coerceIn(4, (rootW - bubbleWPx - 4).coerceAtLeast(4))
    val offsetY = (preview.topY - bubbleHPx - gapPx).coerceAtLeast(2)

    Box(
        modifier = Modifier
            .align(Alignment.TopStart)
            .offset { IntOffset(offsetX, offsetY) }
            .zIndex(20f)
            .size(width = bubbleW, height = bubbleH)
            .shadow(6.dp, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .background(if (preview.isSecondary) theme.accentColor else theme.keySurface)
            .border(1.5.dp, theme.accentColor, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center
    ) {
        DotMatrixText(
            text = preview.text,
            color = if (preview.isSecondary) contrastTextOn(theme.accentColor) else theme.keyText,
            fontSize = 22.sp,
            typographyStyle = theme.typographyStyle,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun TopSuggestionBar(
    theme: KeyboardThemeSpec,
    suggestions: List<String>,
    highlightFirst: Boolean = false,
    isDrawerOpen: Boolean,
    onToggleUtility: () -> Unit,
    onSuggestionClick: (String) -> Unit,
    onClipboardClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .background(theme.boardBackground)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onToggleUtility, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = if (isDrawerOpen) PixelKeysIcons.GridView else PixelKeysIcons.ChevronRight,
                contentDescription = "Utilities",
                tint = if (isDrawerOpen) theme.accentColor else theme.secondaryText,
                modifier = Modifier.size(20.dp)
            )
        }

        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (suggestions.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    DotMatrixText(
                        text = "• • •",
                        color = theme.secondaryText.copy(alpha = 0.55f),
                        fontSize = 12.sp,
                        typographyStyle = theme.typographyStyle
                    )
                }
            } else {
                suggestions.take(3).forEachIndexed { index, word ->
                    if (index > 0) {
                        Box(
                            modifier = Modifier
                                .width(1.5.dp)
                                .height(16.dp)
                                .background(theme.suggestionDividerColor)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onSuggestionClick(word) }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        DotMatrixText(
                            text = word,
                            // Step 3: a frequent personal word or a next-word
                            // prediction in the top slot renders in the theme
                            // accent color (SemiBold, as the top chip already
                            // was). Size and layout are unchanged.
                            color = when {
                                index == 0 && highlightFirst -> theme.accentColor
                                index == 0 -> theme.keyText
                                else -> theme.secondaryText
                            },
                            fontSize = 13.sp,
                            typographyStyle = theme.typographyStyle,
                            fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        IconButton(onClick = onClipboardClick, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = PixelKeysIcons.ContentPaste,
                contentDescription = "Clipboard",
                tint = theme.secondaryText,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

