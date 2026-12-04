package com.pixelkeys.ime.keyboard

import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import com.pixelkeys.ime.ui.PixelKeysIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixelkeys.ime.MainActivity
import com.pixelkeys.ime.ai.AiRepository
import com.pixelkeys.ime.ai.OnDeviceAi
import com.pixelkeys.ime.data.local.ClipboardDao
import com.pixelkeys.ime.data.local.ClipboardItemEntity
import com.pixelkeys.ime.data.local.ClipboardSyncManager
import com.pixelkeys.ime.data.local.DataStoreEmojiRecentsStore
import com.pixelkeys.ime.data.local.EmojiRecentsTracker
import com.pixelkeys.ime.data.prefs.AiProvider
import com.pixelkeys.ime.data.prefs.InputLanguage
import com.pixelkeys.ime.data.prefs.KeyboardPreferences
import com.pixelkeys.ime.data.prefs.OneHandedMode
import com.pixelkeys.ime.data.prefs.PreferencesRepository
import com.pixelkeys.ime.engine.VoiceTypingController
import com.pixelkeys.ime.theme.KeyboardThemeSpec
import com.pixelkeys.ime.theme.contrastTextOn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map

@Composable
fun UtilityStripDrawer(
    theme: KeyboardThemeSpec,
    prefs: KeyboardPreferences,
    prefsRepo: PreferencesRepository,
    controller: KeyboardController
) {
    val scope = rememberCoroutineScope()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(theme.boardBackground)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        UtilityActionChip(PixelKeysIcons.EmojiEmotions, "Emoji", theme) {
            controller.openDrawer(UtilityDrawer.EMOJI_KAOMOJI)
        }
        UtilityActionChip(PixelKeysIcons.ContentPaste, "Clips", theme) {
            controller.openDrawer(UtilityDrawer.CLIPBOARD)
        }
        UtilityActionChip(PixelKeysIcons.Height, "Resize", theme) {
            controller.openDrawer(UtilityDrawer.RESIZE)
        }
        UtilityActionChip(PixelKeysIcons.Mic, "Voice", theme) {
            controller.openDrawer(UtilityDrawer.VOICE)
        }
        UtilityActionChip(PixelKeysIcons.Translate, "Translate", theme) {
            controller.openDrawer(UtilityDrawer.TRANSLATE)
        }
        UtilityActionChip(PixelKeysIcons.AutoFixHigh, "AI Refine", theme) {
            controller.openDrawer(UtilityDrawer.AI_REFINE)
        }
        UtilityActionChip(
            icon = PixelKeysIcons.Numbers,
            label = if (prefs.showNumberRow) "123 On" else "123 Off",
            theme = theme
        ) {
            scope.launch { prefsRepo.setShowNumberRow(!prefs.showNumberRow) }
        }
        UtilityActionChip(PixelKeysIcons.Language, prefs.activeLanguage.shortLabel, theme) {
            scope.launch { prefsRepo.cycleLanguage(prefs.activeLanguage) }
        }
    }
}

@Composable
private fun UtilityActionChip(
    icon: ImageVector,
    label: String,
    theme: KeyboardThemeSpec,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(theme.modifierSurface)
            .border(1.dp, theme.borderColor, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label, tint = theme.keyText, modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            color = theme.secondaryText,
            fontSize = 10.sp,
            fontFamily = theme.keyFontFamily()
        )
    }
}

