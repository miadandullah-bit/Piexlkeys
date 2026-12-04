package com.pixelkeys.ime.ai

import android.os.Build
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.pixelkeys.ime.engine.AvroPhoneticEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Step 7 — on-device AI: the zero-key default path for Refine and Translate.
 *
 *  - Translate (EN<->BN): ML Kit Translate (com.google.mlkit:translate
 *    17.0.3). Language models download on first use (progress is reported
 *    through the onStatus callback), then translation is fully offline.
 *  - Refine / tone modes: ML Kit GenAI Prompt API (Gemini Nano via AICore)
 *    through [GenAiPromptClient], using the SAME prompts as the cloud path
 *    ([AiRepository.buildRefinePrompt]). Availability is feature-checked
 *    first; anything other than AVAILABLE/DOWNLOADABLE — older Android,
 *    no AICore, no Play services, any linkage/SDK error — surfaces as
 *    [UnavailableException], never a crash or a silent no-op.
 *  - Clean Bangla with neither GenAI nor a BYOK key falls back to the local
 *    Avro transliteration as a best-effort result ([cleanBanglaFallback]).
 *
 * This object holds no API key and performs no network AI calls; the only
 * downloads are ML Kit's own language/Nano models. ML Kit self-initializes
 * through its component registrar, so no Context plumbing is needed here.
 */
object OnDeviceAi {

    /** Thrown when on-device AI genuinely cannot run on this phone. */
    class UnavailableException(message: String) : Exception(message)

    enum class GenAiAvailability { AVAILABLE, DOWNLOADABLE, UNAVAILABLE }

    /** The one clear line the Refine drawer shows on unsupported phones. */
    const val UNSUPPORTED_MESSAGE =
        "On-device AI not supported on this phone — add an API key in Settings"

    // ── GenAI (Gemini Nano) availability + refine ────────────────────────────

    /**
     * Feature check for the GenAI Prompt API. The GenAI libraries need
     * API 26+, so below that — or on ANY error, including linkage errors
     * on devices where AICore/Play services are absent — this returns
     * [GenAiAvailability.UNAVAILABLE].
     */
    suspend fun genAiAvailability(): GenAiAvailability {
        if (Build.VERSION.SDK_INT < 26) return GenAiAvailability.UNAVAILABLE
        return try {
            when (GenAiPromptClient.checkStatus()) {
                GenAiPromptClient.STATUS_AVAILABLE -> GenAiAvailability.AVAILABLE
                GenAiPromptClient.STATUS_DOWNLOADABLE -> GenAiAvailability.DOWNLOADABLE
                else -> GenAiAvailability.UNAVAILABLE // DOWNLOADING or unknown
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            GenAiAvailability.UNAVAILABLE
        }
    }

    /**
     * Refines [text] with Gemini Nano using the same prompt as the cloud
     * path. TRANSLATE mode routes to [translateEnBn]. Fails with
     * [UnavailableException] when Nano is not usable on this device.
     */
    suspend fun refine(
        text: String,
        mode: AiRepository.ToneMode,
        onStatus: (String) -> Unit = {}
    ): Result<String> {
        val trimmed = text.trim()
        if (trimmed.isBlank()) {
            return Result.failure(IllegalArgumentException("Input text is empty."))
        }
        if (mode == AiRepository.ToneMode.TRANSLATE) {
            return translateEnBn(trimmed, onStatus)
        }
        return runCatchingCancellable {
            when (genAiAvailability()) {
                GenAiAvailability.AVAILABLE -> Unit
                GenAiAvailability.DOWNLOADABLE -> {
                    onStatus("Downloading on-device AI model (one-time)…")
                    GenAiPromptClient.download { bytes ->
                        onStatus("Downloading on-device AI model… ${bytes / 1_000_000} MB")
                    }
                }
                GenAiAvailability.UNAVAILABLE ->
                    throw UnavailableException(UNSUPPORTED_MESSAGE)
            }
            onStatus("Refining on-device…")
            val out = GenAiPromptClient.generate(AiRepository.buildRefinePrompt(trimmed, mode))
            if (out.isBlank()) {
                throw IllegalStateException("On-device AI returned an empty result.")
            }
            out
        }
    }

    // ── ML Kit Translate (EN <-> BN, offline after first download) ───────────

    /**
     * Translates between English and Bengali on-device. Direction is chosen
     * by script: input containing Bengali Unicode is translated to English,
     * anything else is translated to Bengali. The two language models are
     * downloaded on first use; [onStatus] reports progress for the drawer.
     */
    suspend fun translateEnBn(
        text: String,
        onStatus: (String) -> Unit = {}
    ): Result<String> {
        val trimmed = text.trim()
        if (trimmed.isBlank()) {
            return Result.failure(IllegalArgumentException("Input text is empty."))
        }
        return runCatchingCancellable {
            val toBengali = !containsBengaliScript(trimmed)
            val source = if (toBengali) TranslateLanguage.ENGLISH else TranslateLanguage.BENGALI
            val target = if (toBengali) TranslateLanguage.BENGALI else TranslateLanguage.ENGLISH
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(source)
                .setTargetLanguage(target)
                .build()
            val translator = Translation.getClient(options)
            try {
                if (!isModelDownloaded(target)) {
                    onStatus("Downloading English ↔ Bengali model (one-time)…")
                }
                translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).awaitTask()
                onStatus("Translating on-device…")
                val out = translator.translate(trimmed).awaitTask()
                if (out.isBlank()) {
                    throw IllegalStateException("On-device translation returned an empty result.")
                }
                out
            } finally {
                translator.close()
            }
        }
    }

    /** True when ML Kit already has the [language] translation model. */
    private suspend fun isModelDownloaded(language: String): Boolean = runCatching {
        val models = RemoteModelManager.getInstance()
            .getDownloadedModels(TranslateRemoteModel::class.java)
            .awaitTask()
        models.any { it.language == language }
    }.getOrDefault(false)

    private fun containsBengaliScript(text: String): Boolean =
        text.any { it in '\u0980'..'\u09FF' }

    // ── Clean Bangla best-effort fallback ────────────────────────────────────

    /**
     * Last-resort Clean Bangla when neither GenAI nor a BYOK key exists:
     * the local Avro phonetic transliteration of the input.
     */
    fun cleanBanglaFallback(text: String): String =
        AvroPhoneticEngine.transliterate(text.trim())

    // ── Helpers ──────────────────────────────────────────────────────────────

    /** runCatching that never swallows coroutine cancellation. */
    private suspend fun <T> runCatchingCancellable(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }

    /** Awaits a Play services [Task] as a coroutine. */
    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result -> if (cont.isActive) cont.resume(result) }
        addOnFailureListener { error -> if (cont.isActive) cont.resumeWithException(error) }
    }
}
