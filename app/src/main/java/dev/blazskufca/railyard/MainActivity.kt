package dev.blazskufca.railyard

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.blazskufca.railyard.service.RailyardEngine
import dev.blazskufca.railyard.ui.MainScreen
import dev.blazskufca.railyard.ui.RailyardViewModel
import dev.blazskufca.railyard.ui.theme.RailyardTheme

class MainActivity : ComponentActivity() {
    private val viewModel: RailyardViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RailyardTheme {
                MainScreen(viewModel, onFullscreenChange = ::setSystemBarsHidden)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        RailyardEngine.ensureService()
        RailyardEngine.checkStorage() // which the user may have made some of
    }

    private fun setSystemBarsHidden(hidden: Boolean) {
        with(WindowCompat.getInsetsController(window, window.decorView)) {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (hidden) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
    }
}
