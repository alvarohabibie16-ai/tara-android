package com.utaraintellegence.tara.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.utaraintellegence.tara.R
import java.util.Locale

class TaraSpeaker(
    context: Context,
    private val onStatus: (String, Boolean) -> Unit,
) : SpeechOutput {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private var pendingText: String? = null
    private var generation = 0

    override fun speak(text: String) {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "TextToSpeech calls must be made on the main thread"
        }
        pendingText = text
        if (ready) {
            speakPending()
        } else if (engine == null) {
            initialize()
        }
    }

    override fun shutdown() {
        generation++
        ready = false
        pendingText = null
        engine?.stop()
        engine?.shutdown()
        engine = null
    }

    private fun initialize() {
        val myGeneration = ++generation
        onStatus(appContext.getString(R.string.tts_preparing), false)
        mainHandler.postDelayed({
            if (myGeneration == generation && !ready) {
                fail(R.string.tts_engine_unavailable)
            }
        }, INIT_TIMEOUT_MS)

        engine = TextToSpeech(appContext) { status ->
            mainHandler.post {
                if (myGeneration == generation) onInitialized(status, myGeneration)
            }
        }
    }

    private fun onInitialized(status: Int, myGeneration: Int) {
        val current = engine ?: return
        if (status != TextToSpeech.SUCCESS) {
            fail(R.string.tts_engine_unavailable)
            return
        }

        when (current.setLanguage(Locale("id", "ID"))) {
            TextToSpeech.LANG_MISSING_DATA -> fail(R.string.tts_language_missing)
            TextToSpeech.LANG_NOT_SUPPORTED -> fail(R.string.tts_language_unsupported)
            else -> {
                current.setOnUtteranceProgressListener(progressListener(myGeneration))
                ready = true
                onStatus(appContext.getString(R.string.tts_ready), false)
                speakPending()
            }
        }
    }

    private fun speakPending() {
        val text = pendingText ?: return
        pendingText = null
        val result = engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        if (result != TextToSpeech.SUCCESS) fail(R.string.tts_speak_failed)
    }

    private fun progressListener(myGeneration: Int) = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            mainHandler.post {
                if (myGeneration == generation) {
                    onStatus(appContext.getString(R.string.tts_done), false)
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            mainHandler.post {
                if (myGeneration == generation) fail(R.string.tts_speak_failed)
            }
        }
    }

    private fun fail(messageId: Int) {
        val message = appContext.getString(messageId)
        Log.w(TAG, message)
        shutdown()
        onStatus(message, true)
    }

    private companion object {
        const val TAG = "TaraSpeaker"
        const val UTTERANCE_ID = "tara-response"
        const val INIT_TIMEOUT_MS = 10_000L
    }
}
