package com.utaraintellegence.tara.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.OnlineStream
import com.utaraintellegence.tara.MainActivity
import com.utaraintellegence.tara.R
import com.utaraintellegence.tara.assistant.AndroidSpeechInput
import com.utaraintellegence.tara.assistant.AssistantDiagnostics
import com.utaraintellegence.tara.assistant.AssistantState
import com.utaraintellegence.tara.assistant.LaunchTarget
import com.utaraintellegence.tara.assistant.TaraSpeaker
import com.utaraintellegence.tara.assistant.VoiceCommand
import com.utaraintellegence.tara.assistant.VoiceCommandProcessor
import com.utaraintellegence.tara.wakeword.WAKE_WORD_SAMPLE_RATE
import com.utaraintellegence.tara.wakeword.WAKE_WORD_TOKENS
import com.utaraintellegence.tara.wakeword.createWakeWordSpotterConfig
import kotlin.concurrent.thread

class WakeWordService : Service() {
    private class CaptureSession(
        val recorder: AudioRecord,
        val spotter: KeywordSpotter,
        val stream: OnlineStream,
    ) {
        @Volatile
        var active = true
        private var released = false

        @Synchronized
        fun stopRecording() {
            if (released) return
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                try {
                    recorder.stop()
                } catch (error: IllegalStateException) {
                    Log.w(TAG, "AudioRecord stop failed", error)
                }
            }
        }

        @Synchronized
        fun release() {
            if (released) return
            try {
                stopRecording()
            } finally {
                released = true
                try {
                    recorder.release()
                } finally {
                    stream.release()
                }
            }
        }

        private companion object {
            const val TAG = "TaraCaptureSession"
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var captureSession: CaptureSession? = null
    @Volatile
    private var cachedSpotter: KeywordSpotter? = null
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var speaker: TaraSpeaker? = null
    private var speechInput: AndroidSpeechInput? = null
    private var commandTimeout: Runnable? = null
    private var lastWakeWordAt = 0L
    private var latestStartId = 0
    private var allowOnlineRecognition = false
    private var onDeviceIndonesianAvailable = false
    private var pendingLaunchTarget: LaunchTarget? = null
    private var wakeWordDetectedAt = 0L
    private var wakeWordRestartRequestedAt = 0L
    private var wakeWordCaptureStartedAt = 0L
    private var sttStartedAt = 0L
    private var ttsStartedAt = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_STOP) {
            stopListening()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_LAUNCH_COMPLETED) {
            pendingLaunchTarget = null
            lastStatus?.let { publishStatus(currentState, it) }
            return START_NOT_STICKY
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            failStart(getString(R.string.status_microphone_required), startId)
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            failStart(getString(R.string.status_notifications_required), startId)
            return START_NOT_STICKY
        }
        allowOnlineRecognition = intent?.getBooleanExtra(EXTRA_ALLOW_ONLINE_RECOGNITION, false) ?: false
        onDeviceIndonesianAvailable =
            intent?.getBooleanExtra(EXTRA_ON_DEVICE_INDONESIAN_AVAILABLE, false) ?: false

        try {
            enterForeground(buildNotification(getString(R.string.notification_preparing)))
        } catch (error: SecurityException) {
            failStart(getString(R.string.status_start_failed, error.message ?: "foreground service"), startId)
            return START_NOT_STICKY
        } catch (error: IllegalStateException) {
            failStart(getString(R.string.status_start_failed, error.message ?: "foreground service"), startId)
            return START_NOT_STICKY
        }

        val runGeneration: Long
        synchronized(stateLock) {
            if (isRunning) {
                publishStatus(currentState, lastStatus ?: getString(R.string.status_starting))
                return START_NOT_STICKY
            }
            if (audioThread?.isAlive == true || worker?.isAlive == true) {
                failStart(getString(R.string.status_still_stopping), startId)
                return START_NOT_STICKY
            }
            runGeneration = ++generation
            isRunning = true
            currentState = AssistantState.STANDBY
            lastWakeWordAt = 0L
        }

