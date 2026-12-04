package com.pixelkeys.ime.data.local

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Bridges Android's system ClipboardManager with Pixelkeys' Room-backed clipboard history.
 * Captures clips when the IME or companion app has focus and deduplicates entries.
 */
class ClipboardSyncManager(
    private val context: Context,
    private val clipboardDao: ClipboardDao
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clipboardManager: ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    @Volatile
    var autoCaptureEnabled: Boolean = true

    private var listenerRefs = 0
    private val _lastSystemClip = MutableStateFlow<String?>(null)
    val lastSystemClip: StateFlow<String?> = _lastSystemClip.asStateFlow()

    private val primaryClipListener = ClipboardManager.OnPrimaryClipChangedListener {
        syncNow(forceCapture = false)
    }

    @Synchronized
    fun startListening() {
        if (listenerRefs == 0) {
            runCatching {
                clipboardManager?.addPrimaryClipChangedListener(primaryClipListener)
            }
        }
        listenerRefs++
        syncNow(forceCapture = false)
    }

    @Synchronized
    fun stopListening() {
        if (listenerRefs > 0) {
            listenerRefs--
            if (listenerRefs == 0) {
                runCatching {
                    clipboardManager?.removePrimaryClipChangedListener(primaryClipListener)
                }
            }
        }
    }

    fun readCurrentSystemClip(): String? {
        val cm = clipboardManager ?: return null
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount <= 0) return null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val isSensitive = clip.description.extras
                ?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
            if (isSensitive) return null
        }

        val text = runCatching {
            clip.getItemAt(0).coerceToText(context)?.toString()
        }.getOrNull()?.trim().orEmpty()

        if (text.isBlank()) return null
        return text.take(4000)
    }

    private var pendingSyncJob: Job? = null
    private var pendingSyncForced = false

    /**
     * Phase 4: the last clip text the sync path actually saved. An
     * unchanged system clip is skipped before any Room query — previously
     * every syncNow (keyboard open, window focus, resume, clip listener)
     * re-ran findByText and re-touched the same row.
     */
    @Volatile
    private var lastSyncedText: String? = null

    /**
     * Phase 4: syncNow used to read the system clipboard synchronously on
     * the caller's thread (frequently the main thread) and launch a Room
     * write per call. Now the read + save run entirely on the IO scope,
     * bursts are debounced latest-only (~300ms), and an unchanged clip
     * never reaches Room. A queued forced sync is never displaced by a
     * later unforced call, so explicit captures (Sync button, Trial
     * "Copy Test Clip") cannot be lost to the clip-change listener.
     */
    @Synchronized
    fun syncNow(forceCapture: Boolean = false) {
        val pending = pendingSyncJob
        if (pending != null && pending.isActive && pendingSyncForced && !forceCapture) return
        pending?.cancel()
        pendingSyncForced = forceCapture
        pendingSyncJob = scope.launch {
            delay(SYNC_DEBOUNCE_MS)
            val text = readCurrentSystemClip()
            _lastSystemClip.value = text
            if (text.isNullOrBlank()) return@launch
            if (!autoCaptureEnabled && !forceCapture) return@launch
            if (!forceCapture && text == lastSyncedText) return@launch
            saveClipText(text)
            lastSyncedText = text
        }
    }

    suspend fun saveClipText(rawText: String) {
        val text = rawText.trim().take(4000)
        if (text.isEmpty()) return
        val existing = clipboardDao.findByText(text)
        val now = System.currentTimeMillis()
        if (existing != null) {
            clipboardDao.touchItem(existing.id, now)
        } else {
            clipboardDao.insert(ClipboardItemEntity(text = text, timestamp = now))
            clipboardDao.trimUnpinned(50)
        }
    }

    private companion object {
        /** Phase 4: latest-only debounce window for clipboard sync bursts. */
        const val SYNC_DEBOUNCE_MS = 300L
    }
}