@Composable
fun EmojiKaomojiDrawer(
    theme: KeyboardThemeSpec,
    onSelect: (String) -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }
    // Category index: 0 = Recents, 1..n = the catalog groups in Unicode order.
    var selectedCategoryIdx by remember { mutableIntStateOf(1) }

    // Step 6: full catalog (lazy-loaded off the main thread, then cached by
    // EmojiLibrary), recents and skin-tone preferences. Selections update
    // the in-memory tracker immediately; persistence flushes on IO in
    // batches (Step 3 pattern) so a tap never blocks on storage.
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf(EmojiLibrary.cachedOrNull()) }
    var toneTemplates by remember {
        mutableStateOf<Map<String, String>>(EmojiLibrary.toneTemplatesOrNull().orEmpty())
    }
    val recentsStore = remember(context) { DataStoreEmojiRecentsStore(context) }
    val recentsTracker = remember { EmojiRecentsTracker() }
    var recents by remember { mutableStateOf<List<String>>(emptyList()) }
    var tonePrefs by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var query by remember { mutableStateOf("") }
    var tonePopupEntry by remember { mutableStateOf<EmojiEntry?>(null) }

    fun flushRecents() {
        if (!recentsTracker.hasUnflushedChanges) return
        val snapshot = recentsTracker.snapshot()
        recentsTracker.markFlushed()
        scope.launch(Dispatchers.IO) { recentsStore.saveRecents(snapshot) }
    }

    fun insertEmoji(text: String) {
        onSelect(text)
        if (recentsTracker.recordUse(text)) flushRecents()
        recents = recentsTracker.recents()
    }

    fun onEmojiTap(entry: EmojiEntry) {
        tonePopupEntry = null
        val template = toneTemplates[entry.emoji]
        val preferred = tonePrefs[entry.emoji]
        insertEmoji(
            if (template != null && preferred != null) {
                EmojiSkinTones.applyTone(template, preferred)
            } else {
                entry.emoji
            }
        )
    }

    fun onEmojiLongPress(entry: EmojiEntry) {
        if (toneTemplates.containsKey(entry.emoji)) tonePopupEntry = entry
    }

    fun onToneChosen(entry: EmojiEntry, variant: String) {
        val toneIndex = EmojiSkinTones.toneIndexOf(variant)
        tonePrefs = if (toneIndex >= 0) {
            tonePrefs + (entry.emoji to toneIndex)
        } else {
            tonePrefs - entry.emoji
        }
        val snapshot = tonePrefs
        scope.launch(Dispatchers.IO) { recentsStore.saveTonePreferences(snapshot) }
        tonePopupEntry = null
        insertEmoji(variant)
    }

    LaunchedEffect(Unit) {
        if (catalog == null) {
            catalog = EmojiLibrary.load(context)
            toneTemplates = EmojiLibrary.toneTemplatesOrNull().orEmpty()
        }
        recentsTracker.loadPersisted(recentsStore.loadRecents())
        recents = recentsTracker.recents()
        tonePrefs = recentsStore.loadTonePreferences()
        if (recents.isNotEmpty()) selectedCategoryIdx = 0
    }

    DisposableEffect(Unit) {
        onDispose {
            if (recentsTracker.hasUnflushedChanges) {
                val snapshot = recentsTracker.snapshot()
                CoroutineScope(Dispatchers.IO).launch { recentsStore.saveRecents(snapshot) }
            }
        }
    }

    val data = catalog
    val groups = data?.groups.orEmpty()
    val gridEntries: List<EmojiEntry> = when {
        data == null -> emptyList()
        query.isNotBlank() -> data.search(query)
        selectedCategoryIdx == 0 -> recents.map { recent ->
            data.byEmoji[recent] ?: EmojiEntry(recent, "", -1, -1)
        }
        else -> data.groups.getOrNull(selectedCategoryIdx - 1)?.entries.orEmpty()
    }
    val kaomojis = remember {
        listOf(
            "¯\\_(ツ)_/¯", "(•‿•)", "(╯°□°)╯︵ ┻━┻", "┬─┬ノ( º _ ºノ)",
            "(づ｡◕‿‿◕｡)づ", "ʕ•ᴥ•ʔ", "(¬‿¬)", "ಠ_ಠ",
            "(ง'̀-'́)ง", "✧*｡٩(ˊᗜˋ*)و✧*｡", "(｡•́︿•̀｡)", "(⌐■_■)"
        )
    }
    val symbols = remember {
        listOf("→", "←", "↑", "↓", "✓", "✗", "•", "—", "°", "±", "×", "÷", "₹", "৳", "€", "£")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(230.dp)
            .background(theme.boardBackground)
            .padding(8.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Emoji", "Kaomoji", "Symbols").forEachIndexed { idx, title ->
                val selected = tab == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) theme.accentColor else theme.modifierSurface)
                        .clickable { tab = idx }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = title,
                        color = if (selected) contrastTextOn(theme.accentColor) else theme.secondaryText,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        fontFamily = theme.keyFontFamily()
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        when (tab) {
            0 -> {
                BasicTextField(
                    value = query,
                    onValueChange = { query = it; tonePopupEntry = null },
                    singleLine = true,
                    textStyle = TextStyle(color = theme.keyText, fontSize = 13.sp),
                    cursorBrush = SolidColor(theme.accentColor),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(theme.keySurface)
                        .border(1.dp, theme.borderColor, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    decorationBox = { inner ->
                        if (query.isEmpty()) {
                            Text(
                                text = "Search emoji...",
                                color = theme.secondaryText,
                                fontSize = 12.sp
                            )
                        }
                        inner()
                    }
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    EmojiCategoryChip(
                        label = "🕘 Recents",
                        active = selectedCategoryIdx == 0 && query.isBlank(),
                        theme = theme
                    ) {
                        selectedCategoryIdx = 0
                        query = ""
                        tonePopupEntry = null
                    }
                    groups.forEachIndexed { idx, group ->
                        EmojiCategoryChip(
                            label = "${group.icon} ${group.shortLabel}",
                            active = selectedCategoryIdx == idx + 1 && query.isBlank(),
                            theme = theme
                        ) {
                            selectedCategoryIdx = idx + 1
                            query = ""
                            tonePopupEntry = null
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                val popupEntry = tonePopupEntry
                val popupTemplate = popupEntry?.let { toneTemplates[it.emoji] }
                if (popupEntry != null && popupTemplate != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.modifierSurface)
                            .border(1.dp, theme.accentColor, RoundedCornerShape(8.dp))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        EmojiSkinTones.variants(popupEntry.emoji, popupTemplate).forEach { variant ->
                            EmojiCell(
                                theme = theme,
                                emoji = variant,
                                modifier = Modifier.weight(1f),
                                onClick = { onToneChosen(popupEntry, variant) }
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                when {
                    data == null -> Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = theme.accentColor
                        )
                    }
                    gridEntries.isEmpty() -> Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (query.isNotBlank()) "No emoji found" else "No recent emojis yet",
                            color = theme.secondaryText,
                            fontSize = 12.sp
                        )
                    }
                    else -> LazyVerticalGrid(
                        columns = GridCells.Fixed(7),
                        contentPadding = PaddingValues(2.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        items(gridEntries, key = { it.emoji }) { entry ->
                            EmojiCell(
                                theme = theme,
                                emoji = entry.emoji,
                                onClick = { onEmojiTap(entry) },
                                onLongClick = { onEmojiLongPress(entry) }
                            )
                        }
                    }
                }
            }
            1 -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(kaomojis) { item ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.keySurface)
                            .clickable { onSelect(item) }
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(item, color = theme.keyText, fontSize = 13.sp)
                    }
                }
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                contentPadding = PaddingValues(4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(symbols) { sym ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.keySurface)
                            .clickable { onSelect(sym) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(sym, color = theme.keyText, fontSize = 16.sp)
                    }
                }
            }
        }
    }
}

