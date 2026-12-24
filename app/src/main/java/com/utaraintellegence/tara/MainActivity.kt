package com.utaraintellegence.tara

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.utaraintellegence.tara.assistant.TaraSpeaker
import com.utaraintellegence.tara.databinding.ActivityMainBinding
import com.utaraintellegence.tara.service.WakeWordService

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var speaker: TaraSpeaker? = null
    private var receiverRegistered = false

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
    }

    override fun onStart() {
        super.onStart()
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
        if (receiverRegistered) {
            unregisterReceiver(statusReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        speaker?.shutdown()
        speaker = null
        super.onDestroy()
    }

    private fun renderServiceState() {
        binding.statusText.text = WakeWordService.lastStatus ?: getString(R.string.status_ready)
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
        val intent = Intent(this, WakeWordService::class.java)
        try {
            ContextCompat.startForegroundService(this, intent)
            binding.statusText.text = getString(R.string.status_starting)
        } catch (error: SecurityException) {
            binding.statusText.text =
                getString(R.string.status_start_failed, error.message ?: "permission")
        } catch (error: IllegalStateException) {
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

    private companion object {
        const val REQUEST_NOTIFICATIONS = 301
        const val REQUEST_MICROPHONE = 302
    }
}
