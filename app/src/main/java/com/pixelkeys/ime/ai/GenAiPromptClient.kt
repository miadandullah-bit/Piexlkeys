package com.pixelkeys.ime.ai

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.prompt.Generation
import kotlinx.coroutines.flow.collect

/**
 * Step 7 — the ONLY file in the app that references the ML Kit GenAI
 * Prompt API (com.google.mlkit:genai-prompt 1.0.0-beta4, Gemini Nano via
 * AICore). The library declares minSdk 26 while the app supports 24, so:
 *
 *  - the app manifest carries a tools:overrideLibrary entry for the GenAI
 *    packages (see AndroidManifest.xml), and
 *  - [OnDeviceAi] only calls into this object after an SDK_INT >= 26 gate,
 *    inside a Throwable catch — on older or unsupported devices every call
 *    degrades to "unavailable" and the user gets the fallback path instead
 *    of a crash.
 *
 * Build note: the GenAI artifacts carry Kotlin 2.2/2.3 metadata while the
 * project compiles with Kotlin 2.0.21, so app/build.gradle.kts adds
 * -Xskip-metadata-version-check. The signatures below were verified with
 * javap against the published 1.0.0-beta4 AAR before relying on that.
 *
 * API surface verified against the published 1.0.0-beta4 AAR:
 *  - Generation.getClient(): GenerativeModel
 *  - GenerativeModel.checkStatus(): suspend Int, compared against
 *    com.google.mlkit.genai.common.FeatureStatus constants
 *    (UNAVAILABLE=0, DOWNLOADABLE=1, DOWNLOADING=2, AVAILABLE=3)
 *  - GenerativeModel.download(): Flow<com.google.mlkit.genai.common.DownloadStatus>
 *  - GenerativeModel.generateContent(String): suspend GenerateContentResponse,
 *    response.candidates[i].text
 *
 * The FeatureStatus values are mirrored as plain Int constants here so no
 * other file needs to import a GenAI type.
 */
internal object GenAiPromptClient {

    const val STATUS_UNAVAILABLE = 0
    const val STATUS_DOWNLOADABLE = 1
    const val STATUS_DOWNLOADING = 2
    const val STATUS_AVAILABLE = 3

    /** Raw FeatureStatus value for the Prompt API feature on this device. */
    suspend fun checkStatus(): Int = Generation.getClient().checkStatus()

    /**
     * Downloads the Gemini Nano feature, reporting cumulative bytes via
     * [onProgressBytes]. Throws the GenAiException on failure.
     */
    suspend fun download(onProgressBytes: (Long) -> Unit) {
        Generation.getClient().download().collect { status ->
            when (status) {
                is DownloadStatus.DownloadProgress ->
                    onProgressBytes(status.totalBytesDownloaded)
                is DownloadStatus.DownloadFailed -> throw status.e
                else -> Unit // DownloadStarted / DownloadCompleted: nothing to do
            }
        }
    }

    /** Runs one prompt and returns the first candidate's text (may be blank). */
    suspend fun generate(prompt: String): String {
        val response = Generation.getClient().generateContent(prompt)
        return response.candidates.firstOrNull()?.text?.trim().orEmpty()
    }
}
