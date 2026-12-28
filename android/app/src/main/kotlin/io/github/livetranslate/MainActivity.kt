package io.github.livetranslate

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.livetranslate.ui.ChatScreen
import io.github.livetranslate.ui.KeepScreenOn
import io.github.livetranslate.ui.LiveTranslateTheme
import io.github.livetranslate.ui.LockNetworkScreen
import io.github.livetranslate.ui.SettingsScreen
import io.github.livetranslate.ui.SetupScreen

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    @SuppressLint("MissingPermission") // checked by hasMicrophone()
    private val askMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (hasMicrophone()) vm.startListening() else vm.notice = UiText(R.string.mic_denied)
    }

    private fun hasMicrophone() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun toggleMicrophone() {
        when {
            vm.listening -> vm.stopListening()
            hasMicrophone() -> vm.startListening()
            else -> askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            LiveTranslateTheme {
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshNetwork() }
                // The system mutes the microphone of apps in the background anyway.
                LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (!isChangingConfigurations) vm.stopListening() }
                if (vm.listening || vm.download.running) KeepScreenOn()

                when (val screen = vm.screen) {
                    is Screen.Setup -> SetupScreen(vm, screen.model, ::openAppSettings)
                    Screen.LockNetwork -> LockNetworkScreen(vm, ::openAppSettings)
                    Screen.Chat -> ChatScreen(vm, ::toggleMicrophone)
                    Screen.Settings -> SettingsScreen(vm, ::openAppSettings)
                }
            }
        }
    }
}

fun formatBytes(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)