/** Category chip of the emoji drawer — same styling the drawer has always used. */
@Composable
private fun EmojiCategoryChip(
    label: String,
    active: Boolean,
    theme: KeyboardThemeSpec,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) theme.accentColor.copy(alpha = 0.25f) else theme.keySurface)
            .border(
                1.dp,
                if (active) theme.accentColor else theme.borderColor,
                RoundedCornerShape(6.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = theme.keyText,
            fontSize = 11.sp
        )
    }
}

/** One emoji cell — same styling as the drawer's original grid cells, with
 *  an optional long-press (skin-tone popup) on top of the plain tap. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EmojiCell(
    theme: KeyboardThemeSpec,
    emoji: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(theme.keySurface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(emoji, fontSize = 20.sp)
    }
}

@Composable
fun ClipboardDrawer(
    theme: KeyboardThemeSpec,
    items: List<ClipboardItemEntity>,
    clipboardDao: ClipboardDao,
    clipboardSyncManager: ClipboardSyncManager,
    onPaste: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val systemClip by clipboardSyncManager.lastSystemClip.collectAsState()

    LaunchedEffect(Unit) {
        clipboardSyncManager.syncNow(forceCapture = false)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(225.dp)
            .background(theme.boardBackground)
            .padding(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "CLIPBOARD (${items.size})",
                color = theme.secondaryText,
                fontSize = 11.sp,
                fontFamily = theme.keyFontFamily()
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { clipboardSyncManager.syncNow(forceCapture = true) }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        PixelKeysIcons.Refresh,
                        contentDescription = "Sync clipboard",
                        tint = theme.keyText,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text("Sync", color = theme.keyText, fontSize = 11.sp)
                }
                Text(
                    text = "Clear Unpinned",
                    color = theme.accentColor,
                    fontSize = 11.sp,
                    modifier = Modifier.clickable {
                        scope.launch { clipboardDao.clearUnpinned() }
                    }
                )
            }
        }

        if (!systemClip.isNullOrBlank() && items.none { it.text == systemClip }) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(theme.modifierSurface)
                    .border(1.dp, theme.accentColor, RoundedCornerShape(8.dp))
                    .clickable {
                        val clipText = systemClip!!
                        scope.launch { clipboardSyncManager.saveClipText(clipText) }
                        onPaste(clipText)
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SYSTEM: $systemClip",
                    color = theme.keyText,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "PASTE",
                    color = theme.accentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    text = "No saved clips yet. Copy any text or tap Sync.",
                    color = theme.secondaryText,
                    fontSize = 12.sp
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items, key = { it.id }) { clip ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.keySurface)
                            .border(
                                width = 1.dp,
                                color = if (clip.isPinned) theme.accentColor else theme.borderColor,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable { onPaste(clip.text) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = clip.text,
                            color = theme.keyText,
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { scope.launch { clipboardDao.setPinned(clip.id, !clip.isPinned) } },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                PixelKeysIcons.PushPin,
                                contentDescription = "Pin",
                                tint = if (clip.isPinned) theme.accentColor else theme.secondaryText,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(
                            onClick = { scope.launch { clipboardDao.deleteById(clip.id) } },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                PixelKeysIcons.DeleteOutline,
                                contentDescription = "Delete",
                                tint = theme.secondaryText,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ResizeDrawer(
    theme: KeyboardThemeSpec,
    prefs: KeyboardPreferences,
    prefsRepo: PreferencesRepository,
    // Step 8: live drag previews, reported to the board so the grid can
    // resize during the drag WITHOUT a DataStore write per tick. The
    // sliders persist only on release (onValueChangeFinished) — before
    // Step 8 every tick launched a full DataStore edit, and the board's
    // single prefs collection re-emitted (recomposing the board) for
    // every one of them.
    onHeightPreview: (Float) -> Unit = {},
    onFontPreview: (Float) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    // Local drag values: the slider and its label track the finger from
    // here; `remember(persisted)` re-syncs the moment the persisted
    // value lands (which is the value just released, so nothing jumps).
    var heightLocal by remember(prefs.heightScale) { mutableStateOf(prefs.heightScale) }
    var fontLocal by remember(prefs.keyFontSizeSp) { mutableStateOf(prefs.keyFontSizeSp) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(theme.boardBackground)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "KEY HEIGHT: ${(heightLocal * 100).toInt()}%",
            color = theme.keyText,
            fontSize = 12.sp,
            fontFamily = theme.keyFontFamily()
        )
        Slider(
            value = heightLocal,
            onValueChange = {
                heightLocal = it
                onHeightPreview(it)
            },
            onValueChangeFinished = {
                scope.launch { prefsRepo.setHeightScale(heightLocal) }
            },
            valueRange = 0.85f..1.45f,
            colors = SliderDefaults.colors(thumbColor = theme.accentColor, activeTrackColor = theme.accentColor)
        )
        Text(
            text = "KEY LABEL SIZE: ${fontLocal.toInt()}sp",
            color = theme.keyText,
            fontSize = 12.sp,
            fontFamily = theme.keyFontFamily()
        )
        Slider(
            value = fontLocal,
            onValueChange = {
                fontLocal = it
                onFontPreview(it)
            },
            onValueChangeFinished = {
                scope.launch { prefsRepo.setKeyFontSizeSp(fontLocal) }
            },
            valueRange = 15f..24f,
            colors = SliderDefaults.colors(thumbColor = theme.accentColor, activeTrackColor = theme.accentColor)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OneHandedMode.entries.forEach { mode ->
                val selected = prefs.oneHandedMode == mode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) theme.accentColor else theme.modifierSurface)
                        .clickable { scope.launch { prefsRepo.setOneHandedMode(mode) } }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.name,
                        color = if (selected) contrastTextOn(theme.accentColor) else theme.keyText,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        fontFamily = theme.keyFontFamily()
                    )
                }
            }
        }
    }
}

@Composable
fun VoiceDrawer(
    theme: KeyboardThemeSpec,
    prefs: KeyboardPreferences,
    voiceController: VoiceTypingController
) {
    val state by voiceController.state.collectAsState()
    val locale = if (prefs.activeLanguage == InputLanguage.EN_US) "en-US" else "bn-BD"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp)
            .background(theme.boardBackground)
            .padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = when {
                state.isListening -> state.partialText.ifBlank { "Listening ($locale)..." }
                state.errorMessage != null -> state.errorMessage!!
                else -> "Tap mic to dictate ($locale)"
            },
            color = theme.keyText,
            fontSize = 13.sp,
            fontFamily = theme.keyFontFamily()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                if (state.isListening) voiceController.stopListening()
                else voiceController.startListening(locale)
            },
            colors = ButtonDefaults.buttonColors(containerColor = theme.actionSurface)
        ) {
            Icon(PixelKeysIcons.Mic, contentDescription = "Mic")
            Spacer(Modifier.width(6.dp))
            Text(if (state.isListening) "Stop" else "Speak")
        }
    }
}

@Composable
fun TranslateDrawer(
    theme: KeyboardThemeSpec,
    prefs: KeyboardPreferences,
    // Step 7: reads text before the cursor so an empty box is prefilled
    // from the editor, same as the AI Refine drawer. Defaults to none
    // (e.g. previews) — the board passes the controller-backed reader.
    textBeforeCursorProvider: () -> String = { "" },
    onInsert: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    // Step 7: progress line (on-device model download) + cancellable call.
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var translateJob by remember { mutableStateOf<Job?>(null) }

    // Step 7: prefill an empty box with the text before the cursor.
    LaunchedEffect(Unit) {
        if (input.isEmpty()) {
            val before = textBeforeCursorProvider()
            if (before.isNotBlank()) input = before
        }
    }

    fun startTranslate() {
        val source = if (input.isNotBlank()) {
            input
        } else {
            val before = textBeforeCursorProvider()
            if (before.isNotBlank()) {
                input = before
                before
            } else {
                errorMsg = "Type or place the cursor after some text first"
                return
            }
        }
        if (loading) return
        loading = true
        errorMsg = null
        statusMsg = null
        translateJob = scope.launch {
            try {
                // Step 7 routing: a configured BYOK key (or a custom
                // endpoint) means the user picked the cloud provider;
                // otherwise translation runs on-device via ML Kit.
                val useCloud = prefs.apiKeyFor().isNotBlank() ||
                    prefs.aiProvider == AiProvider.CUSTOM
                val result = if (useCloud) {
                    AiRepository.translate(source, prefs)
                } else {
                    OnDeviceAi.translateEnBn(source) { status -> statusMsg = status }
                }
                result
                    .onSuccess { output = it }
                    .onFailure { errorMsg = it.message }
            } catch (e: CancellationException) {
                // Cancelled via the Cancel button — stay silent.
            } finally {
                statusMsg = null
                loading = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(theme.boardBackground)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "${prefs.aiProvider.displayName.uppercase()} · EN <-> BN TRANSLATOR",
            color = theme.secondaryText,
            fontSize = 11.sp,
            fontFamily = theme.keyFontFamily()
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = input,
                onValueChange = { input = it },
                textStyle = TextStyle(color = theme.keyText, fontSize = 14.sp),
                cursorBrush = SolidColor(theme.accentColor),
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(theme.keySurface)
                    .border(1.dp, theme.borderColor, RoundedCornerShape(8.dp))
                    .padding(10.dp),
                decorationBox = { inner ->
                    if (input.isEmpty()) Text("Type English, Banglish, or বাংলা...", color = theme.secondaryText, fontSize = 13.sp)
                    inner()
                }
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { startTranslate() },
                colors = ButtonDefaults.buttonColors(containerColor = theme.actionSurface)
            ) {
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                } else {
                    Text("Go", fontWeight = FontWeight.Bold)
                }
            }
            if (loading) {
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(theme.modifierSurface)
                        .border(1.dp, theme.borderColor, RoundedCornerShape(8.dp))
                        .clickable {
                            translateJob?.cancel()
                            translateJob = null
                            loading = false
                            statusMsg = null
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text("Cancel", color = theme.secondaryText, fontSize = 12.sp)
                }
            }
        }
        if (statusMsg != null) {
            Text(statusMsg!!, color = theme.secondaryText, fontSize = 12.sp)
        }
        if (errorMsg != null) {
            Text(errorMsg!!, color = theme.accentColor, fontSize = 12.sp)
        }
        if (output.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(theme.modifierSurface)
                    .clickable { onInsert(output) }
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(output, color = theme.keyText, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text("INSERT", color = theme.accentColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

// ─── MODULE 4: AI Text Tone Refiner Drawer ────────────────────────────────────

/**
 * Full-featured AI Tone Refiner & Translator drawer.
 *
 * Provides tone chips: Translate, Fix Grammar, Formal, Casual, Polite, Clean Bangla.
 * - Reads text before cursor from the InputConnection via [controller.getTextBeforeCursor]
 *   (or the user may type/paste text manually in the input box).
 * - Shows an inline preview of the AI result.
 * - "Replace" commits via InputConnection; "Discard" closes the preview.
 * - Displays a loading spinner and error messages from the AI call.
 */
