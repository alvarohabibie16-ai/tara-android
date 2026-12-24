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
    private var pendingCompletion: ((Boolean) -> Unit)? = null
    private var initializationTimeout: Runnable? = null
    private var utteranceTimeout: Runnable? = null
    private var generation = 0

    override fun speak(text: String) {
        speak(text) {}
    }

    fun prepare() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "TextToSpeech calls must be made on the main thread"
        }
        if (engine == null) initialize()
    }

    fun speak(text: String, onComplete: (Boolean) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "TextToSpeech calls must be made on the main thread"
        }
        pendingText = text
        pendingCompletion = onComplete
        if (ready) {
            speakPending()
        } else prepare()
    }

    override fun shutdown() {
        generation++
        ready = false
        pendingText = null
        pendingCompletion = null
        initializationTimeout?.let(mainHandler::removeCallbacks)
        initializationTimeout = null
        utteranceTimeout?.let(mainHandler::removeCallbacks)
        utteranceTimeout = null
        engine?.stop()
        engine?.shutdown()
        engine = null
    }

    private fun initialize() {
        val myGeneration = ++generation
        onStatus(appContext.getString(R.string.tts_preparing), false)
        val timeout = Runnable {
            if (myGeneration == generation && !ready) {
                fail(R.string.tts_engine_unavailable)
            }
        }
        initializationTimeout = timeout
        mainHandler.postDelayed(timeout, INIT_TIMEOUT_MS)

        try {
            engine = TextToSpeech(appContext) { status ->
                mainHandler.post {
                    if (myGeneration == generation) onInitialized(status, myGeneration)
                }
            }
        } catch (error: RuntimeException) {
            Log.e(TAG, "Text-to-Speech engine could not be created", error)
            fail(R.string.tts_engine_unavailable)
        }
    }

    private fun onInitialized(status: Int, myGeneration: Int) {
        initializationTimeout?.let(mainHandler::removeCallbacks)
        initializationTimeout = null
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
        if (result != TextToSpeech.SUCCESS) {
            fail(R.string.tts_speak_failed)
        } else {
            val myGeneration = generation
            val timeout = Runnable {
                if (myGeneration == generation && pendingCompletion != null) {
                    fail(R.string.tts_speak_failed)
                }
            }
            utteranceTimeout = timeout
            mainHandler.postDelayed(timeout, UTTERANCE_TIMEOUT_MS)
        }
    }

    private fun progressListener(myGeneration: Int) = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            mainHandler.post {
                if (myGeneration == generation) {
                    utteranceTimeout?.let(mainHandler::removeCallbacks)
                    utteranceTimeout = null
                    onStatus(appContext.getString(R.string.tts_done), false)
                    complete(true)
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            mainHandler.post {
                if (myGeneration == generation) fail(R.string.tts_speak_failed)
            }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            mainHandler.post {
                if (myGeneration == generation) fail(R.string.tts_speak_failed)
            }
        }
    }

    private fun fail(messageId: Int) {
        val message = appContext.getString(messageId)
        Log.w(TAG, message)
        val completion = pendingCompletion
        pendingCompletion = null
        shutdown()
        onStatus(message, true)
        completion?.invoke(false)
    }

    private fun complete(success: Boolean) {
        utteranceTimeout?.let(mainHandler::removeCallbacks)
        utteranceTimeout = null
        val completion = pendingCompletion
        pendingCompletion = null
        completion?.invoke(success)
    }

    private companion object {
        const val TAG = "TaraSpeaker"
        const val UTTERANCE_ID = "tara-response"
        const val INIT_TIMEOUT_MS = 10_000L
        const val UTTERANCE_TIMEOUT_MS = 20_000L
    }
}
