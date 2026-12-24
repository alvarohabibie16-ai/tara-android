package com.utaraintellegence.tara

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.utaraintellegence.tara.assistant.AssistantDiagnostics
import com.utaraintellegence.tara.assistant.AndroidSpeechInput
import com.utaraintellegence.tara.assistant.AssistantState
import com.utaraintellegence.tara.assistant.TaraSpeaker
import com.utaraintellegence.tara.databinding.ActivityMainBinding
import com.utaraintellegence.tara.service.WakeWordService

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var speaker: TaraSpeaker? = null
    private var receiverRegistered = false
    private var offlineSupportCheckInProgress = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            renderServiceState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }

        binding.startButton.setOnClickListener { requestPermissionsThenStart() }
        binding.stopButton.setOnClickListener { stopWakeWordService() }
        binding.testVoiceButton.setOnClickListener { testVoice() }
        handleExternalAction(intent)
    }

    override fun onStart() {
        super.onStart()
        isVisible = true
        val filter = IntentFilter(WakeWordService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(statusReceiver, filter)
        }
        receiverRegistered = true
        renderServiceState()
    }

    override fun onStop() {
        isVisible = false
        if (receiverRegistered) {
            unregisterReceiver(statusReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleExternalAction(intent)
    }

    override fun onDestroy() {
        speaker?.shutdown()
        speaker = null
        super.onDestroy()
    }

    private fun renderServiceState() {
        val state = WakeWordService.currentState
        val stateLabel = when (state) {
            AssistantState.STANDBY -> R.string.state_standby
            AssistantState.WAKE_WORD_DETECTED -> R.string.state_wake_word_detected
            AssistantState.SPEAKING -> R.string.state_speaking
            AssistantState.LISTENING -> R.string.state_listening
            AssistantState.PROCESSING -> R.string.state_processing
            AssistantState.ERROR -> R.string.state_error
        }
        val message = WakeWordService.lastStatus ?: getString(R.string.status_ready)
        binding.statusText.text = getString(R.string.state_and_status, getString(stateLabel), message)
        binding.diagnosticsText.text = AssistantDiagnostics.snapshot()
            .take(12)
            .joinToString(separator = "\n") { it.displayText() }
            .ifBlank { getString(R.string.diagnostics_empty) }
        binding.startButton.isEnabled = !WakeWordService.isRunning
        binding.stopButton.isEnabled = WakeWordService.isRunning
    }

    private fun testVoice() {
        val current = speaker ?: TaraSpeaker(this) { message, _ ->
            binding.ttsStatus.text = message
        }.also { speaker = it }
        current.speak(getString(R.string.voice_wake_response))
    }

    private fun requestPermissionsThenStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATIONS,
            )
            return
        }
        requestMicrophonePermissionThenStart()
    }

    private fun requestMicrophonePermissionThenStart() {
        if (ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_MICROPHONE,
            )
            return
        }
        startWakeWordService()
    }

    private fun startWakeWordService() {
        if (offlineSupportCheckInProgress) return
        offlineSupportCheckInProgress = true
        binding.startButton.isEnabled = false
        binding.statusText.text = getString(R.string.status_checking_offline)
        var supportCheckFinished = false
        val resultTimeout = Runnable {
            if (!supportCheckFinished && !isFinishing && !isDestroyed) {
                supportCheckFinished = true
                offlineSupportCheckInProgress = false
                binding.startButton.isEnabled = true
                askOnlineRecognitionConsent()
            }
        }
        window.decorView.postDelayed(resultTimeout, OFFLINE_SUPPORT_TIMEOUT_MS)
        AndroidSpeechInput.checkIndonesianOnDeviceAvailability(this) { offlineAvailable ->
            if (supportCheckFinished) return@checkIndonesianOnDeviceAvailability
            supportCheckFinished = true
            offlineSupportCheckInProgress = false
            window.decorView.removeCallbacks(resultTimeout)
            if (isFinishing || isDestroyed) return@checkIndonesianOnDeviceAvailability
            if (offlineAvailable) {
                startWakeWordService(
                    allowOnlineRecognition = false,
                    onDeviceIndonesianAvailable = true,
                )
            } else {
                askOnlineRecognitionConsent(onDeviceIndonesianAvailable = false)
            }
        }
    }

    private fun askOnlineRecognitionConsent(onDeviceIndonesianAvailable: Boolean = false) {
        binding.startButton.isEnabled = true
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.online_stt_consent_title)
            .setMessage(R.string.online_stt_consent_message)
            .setPositiveButton(R.string.online_stt_consent_allow) { _, _ ->
                startWakeWordService(
                    allowOnlineRecognition = true,
                    onDeviceIndonesianAvailable = onDeviceIndonesianAvailable,
                )
            }
            .setNegativeButton(R.string.online_stt_consent_offline_only) { _, _ ->
                startWakeWordService(
                    allowOnlineRecognition = false,
                    onDeviceIndonesianAvailable = onDeviceIndonesianAvailable,
                )
            }
            .setNeutralButton(R.string.cancel) { dialog, _ -> dialog.dismiss() }
            .show()
    }

    private fun startWakeWordService(
        allowOnlineRecognition: Boolean,
        onDeviceIndonesianAvailable: Boolean,
    ) {
        val intent = Intent(this, WakeWordService::class.java)
            .putExtra(WakeWordService.EXTRA_ALLOW_ONLINE_RECOGNITION, allowOnlineRecognition)
            .putExtra(
                WakeWordService.EXTRA_ON_DEVICE_INDONESIAN_AVAILABLE,
                onDeviceIndonesianAvailable,
            )
        try {
            ContextCompat.startForegroundService(this, intent)
            binding.startButton.isEnabled = false
            binding.statusText.text = getString(R.string.status_starting)
        } catch (error: SecurityException) {
            binding.startButton.isEnabled = true
            binding.statusText.text =
                getString(R.string.status_start_failed, error.message ?: "permission")
        } catch (error: IllegalStateException) {
            binding.startButton.isEnabled = true
            binding.statusText.text =
                getString(R.string.status_start_failed, error.message ?: "service")
        }
    }

    private fun stopWakeWordService() {
        val intent = Intent(this, WakeWordService::class.java).setAction(WakeWordService.ACTION_STOP)
        try {
            startService(intent)
        } catch (error: IllegalStateException) {
            binding.statusText.text =
                getString(R.string.status_start_failed, error.message ?: "service")
        }
    }

    private fun handleExternalAction(intent: Intent?) {
        val targetIntent = when (intent?.action) {
            ACTION_OPEN_CAMERA -> Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            ACTION_OPEN_SETTINGS -> Intent(Settings.ACTION_SETTINGS)
            else -> null
        } ?: return

        val message = if (targetIntent.resolveActivity(packageManager) == null) {
            getString(R.string.status_action_unavailable)
        } else {
            try {
                startActivity(targetIntent)
                getString(R.string.status_action_opened)
            } catch (error: SecurityException) {
                Log.w(TAG, "Requested Android activity could not be opened", error)
                getString(R.string.status_action_unavailable)
            } catch (error: android.content.ActivityNotFoundException) {
                Log.w(TAG, "No Android activity handles the requested action", error)
                getString(R.string.status_action_unavailable)
            }
        }
        binding.statusText.text = message
        if (WakeWordService.isRunning) {
            startService(Intent(this, WakeWordService::class.java).setAction(WakeWordService.ACTION_LAUNCH_COMPLETED))
        }
    }

    @Deprecated("Required by Android runtime permission callback")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQUEST_NOTIFICATIONS -> {
                if (granted) requestMicrophonePermissionThenStart()
                else binding.statusText.text = getString(R.string.status_notifications_required)
            }
            REQUEST_MICROPHONE -> {
                if (granted) startWakeWordService()
                else binding.statusText.text = getString(R.string.status_microphone_required)
            }
        }
    }

    companion object {
        const val TAG = "TaraMainActivity"
        const val REQUEST_NOTIFICATIONS = 301
        const val REQUEST_MICROPHONE = 302
        const val OFFLINE_SUPPORT_TIMEOUT_MS = 5_000L
        const val ACTION_OPEN_CAMERA = "com.utaraintellegence.tara.action.OPEN_CAMERA"
        const val ACTION_OPEN_SETTINGS = "com.utaraintellegence.tara.action.OPEN_SETTINGS"

        @Volatile
        var isVisible = false
    }
}
