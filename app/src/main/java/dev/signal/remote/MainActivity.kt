package dev.signal.remote

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import dev.signal.remote.protocol.PairingPrompt
import dev.signal.remote.ui.screens.RemoteScreen
import dev.signal.remote.ui.screens.RemoteViewModel
import dev.signal.remote.ui.theme.SignalTheme

class MainActivity : ComponentActivity() {
    private val model: RemoteViewModel by viewModels()
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // Keep pairing codes and saved TV data out of screenshots and the recent-apps preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(0xFF07080B.toInt())
        )
        setContent {
            SignalTheme {
                LaunchedEffect(Unit) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        withFrameNanos { }
                        withFrameNanos { }
                        model.activate()
                        try {
                            awaitCancellation()
                        } finally {
                            model.deactivate()
                        }
                    }
                }
                LaunchedEffect(Unit) {
                    model.session.collect { session ->
                        val pairingCode = session.prompt?.let { it != PairingPrompt.TvApproval } == true
                        val secure = WindowManager.LayoutParams.FLAG_SECURE
                        window.setFlags(if (pairingCode) secure else 0, secure)
                    }
                }
                RemoteScreen(model) {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                        !getPreferences(MODE_PRIVATE).getBoolean("notification_requested", false)
                    ) {
                        getPreferences(MODE_PRIVATE).edit { putBoolean("notification_requested", true) }
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
        }
    }
}
