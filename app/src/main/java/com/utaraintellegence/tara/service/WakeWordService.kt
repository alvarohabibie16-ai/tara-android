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
import android.util.Log
import androidx.core.app.NotificationCompat
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.OnlineStream
import com.utaraintellegence.tara.MainActivity
import com.utaraintellegence.tara.R
import com.utaraintellegence.tara.assistant.TaraSpeaker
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
            released = true
            try {
                stopRecording()
            } finally {
                try {
                    recorder.release()
                } finally {
                    try {
                        stream.release()
                    } finally {
                        spotter.release()
                    }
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
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var speaker: TaraSpeaker? = null
    private var lastWakeWordAt = 0L
    private var latestStartId = 0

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
                publishStatus(lastStatus ?: getString(R.string.status_starting))
                return START_NOT_STICKY
            }
            if (audioThread?.isAlive == true || worker?.isAlive == true) {
                failStart(getString(R.string.status_still_stopping), startId)
                return START_NOT_STICKY
            }
            runGeneration = ++generation
            isRunning = true
            lastWakeWordAt = 0L
        }

        try {
            acquireWakeLock()
            publishStatus(getString(R.string.status_starting))
            val newWorker = thread(start = false, name = "tara-wake-word") {
                runDetection(runGeneration)
            }
            synchronized(stateLock) {
                worker = newWorker
                audioThread = newWorker
            }
            newWorker.start()
        } catch (error: SecurityException) {
            finishRun(runGeneration, getString(R.string.status_microphone_required), startId)
        } catch (error: RuntimeException) {
            finishRun(runGeneration, getString(R.string.status_model_failed), startId, error)
        }
        return START_NOT_STICKY
    }

    private fun runDetection(runGeneration: Long) {
        var localSession: CaptureSession? = null
        var failure: String? = null
        var failureCause: Throwable? = null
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

            mainHandler.post {
                if (isCurrentRun(runGeneration)) publishStatus(getString(R.string.status_listening))
            }
            processAudio(newSession, runGeneration)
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
            localSession?.release()
            synchronized(stateLock) {
                if (captureSession === localSession) captureSession = null
                if (worker === Thread.currentThread()) worker = null
                if (audioThread === Thread.currentThread()) audioThread = null
            }
            val result = failure
            mainHandler.post {
                if (result != null && isCurrentRun(runGeneration)) {
                    finishRun(runGeneration, result, latestStartId, failureCause)
                }
            }
        }
    }

    private fun createSession(): CaptureSession {
        val spotter = KeywordSpotter(
            assetManager = assets,
            config = createWakeWordSpotterConfig(),
        )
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
                spotter.release()
            }
        }
    }

    private fun processAudio(current: CaptureSession, runGeneration: Long) {
        val buffer = ShortArray(WAKE_WORD_SAMPLE_RATE / 10)
        while (current.active && isCurrentRun(runGeneration)) {
            val count = current.recorder.read(buffer, 0, buffer.size)
            if (count < 0) {
                if (current.active) throw IllegalStateException("AudioRecord.read returned $count")
                return
            }
            if (count == 0) continue

            val samples = FloatArray(count) { buffer[it] / 32768.0f }
            current.stream.acceptWaveform(samples, sampleRate = WAKE_WORD_SAMPLE_RATE)
            while (current.active && current.spotter.isReady(current.stream)) {
                current.spotter.decode(current.stream)
                if (current.spotter.getResult(current.stream).keyword.isNotBlank()) {
                    current.spotter.reset(current.stream)
                    mainHandler.post { onWakeWord(current, runGeneration) }
                }
            }
        }
    }

    private fun onWakeWord(source: CaptureSession, runGeneration: Long) {
        if (!isCurrentRun(runGeneration) || captureSession !== source) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastWakeWordAt < WAKE_WORD_COOLDOWN_MS) return
        lastWakeWordAt = now
        publishStatus(getString(R.string.status_detected))
        getSpeaker().speak(getString(R.string.voice_wake_response))
    }

    private fun getSpeaker(): TaraSpeaker {
        return speaker ?: TaraSpeaker(this) { message, isError ->
            if (isError && isRunning) {
                publishStatus(getString(R.string.status_tts_problem, message))
            }
        }.also { speaker = it }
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
            captureSession?.active = false
        }
        releaseWakeLock()
        leaveForeground()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        publishStatus(status)
        stopSelf(startId)
    }

    private fun failStart(message: String, startId: Int, cause: Throwable? = null) {
        if (cause != null) Log.e(TAG, message, cause)
        isRunning = false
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
            current = captureSession
            captureSession = null
            if (wasRunning) lastStatus = getString(R.string.status_stopped)
        }
        current?.active = false
        current?.stopRecording()
        releaseWakeLock()
        leaveForeground()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        if (wasRunning) sendStatusBroadcast()
    }

    private fun isCurrentRun(runGeneration: Long): Boolean {
        return isRunning && generation == runGeneration
    }

    private fun publishStatus(message: String) {
        lastStatus = message
        if (isRunning) {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(message))
        }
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
            .setContentText(message)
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
            .build()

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

        private val stateLock = Any()

        @Volatile
        var isRunning = false
            private set

        @Volatile
        var lastStatus: String? = null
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
        private const val WAKE_WORD_COOLDOWN_MS = 3_000L
    }
}
