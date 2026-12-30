package com.jason.roadtrip

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Speaks directions with the phone's own voice, lowering the music while it talks. */
class Voice(c: Context) {
    private val am = c.getSystemService(AudioManager::class.java)
    private val how = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(how).build()
    private var ready = false
    private var waiting: String? = null
    private lateinit var tts: TextToSpeech

    init {
        tts = TextToSpeech(c.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                if (tts.setLanguage(Locale.CANADA) < 0) tts.setLanguage(Locale.US)
                tts.setAudioAttributes(how)
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit
                    override fun onDone(id: String?) { am.abandonAudioFocusRequest(focus) }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { am.abandonAudioFocusRequest(focus) }
                })
                ready = true
                waiting?.let { say(it) }
                waiting = null
            }
        }
    }

    fun say(s: String) {
        if (!ready) {
            waiting = s
            return
        }
        am.requestAudioFocus(focus)
        tts.speak(s, TextToSpeech.QUEUE_FLUSH, null, "turn")
    }

    fun close() {
        am.abandonAudioFocusRequest(focus)
        runCatching { tts.shutdown() }
    }
}
