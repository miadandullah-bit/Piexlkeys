package com.pixelkeys.ime.haptics

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import com.pixelkeys.ime.BuildConfig
import com.pixelkeys.ime.data.prefs.HapticStyle

/**
 * Key haptics + click sound.
 *
 * Step 5 diagnosis (from code inspection; on-device checklist is in the
 * PR): before this step, (1) haptics fired from
 * `KeyboardController.onKeyTap`, i.e. on finger-UP, never on DOWN, so
 * fast typing felt late or dead; (2) only the raw [Vibrator] path was
 * used — `View.performHapticFeedback(KEYBOARD_TAP)`, the path Gboard
 * uses and the one that honours the system keyboard-vibration setting
 * on OEM builds (notably Samsung One UI), was never called; (3) the
 * Vibrator path ignored `Settings.System.HAPTIC_FEEDBACK_ENABLED`
 * entirely; (4) backspace auto-repeat vibrated on every 45 ms tick.
 *
 * Fix: the grid calls [performKeyDown] on touch DOWN. For the default
 * CRISP style the primary path is the view's KEYBOARD_TAP feedback
 * (system setting wins, exactly like Gboard); when no view is available
 * or the view reports no feedback, the Vibrator fallback uses the
 * cached predefined EFFECT_CLICK on API 30+. THOCKY/SOFT keep the
 * custom-duration Vibrator path (that is what those styles are for),
 * still gated on the system setting. Effects and `hasVibrator()` are
 * cached (Phase 5); nothing is allocated per press beyond a map lookup.
 */
class HapticController(context: Context) {
    private val appContext: Context = context.applicationContext

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    /** Phase 5: asked once — the answer cannot change on a device. */
    private val hasVibrator: Boolean = vibrator?.hasVibrator() == true

    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** Phase 5: one-shot effects cached per (durationMs, amplitude). */
    private val oneShotEffects = HashMap<Pair<Int, Int>, VibrationEffect>()

    private val trackpadEffect: VibrationEffect? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
        } else {
            null
        }

    /** Step 5: CRISP's predefined click, built once (API 30+). */
    private val crispPredefined: VibrationEffect? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
        } else {
            null
        }

    private fun oneShotEffect(durationMs: Int, amplitude: Int): VibrationEffect =
        synchronized(oneShotEffects) {
            oneShotEffects.getOrPut(durationMs to amplitude) {
                VibrationEffect.createOneShot(durationMs.toLong(), amplitude)
            }
        }

    /** The system-wide haptic feedback switch. Like Gboard, this wins
     *  over the in-app settings for every Vibrator-path vibration. */
    @Suppress("DEPRECATION")
    private fun systemHapticsEnabled(): Boolean =
        Settings.System.getInt(appContext.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0

    private fun debugLog(message: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, message)
    }

    /** The click-sound half of a key press, extracted so callers can
     *  fire sound without vibration. [performKeyDown] plays it on
     *  touch-down together with the vibration. */
    fun playKeySound(soundEnabled: Boolean) {
        if (soundEnabled) {
            audioManager?.playSoundEffect(AudioManager.FX_KEY_CLICK, 0.5f)
        }
    }

    /**
     * Step 5: haptic for a key touch-DOWN, called from the grid's touch
     * handler with the grid's [view]. CRISP tries the system
     * KEYBOARD_TAP path first and falls back to the Vibrator path when
     * the view performs no feedback; THOCKY/SOFT go straight to the
     * custom Vibrator path.
     */
    fun performKeyDown(view: View?, durationMs: Int, style: HapticStyle, soundEnabled: Boolean) {
        playKeySound(soundEnabled)
        if (durationMs <= 0) return
        if (style == HapticStyle.CRISP && view != null) {
            val performed = view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            debugLog(
                "performKeyDown view KEYBOARD_TAP performed=$performed " +
                    "hasVibrator=$hasVibrator systemHaptics=${systemHapticsEnabled()}"
            )
            if (performed) return
        }
        vibrateCustom(durationMs, style, source = "performKeyDown")
    }

    /**
     * Vibrator-path key press for callers without a grid view (Settings
     * "Test Key Tap", suggestion-chip taps). Kept signature-compatible
     * with the pre-Step-5 API.
     */
    fun performKeyPress(durationMs: Int, style: HapticStyle, soundEnabled: Boolean) {
        // Phase 5: with sound off and no vibration requested there is no
        // work at all — return before touching either system service.
        if (!soundEnabled && durationMs <= 0) return
        playKeySound(soundEnabled)
        if (durationMs <= 0) return
        vibrateCustom(durationMs, style, source = "performKeyPress")
    }

    private fun vibrateCustom(durationMs: Int, style: HapticStyle, source: String) {
        val systemOn = systemHapticsEnabled()
        debugLog(
            "$source vibrateCustom style=$style durationMs=$durationMs " +
                "hasVibrator=$hasVibrator systemHaptics=$systemOn"
        )
        if (!systemOn) return // Gboard behaviour: the system setting wins.
        if (!hasVibrator) return
        val v = vibrator ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (style == HapticStyle.CRISP && crispPredefined != null) {
                v.vibrate(crispPredefined)
                return
            }
            val amplitude = when (style) {
                HapticStyle.CRISP -> 200
                HapticStyle.THOCKY -> 255
                HapticStyle.SOFT -> 110
            }
            v.vibrate(oneShotEffect(durationMs, amplitude))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(durationMs.toLong())
        }
    }

    fun performTrackpadPulse() {
        if (!hasVibrator) return
        if (!systemHapticsEnabled()) return
        val v = vibrator ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            trackpadEffect?.let { v.vibrate(it) }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(oneShotEffect(24, 220))
        }
    }

    private companion object {
        const val TAG = "PixelKeysHaptics"
    }
}
