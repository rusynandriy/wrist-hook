package com.rusyn.wristhook.answers

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/** Reads an answer aloud with the watch's own voice, offline. [onChange] says whether it is talking. */
class Speaker(private val context: Context, private val onChange: (Boolean) -> Unit, private val onUnavailable: () -> Unit) {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var queued: String? = null

    fun say(text: String) {
        queued = text
        if (ready) return start()
        if (tts != null) return
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) start() else {
                tts?.shutdown()
                tts = null
                onUnavailable()
            }
        }
    }

    private fun start() {
        val text = queued ?: return
        queued = null
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = onChange(true)
            override fun onDone(id: String?) = onChange(false)
            @Deprecated("Deprecated in Java") override fun onError(id: String?) = onChange(false)
            override fun onStop(id: String?, interrupted: Boolean) = onChange(false)
        })
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "answer") != TextToSpeech.SUCCESS) onUnavailable()
    }

    fun stop() {
        queued = null
        tts?.stop()
    }

    fun release() {
        tts?.shutdown()
        tts = null
        ready = false
    }
}
