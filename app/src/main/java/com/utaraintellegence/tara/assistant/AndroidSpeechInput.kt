package com.utaraintellegence.tara.assistant

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.Executor

class AndroidSpeechInput(
    context: Context,
    private val onReady: () -> Unit,
    private val onResult: (String) -> Unit,
    private val onRecognitionError: (Int) -> Unit,
) {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var finished = false

    fun start(useOnDeviceRecognition: Boolean, allowOnlineRecognition: Boolean) {
        check(recognizer == null) { "Speech recognition is already active" }
        if (useOnDeviceRecognition &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        ) {
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        } else if (allowOnlineRecognition && SpeechRecognizer.isRecognitionAvailable(appContext)) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
        } else {
            throw IllegalStateException(
                if (allowOnlineRecognition) ERROR_RECOGNIZER_UNAVAILABLE.toString()
                else ERROR_ON_DEVICE_UNAVAILABLE.toString(),
            )
        }

        recognizer?.setRecognitionListener(listener)
        recognizer?.startListening(createRecognitionIntent(useOnDeviceRecognition))
    }

    fun cancel() {
        finished = true
        try {
            recognizer?.cancel()
        } catch (error: RuntimeException) {
            Log.w(TAG, "SpeechRecognizer cancellation failed", error)
        }
        destroyRecognizer()
    }

    private fun createRecognitionIntent(onDevice: Boolean) =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, INDONESIAN_TAG)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, INDONESIAN_TAG)
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            if (onDevice) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            onReady()
        }
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onError(error: Int) {
            if (finished) return
            finished = true
            destroyRecognizer()
            onRecognitionError(error)
        }

        override fun onResults(results: Bundle?) {
            if (finished) return
            finished = true
            val transcript = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            destroyRecognizer()
            if (transcript.isBlank()) {
                onRecognitionError(SpeechRecognizer.ERROR_NO_MATCH)
            } else {
                onResult(transcript)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) = Unit
    }

    private fun destroyRecognizer() {
        val current = recognizer ?: return
        recognizer = null
        try {
            current.setRecognitionListener(null)
        } catch (error: RuntimeException) {
            Log.w(TAG, "SpeechRecognizer listener cleanup failed", error)
        }
        try {
            current.destroy()
        } catch (error: RuntimeException) {
            Log.w(TAG, "SpeechRecognizer cleanup failed", error)
        }
    }

    companion object {
        const val INDONESIAN_TAG = "id-ID"
        const val ERROR_ON_DEVICE_UNAVAILABLE = -1001
        const val ERROR_RECOGNIZER_UNAVAILABLE = -1002
        private const val TAG = "TaraSpeechInput"

        fun checkIndonesianOnDeviceAvailability(
            context: Context,
            callback: (Boolean) -> Unit,
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            ) {
                callback(false)
                return
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                callback(false)
                return
            }

            val offlineRecognizer = try {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } catch (error: RuntimeException) {
                Log.w(TAG, "Offline recognizer could not be created", error)
                callback(false)
                return
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, INDONESIAN_TAG)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, INDONESIAN_TAG)
            }
            val executor: Executor = ContextCompat.getMainExecutor(context)
            try {
                offlineRecognizer.checkRecognitionSupport(
                    intent,
                    executor,
                    object : RecognitionSupportCallback {
                        override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                            val installed = recognitionSupport.installedOnDeviceLanguages
                            val available = installed.any { language ->
                                language.equals(INDONESIAN_TAG, ignoreCase = true) ||
                                    language.equals(Locale("id").toLanguageTag(), ignoreCase = true)
                            }
                            offlineRecognizer.destroy()
                            callback(available)
                        }

                        override fun onError(error: Int) {
                            Log.w(TAG, "Offline language support query failed: $error")
                            offlineRecognizer.destroy()
                            callback(false)
                        }
                    },
                )
            } catch (error: RuntimeException) {
                Log.w(TAG, "Offline language support query could not start", error)
                offlineRecognizer.destroy()
                callback(false)
            }
        }
    }
}
