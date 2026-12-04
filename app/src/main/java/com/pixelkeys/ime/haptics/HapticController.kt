package com.pixelkeys.ime.haptics

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.pixelkeys.ime.data.prefs.HapticStyle

class HapticController(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    /**
     * Phase 5: hasVibrator() was queried on every key press and every
     * backspace/trackpad repeat tick. The answer cannot change for the
     * lifetime of the device, so it is asked once here.
     */
    private val hasVibrator: Boolean = vibrator?.hasVibrator() == true

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /**
     * Phase 5: VibrationEffect instances are immutable, so one-shot effects
     * are cached per (durationMs, amplitude) — the amplitude is derived
     * deterministically from the haptic style — instead of allocating a new
     * effect on every press/tick. The predefined trackpad effect is built
     * once as well.
     */
    private val oneShotEffects = HashMap<Pair<Int, Int>, VibrationEffect>()

    private val trackpadEffect: VibrationEffect? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
        } else {
            null
        }

    private fun oneShotEffect(durationMs: Int, amplitude: Int): VibrationEffect =
        synchronized(oneShotEffects) {
            oneShotEffects.getOrPut(durationMs to amplitude) {
                VibrationEffect.createOneShot(durationMs.toLong(), amplitude)
            }
        }

    fun performKeyPress(durationMs: Int, style: HapticStyle, soundEnabled: Boolean) {
        // Phase 5: with sound off and no vibration requested there is no
        // work at all — return before touching either system service.
        if (!soundEnabled && durationMs <= 0) return
        if (soundEnabled) {
            audioManager?.playSoundEffect(AudioManager.FX_KEY_CLICK, 0.5f)
        }
        if (durationMs <= 0 || !hasVibrator) return
        val v = vibrator ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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
        val v = vibrator ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            trackpadEffect?.let { v.vibrate(it) }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(oneShotEffect(24, 220))
        }
    }
}
