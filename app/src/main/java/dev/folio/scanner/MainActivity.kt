package dev.folio.scanner

import android.os.Bundle
import android.os.Build
import android.animation.ValueAnimator
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint
import dev.folio.scanner.ui.FolioApp
import dev.folio.scanner.ui.LibraryViewModel

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val model: LibraryViewModel by viewModels()
    override fun onUserInteraction() {
        super.onUserInteraction()
        dev.folio.scanner.ocr.OcrActivity.interacted()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Start Room before composing navigation. Fast launches never wait on a timer.
        val library = model
        val ready = lifecycleScope.launch {
            if (savedInstanceState == null) library.prepareLibrary()
        }
        val animateLaunch = savedInstanceState == null && ValueAnimator.areAnimatorsEnabled()
        if (Build.VERSION.SDK_INT >= 31 && animateLaunch) {
            splashScreen.setOnExitAnimationListener { splash ->
                lifecycleScope.launch {
                    // Slow storage must never block interaction indefinitely.
                    withTimeoutOrNull(180L) { ready.join() }
                    splash.iconView?.animate()?.scaleX(.88f)?.scaleY(.88f)?.setDuration(215L)?.start()
                    splash.animate().alpha(0f).setDuration(215L)
                        .setInterpolator(android.view.animation.DecelerateInterpolator())
                        .withEndAction { splash.remove() }.start()
                }
            }
        }
        setContent {
            val entrance = remember { Animatable(if (animateLaunch) 0f else 1f) }
            LaunchedEffect(Unit) {
                if (animateLaunch) {
                    // Runs alongside the system splash exit, never in series with it.
                    withTimeoutOrNull(180L) { ready.join() }
                    entrance.animateTo(1f, tween(290, easing = LinearOutSlowInEasing))
                }
            }
            Box(Modifier.fillMaxSize().graphicsLayer {
                val remaining = 1f - entrance.value
                alpha = 1f - .32f * remaining
                translationY = 12.dp.toPx() * remaining
                scaleX = 1f - .018f * remaining
                scaleY = scaleX
            }) { FolioApp(library) }
        }
    }
}
