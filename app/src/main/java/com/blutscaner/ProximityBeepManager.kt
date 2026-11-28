package com.blutscaner

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

class ProximityBeepManager {

    private var toneGenerator: ToneGenerator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var isEnabled = true
    private var isActive = false
    private var currentRssi = -100

    private val beepRunnable = object : Runnable {
        override fun run() {
            if (!isActive || !isEnabled) return

            val rssi = currentRssi
            if (rssi > -95) {
                playToneForRssi(rssi)
            }

            val delayMs = intervalForRssi(rssi)
            handler.postDelayed(this, delayMs)
        }
    }

    init {
        toneGenerator = try {
            ToneGenerator(AudioManager.STREAM_MUSIC, 75)
        } catch (_: Exception) {
            null
        }
    }

    fun setSoundEnabled(enabled: Boolean) {
        isEnabled = enabled
        if (!enabled) {
            handler.removeCallbacks(beepRunnable)
        } else if (isActive) {
            handler.removeCallbacks(beepRunnable)
            handler.post(beepRunnable)
        }
    }

    fun isSoundEnabled(): Boolean = isEnabled

    fun start(initialRssi: Int) {
        currentRssi = initialRssi
        if (isActive) return
        isActive = true
        if (isEnabled) {
            handler.removeCallbacks(beepRunnable)
            handler.post(beepRunnable)
        }
    }

    fun updateRssi(rssi: Int) {
        currentRssi = rssi
    }

    fun stop() {
        isActive = false
        handler.removeCallbacks(beepRunnable)
    }

    fun release() {
        stop()
        try {
            toneGenerator?.release()
        } catch (_: Exception) {
        }
        toneGenerator = null
    }

    private fun playToneForRssi(rssi: Int) {
        val gen = toneGenerator ?: return
        val toneType = when {
            rssi >= -48 -> ToneGenerator.TONE_PROP_BEEP2
            rssi >= -65 -> ToneGenerator.TONE_PROP_BEEP
            else -> ToneGenerator.TONE_PROP_ACK
        }
        val durationMs = if (rssi >= -48) 70 else 55
        try {
            gen.startTone(toneType, durationMs)
        } catch (_: Exception) {
        }
    }

    private fun intervalForRssi(rssi: Int): Long {
        return when {
            rssi >= -42 -> 180L
            rssi >= -50 -> 280L
            rssi >= -58 -> 420L
            rssi >= -66 -> 650L
            rssi >= -75 -> 950L
            rssi >= -85 -> 1350L
            else -> 1800L
        }
    }
}
