package com.sunwenqing.plainpad

import android.media.AudioManager
import android.media.ToneGenerator

/** 轻量打字机按键音，不依赖音频资源。 */
object TypewriterSound {

    private var tone: ToneGenerator? = null

    fun play() {
        try {
            val generator = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 30).also {
                tone = it
            }
            generator.startTone(ToneGenerator.TONE_PROP_BEEP2, 12)
        } catch (_: Exception) {
            release()
        }
    }

    fun release() {
        try {
            tone?.release()
        } catch (_: Exception) {
        }
        tone = null
    }
}