@Composable
fun AiRefineDrawer(
    theme: KeyboardThemeSpec,
    prefs: KeyboardPreferences,
    controller: KeyboardController
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val aiState by controller.uiState
        .map { it.aiRefine }
        .collectAsState(initial = AiRefineState())

    var inputText by remember { mutableStateOf("") }
    var originalLength by remember { mutableIntStateOf(0) }
    // Step 7: visible hint when there is no text in the box AND none before
    // the cursor — refining must never fail silently.
    var noTextHint by remember { mutableStateOf(false) }

    // Step 7: prefill an empty box with up to 500 chars before the cursor,
    // shown in the box so the user sees exactly what will be refined.
    LaunchedEffect(Unit) {
        if (inputText.isEmpty()) {
            val before = controller.getTextBeforeCursor(500)
            if (before.isNotBlank()) inputText = before
        }
    }

    val toneChips = remember {
        listOf(
            AiRepository.ToneMode.TRANSLATE     to "🌐 Translate",
            AiRepository.ToneMode.FIX_GRAMMAR   to "✏️ Fix Grammar",
            AiRepository.ToneMode.FORMAL        to "👔 Formal",
            AiRepository.ToneMode.CASUAL        to "😊 Casual",
            AiRepository.ToneMode.POLITE        to "🙏 Polite",
            AiRepository.ToneMode.CLEAN_BANGLA  to "বাং Clean Bangla"
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(theme.boardBackground)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header
        Text(
            text = "${prefs.aiProvider.displayName.uppercase()} · AI TEXT REFINER",
            color = theme.secondaryText,
            fontSize = 11.sp,
            fontFamily = theme.keyFontFamily()
        )

        // Input field
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = inputText,
                onValueChange = {
                    inputText = it
                    noTextHint = false
                },
                textStyle = TextStyle(color = theme.keyText, fontSize = 13.sp),
                cursorBrush = SolidColor(theme.accentColor),
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(theme.keySurface)
                    .border(1.dp, theme.borderColor, RoundedCornerShape(8.dp))
                    .padding(9.dp),
                decorationBox = { inner ->
                    if (inputText.isEmpty()) Text(
                        "Type, paste, or the AI will read text before cursor…",
                        color = theme.secondaryText, fontSize = 12.sp
                    )
                    inner()
                },
                maxLines = 3
            )
        }

        // Step 7: no text anywhere — say so visibly instead of doing nothing.
        if (noTextHint) {
            Text(
                text = "Type or place the cursor after some text first",
                color = theme.accentColor,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Tone chips (horizontal scroll)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            toneChips.forEach { (mode, label) ->
                val isLoading = aiState.isLoading
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(theme.modifierSurface)
                        .border(1.dp, theme.accentColor.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
                        .clickable(enabled = !isLoading) {
                            // Step 7: an empty box falls back to the text
                            // before the cursor (shown in the box first).
                            // Replace deletes exactly raw.length chars — the
                            // span that was actually refined.
                            val fromCursor = inputText.isEmpty()
                            val raw = if (fromCursor) {
                                controller.getTextBeforeCursor(500)
                            } else {
                                inputText
                            }
                            if (raw.isBlank()) {
                                noTextHint = true
                            } else {
                                noTextHint = false
                                if (fromCursor) inputText = raw
                                originalLength = raw.length
                                controller.requestAiRefine(raw, mode)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = label,
                        color = if (isLoading) theme.secondaryText else theme.keyText,
                        fontSize = 11.sp,
                        fontFamily = theme.keyFontFamily()
                    )
                }
            }
        }

        // Loading (Step 7: live progress line + Cancel)
        if (aiState.isLoading) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = theme.accentColor
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    aiState.statusMessage ?: "Processing…",
                    color = theme.secondaryText,
                    fontSize = 12.sp
                )
                Spacer(Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(theme.modifierSurface)
                        .border(1.dp, theme.borderColor, RoundedCornerShape(8.dp))
                        .clickable { controller.cancelAiRefine() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text("Cancel", color = theme.secondaryText, fontSize = 11.sp)
                }
            }
        }

        // Error
        aiState.errorMessage?.let { err ->
            Text(
                text = "⚠ $err",
                color = theme.accentColor,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Step 7: on-device AI unavailable and no key configured — exactly
        // one clear instruction, plus a shortcut to Settings → AI Service.
        if (aiState.onDeviceUnsupported) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = OnDeviceAi.UNSUPPORTED_MESSAGE,
                    color = theme.accentColor,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth()
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(theme.modifierSurface)
                        .border(1.dp, theme.accentColor.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
                        .clickable {
                            runCatching {
                                val intent = Intent(context, MainActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Open Settings → AI Service",
                        color = theme.keyText,
                        fontSize = 11.sp,
                        fontFamily = theme.keyFontFamily()
                    )
                }
            }
        }

        // AI Preview + Replace / Discard
        aiState.previewText?.let { preview ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(theme.modifierSurface)
                    .border(1.dp, theme.accentColor, RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(preview, color = theme.keyText, fontSize = 13.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Replace button
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.actionSurface)
                            .clickable {
                                controller.commitAiRefineResult(originalLength)
                                inputText = ""
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "✓ Replace",
                            color = androidx.compose.ui.graphics.Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    // Discard button
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.modifierSurface)
                            .border(1.dp, theme.borderColor, RoundedCornerShape(8.dp))
                            .clickable { controller.discardAiRefineResult() }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "✗ Discard",
                            color = theme.secondaryText,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}