        try {
            acquireWakeLock()
            publishStatus(AssistantState.STANDBY, getString(R.string.status_starting))
            startWakeWordCapture(runGeneration)
            getSpeaker().prepare()
        } catch (error: SecurityException) {
            finishRun(runGeneration, getString(R.string.status_microphone_required), startId)
        } catch (error: RuntimeException) {
            finishRun(runGeneration, getString(R.string.status_model_failed), startId, error)
        }
        return START_NOT_STICKY
    }

    private fun startWakeWordCapture(runGeneration: Long) {
        if (!isCurrentRun(runGeneration)) return
        wakeWordRestartRequestedAt = SystemClock.elapsedRealtime()
        synchronized(stateLock) {
            if (worker?.isAlive == true || audioThread?.isAlive == true) return
            currentState = AssistantState.STANDBY
            val newWorker = thread(start = false, name = "tara-wake-word") {
                runDetection(runGeneration)
            }
            worker = newWorker
            audioThread = newWorker
            newWorker.start()
        }
        publishStatus(AssistantState.STANDBY, getString(R.string.status_standby))
    }

    private fun runDetection(runGeneration: Long) {
        var localSession: CaptureSession? = null
        var failure: String? = null
        var failureCause: Throwable? = null
        var detectedWakeWord = false
        try {
            val newSession = createSession()
            localSession = newSession
            synchronized(stateLock) {
                if (!isCurrentRun(runGeneration)) {
                    newSession.stopRecording()
                } else {
                    captureSession = newSession
                }
            }
            if (!isCurrentRun(runGeneration)) return
            wakeWordCaptureStartedAt = SystemClock.elapsedRealtime()
            recordDiagnostic("WAKE_WORD_RESTARTED", wakeWordRestartRequestedAt)

            detectedWakeWord = processAudio(newSession, runGeneration)
        } catch (error: SecurityException) {
            failure = getString(R.string.status_microphone_required)
            failureCause = error
        } catch (error: IllegalStateException) {
            failure = getString(R.string.status_microphone_failed)
            failureCause = error
        } catch (error: RuntimeException) {
            failure = getString(R.string.status_model_failed)
            failureCause = error
        } catch (error: UnsatisfiedLinkError) {
            failure = getString(R.string.status_model_failed)
            failureCause = error
        } finally {
            try {
                localSession?.release()
                if (detectedWakeWord && failure == null) {
                    recordDiagnostic("WAKE_WORD_AUDIO_RELEASED", wakeWordDetectedAt)
                }
            } catch (error: RuntimeException) {
                if (failure == null) {
                    failure = getString(R.string.status_runtime_failed, error.message ?: "audio cleanup")
                    failureCause = error
                } else {
                    Log.e(TAG, "Audio resources could not be fully released", error)
                }
            }
            synchronized(stateLock) {
                if (captureSession === localSession) captureSession = null
                if (worker === Thread.currentThread()) worker = null
                if (audioThread === Thread.currentThread()) audioThread = null
            }
            if (!detectedWakeWord || failure != null || !isCurrentRun(runGeneration)) {
                releaseCachedSpotter(localSession?.spotter)
            }
            val result = failure
            mainHandler.post {
                if (!isCurrentRun(runGeneration)) return@post
                if (result != null) {
                    finishRun(runGeneration, result, latestStartId, failureCause)
                } else if (detectedWakeWord) {
                    onWakeWordDetected(runGeneration)
                }
            }
        }
    }

    private fun createSession(): CaptureSession {
        val spotter = cachedSpotter ?: KeywordSpotter(
            assetManager = assets,
            config = createWakeWordSpotterConfig(),
        ).also { cachedSpotter = it }
        var stream: OnlineStream? = null
        var recorder: AudioRecord? = null
        var success = false
        try {
            val activeStream = spotter.createStream(WAKE_WORD_TOKENS)
            stream = activeStream
            val minBufferBytes = AudioRecord.getMinBufferSize(
                WAKE_WORD_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            check(minBufferBytes > 0) { "AudioRecord returned invalid buffer size: $minBufferBytes" }
            val bufferBytes = maxOf(minBufferBytes * 2, WAKE_WORD_SAMPLE_RATE / 5 * 2)
            val activeRecorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                WAKE_WORD_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
            recorder = activeRecorder
            check(activeRecorder.state == AudioRecord.STATE_INITIALIZED) {
                "AudioRecord could not initialize the microphone"
            }
            activeRecorder.startRecording()
            check(activeRecorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "AudioRecord did not enter recording state"
            }
            success = true
            return CaptureSession(activeRecorder, spotter, activeStream)
        } finally {
            if (!success) {
                recorder?.release()
                stream?.release()
            }
        }
    }

    private fun releaseCachedSpotter(expected: KeywordSpotter? = null) {
        val current = cachedSpotter ?: return
        if (expected != null && current !== expected) return
        cachedSpotter = null
        current.release()
    }

    private fun processAudio(current: CaptureSession, runGeneration: Long): Boolean {
        val buffer = ShortArray(WAKE_WORD_SAMPLE_RATE / 10)
        while (current.active && isCurrentRun(runGeneration)) {
            val count = current.recorder.read(buffer, 0, buffer.size)
            if (count < 0) {
                if (current.active) throw IllegalStateException("AudioRecord.read returned $count")
                return false
            }
            if (count == 0) continue

            val samples = FloatArray(count) { buffer[it] / 32768.0f }
            current.stream.acceptWaveform(samples, sampleRate = WAKE_WORD_SAMPLE_RATE)
            while (current.active && current.spotter.isReady(current.stream)) {
                current.spotter.decode(current.stream)
                if (current.spotter.getResult(current.stream).keyword.isNotBlank()) {
                    current.spotter.reset(current.stream)
                    wakeWordDetectedAt = SystemClock.elapsedRealtime()
                    return true
                }
            }
        }
        return false
    }

    private fun onWakeWordDetected(runGeneration: Long) {
        if (!isCurrentRun(runGeneration) || currentState != AssistantState.STANDBY) return
        val now = SystemClock.elapsedRealtime()
        if (lastWakeWordAt != 0L && now - lastWakeWordAt < WAKE_WORD_COOLDOWN_MS) return
        lastWakeWordAt = now
        recordDiagnostic("WAKE_WORD_DETECTED", wakeWordCaptureStartedAt)
        publishStatus(AssistantState.WAKE_WORD_DETECTED, getString(R.string.status_detected))
        speakForState(
            runGeneration = runGeneration,
            text = getString(R.string.voice_wake_response),
            onComplete = { success ->
                if (success) startCommandRecognition(runGeneration)
                else returnToStandby(runGeneration, getString(R.string.status_tts_failed))
            },
        )
    }

    private fun getSpeaker(): TaraSpeaker {
        return speaker ?: TaraSpeaker(this) { message, isError ->
            if (isError && isRunning) {
                publishStatus(AssistantState.ERROR, getString(R.string.status_tts_problem, message))
            }
        }.also { speaker = it }
    }

    private fun speakForState(
        runGeneration: Long,
        text: String,
        onComplete: (Boolean) -> Unit,
    ) {
        if (!isCurrentRun(runGeneration)) return
        ttsStartedAt = SystemClock.elapsedRealtime()
        recordDiagnostic("TTS_START")
        publishStatus(AssistantState.SPEAKING, getString(R.string.status_speaking))
        getSpeaker().speak(text) { success ->
            if (isCurrentRun(runGeneration)) {
                if (success) recordDiagnostic("TTS_COMPLETED", ttsStartedAt)
                else recordDiagnostic("TTS_ERROR", ttsStartedAt)
                onComplete(success)
            }
        }
    }

    private fun startCommandRecognition(runGeneration: Long) {
        if (!isCurrentRun(runGeneration)) return
        publishStatus(AssistantState.LISTENING, getString(R.string.status_command_listening))
        if (!onDeviceIndonesianAvailable && !allowOnlineRecognition) {
            recordDiagnostic("STT_ERROR")
            reportRecognitionFailure(
                runGeneration,
                getString(R.string.status_offline_unavailable),
                getString(R.string.voice_offline_unavailable),
            )
            return
        }

        val input = AndroidSpeechInput(
            context = this,
            onReady = {
                if (isCurrentRun(runGeneration) && currentState == AssistantState.LISTENING) {
                    recordDiagnostic("STT_READY", sttStartedAt)
                    publishStatus(AssistantState.LISTENING, getString(R.string.status_command_listening))
                }
            },
            onResult = {
                if (isCurrentRun(runGeneration) && currentState == AssistantState.LISTENING) {
                    cancelCommandTimeout()
                    speechInput = null
                    recordDiagnostic("STT_RESULT", sttStartedAt)
                    recordDiagnostic("COMMAND_RECEIVED")
                    processCommand(runGeneration, it)
                }
            },
            onRecognitionError = { error ->
                if (isCurrentRun(runGeneration) && currentState == AssistantState.LISTENING) {
                    cancelCommandTimeout()
                    speechInput = null
                    recordDiagnostic("STT_ERROR", sttStartedAt)
                    val message = when (error) {
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                        SpeechRecognizer.ERROR_NO_MATCH ->
                            getString(R.string.voice_no_speech)
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            getString(R.string.voice_indonesian_offline_unavailable)
                        else -> getString(R.string.voice_recognition_failed)
                    }
                    reportRecognitionFailure(
                        runGeneration,
                        getString(R.string.status_recognition_error),
                        message,
                    )
                }
            },
        )
        speechInput = input
        sttStartedAt = SystemClock.elapsedRealtime()
        recordDiagnostic("STT_START_REQUESTED")
        try {
            input.start(
                useOnDeviceRecognition = onDeviceIndonesianAvailable,
                allowOnlineRecognition = allowOnlineRecognition,
            )
            scheduleCommandTimeout(runGeneration)
        } catch (error: RuntimeException) {
            speechInput?.cancel()
            speechInput = null
            Log.e(TAG, "SpeechRecognizer could not start", error)
            recordDiagnostic("STT_ERROR", sttStartedAt)
            reportRecognitionFailure(
                runGeneration,
                getString(R.string.status_recognition_error),
                getString(R.string.voice_recognition_failed),
            )
        }
    }

    private fun scheduleCommandTimeout(runGeneration: Long) {
        cancelCommandTimeout()
        val timeout = Runnable {
            if (!isCurrentRun(runGeneration) || currentState != AssistantState.LISTENING) return@Runnable
            speechInput?.cancel()
            speechInput = null
            reportRecognitionFailure(
                runGeneration,
                getString(R.string.status_recognition_timeout),
                getString(R.string.voice_no_speech),
            )
        }
        commandTimeout = timeout
        mainHandler.postDelayed(timeout, COMMAND_TIMEOUT_MS)
    }

    private fun cancelCommandTimeout() {
        commandTimeout?.let(mainHandler::removeCallbacks)
        commandTimeout = null
    }

    private fun reportRecognitionFailure(
        runGeneration: Long,
        status: String,
        spokenMessage: String,
    ) {
        if (!isCurrentRun(runGeneration)) return
        publishStatus(AssistantState.ERROR, status)
        speakForState(runGeneration, spokenMessage) {
            returnToStandby(runGeneration, getString(R.string.status_standby))
        }
    }

    private fun processCommand(runGeneration: Long, transcript: String) {
        if (!isCurrentRun(runGeneration)) return
        val commandStartedAt = SystemClock.elapsedRealtime()
        publishStatus(AssistantState.PROCESSING, getString(R.string.status_processing))
        val command = VoiceCommandProcessor().process(transcript)
        recordDiagnostic("COMMAND_PROCESSED", commandStartedAt)
        when (command) {
            is VoiceCommand.Say -> speakForState(runGeneration, command.text) {
                returnToStandby(runGeneration, getString(R.string.status_standby))
            }
            VoiceCommand.StopSession -> speakForState(
                runGeneration,
                getString(R.string.voice_return_to_standby),
            ) {
                returnToStandby(runGeneration, getString(R.string.status_standby))
            }
            is VoiceCommand.Open -> handleOpenCommand(runGeneration, command.target)
        }
    }

    private fun handleOpenCommand(runGeneration: Long, target: LaunchTarget) {
        if (MainActivity.isVisible) {
            if (launchTarget(target)) {
                speakForState(runGeneration, getString(R.string.voice_action_opened)) {
                    returnToStandby(runGeneration, getString(R.string.status_standby))
                }
            } else {
                speakForState(runGeneration, getString(R.string.voice_action_failed)) {
                    returnToStandby(runGeneration, getString(R.string.status_standby))
                }
            }
            return
        }

        pendingLaunchTarget = target
        publishStatus(AssistantState.PROCESSING, getString(R.string.status_tap_notification))
        speakForState(runGeneration, getString(R.string.voice_tap_notification)) {
            returnToStandby(runGeneration, getString(R.string.status_tap_notification))
        }
    }

    private fun launchTarget(target: LaunchTarget): Boolean {
        val intent = when (target) {
            LaunchTarget.CAMERA -> Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
            LaunchTarget.SETTINGS -> Intent(android.provider.Settings.ACTION_SETTINGS)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(packageManager) == null) return false
        return try {
            startActivity(intent)
            true
        } catch (error: SecurityException) {
            Log.w(TAG, "User requested activity could not be opened", error)
            false
        } catch (error: android.content.ActivityNotFoundException) {
            Log.w(TAG, "No activity handles requested action", error)
            false
        }
    }

    private fun returnToStandby(runGeneration: Long, message: String) {
        if (!isCurrentRun(runGeneration)) return
        cancelCommandTimeout()
        speechInput?.cancel()
        speechInput = null
        startWakeWordCapture(runGeneration)
        publishStatus(AssistantState.STANDBY, message)
    }

    private fun acquireWakeLock() {
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "$packageName:TaraWakeWord",
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun finishRun(
        runGeneration: Long,
        status: String,
        startId: Int,
        cause: Throwable? = null,
    ) {
        if (!isCurrentRun(runGeneration)) return
        if (cause != null) Log.e(TAG, status, cause)
        synchronized(stateLock) {
            if (runGeneration != generation) return
            isRunning = false
            currentState = AssistantState.ERROR
            captureSession?.active = false
        }
        cancelCommandTimeout()
        speechInput?.cancel()
        speechInput = null
        releaseCachedSpotter()
        releaseWakeLock()
        leaveForeground()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        publishStatus(AssistantState.ERROR, status)
        stopSelf(startId)
    }

    private fun failStart(message: String, startId: Int, cause: Throwable? = null) {
        if (cause != null) Log.e(TAG, message, cause)
        isRunning = false
        currentState = AssistantState.ERROR
        lastStatus = message
        leaveForeground()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        sendStatusBroadcast()
        stopSelf(startId)
    }

    private fun stopListening() {
        val current: CaptureSession?
        val wasRunning: Boolean
        synchronized(stateLock) {
            wasRunning = isRunning
            generation++
            isRunning = false
            if (wasRunning) currentState = AssistantState.STANDBY
            current = captureSession
            captureSession = null
            if (wasRunning) lastStatus = getString(R.string.status_stopped)
        }
        cancelCommandTimeout()
        speechInput?.cancel()
        speechInput = null
        speaker?.shutdown()
        speaker = null
        current?.active = false
        current?.stopRecording()
        if (worker?.isAlive != true) releaseCachedSpotter()
        releaseWakeLock()
        leaveForeground()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        if (wasRunning) sendStatusBroadcast()
    }

    private fun isCurrentRun(runGeneration: Long): Boolean {
        return isRunning && generation == runGeneration
    }

    private fun publishStatus(state: AssistantState, message: String) {
        currentState = state
        lastStatus = message
        if (isRunning) {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(message))
        }
        sendStatusBroadcast()
    }

    private fun recordDiagnostic(name: String, startedAtMillis: Long? = null) {
        AssistantDiagnostics.record(name, startedAtMillis)
        sendStatusBroadcast()
    }

    private fun sendStatusBroadcast() {
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName))
    }

    private fun enterForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun leaveForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        wakeLock = null
    }

    private fun buildNotification(message: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("${getString(stateLabel(currentState))}: $message")
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    OPEN_REQUEST_CODE,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or immutablePendingIntentFlag(),
                ),
            )
            .addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.action_stop),
                PendingIntent.getService(
                    this,
                    STOP_REQUEST_CODE,
                    Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or immutablePendingIntentFlag(),
                ),
            )
            .apply {
                pendingLaunchTarget?.let { target ->
                    val action = when (target) {
                        LaunchTarget.CAMERA -> MainActivity.ACTION_OPEN_CAMERA
                        LaunchTarget.SETTINGS -> MainActivity.ACTION_OPEN_SETTINGS
                    }
                    addAction(
                        android.R.drawable.ic_menu_view,
                        getString(
                            if (target == LaunchTarget.CAMERA) R.string.action_open_camera
                            else R.string.action_open_settings,
                        ),
                        PendingIntent.getActivity(
                            this@WakeWordService,
                            LAUNCH_REQUEST_CODE,
                            Intent(this@WakeWordService, MainActivity::class.java)
                                .setAction(action)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                            PendingIntent.FLAG_UPDATE_CURRENT or immutablePendingIntentFlag(),
                        ),
                    )
                }
            }
            .build()

    private fun stateLabel(state: AssistantState): Int = when (state) {
        AssistantState.STANDBY -> R.string.state_standby
        AssistantState.WAKE_WORD_DETECTED -> R.string.state_wake_word_detected
        AssistantState.SPEAKING -> R.string.state_speaking
        AssistantState.LISTENING -> R.string.state_listening
        AssistantState.PROCESSING -> R.string.state_processing
        AssistantState.ERROR -> R.string.state_error
    }

    private fun immutablePendingIntentFlag(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_description)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopListening()
        mainHandler.removeCallbacksAndMessages(null)
        speaker?.shutdown()
        speaker = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.utaraintellegence.tara.action.STOP_WAKE_WORD"
        const val ACTION_STATUS = "com.utaraintellegence.tara.action.WAKE_WORD_STATUS"
        const val ACTION_LAUNCH_COMPLETED = "com.utaraintellegence.tara.action.LAUNCH_COMPLETED"
        const val EXTRA_ALLOW_ONLINE_RECOGNITION = "allow_online_recognition"
        const val EXTRA_ON_DEVICE_INDONESIAN_AVAILABLE = "on_device_indonesian_available"

        private val stateLock = Any()

        @Volatile
        var isRunning = false
            private set

        @Volatile
        var lastStatus: String? = null
            private set

        @Volatile
        var currentState = AssistantState.STANDBY
            private set

        @Volatile
        private var generation = 0L

        @Volatile
        private var audioThread: Thread? = null

        private const val TAG = "TaraWakeWord"
        private const val CHANNEL_ID = "tara_wake_word"
        private const val NOTIFICATION_ID = 8201
        private const val OPEN_REQUEST_CODE = 8202
        private const val STOP_REQUEST_CODE = 8203
        private const val LAUNCH_REQUEST_CODE = 8204
        private const val WAKE_WORD_COOLDOWN_MS = 3_000L
        private const val COMMAND_TIMEOUT_MS = 15_000L
    }
}
