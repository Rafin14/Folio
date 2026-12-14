package dev.folio.scanner.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer

internal object FolioMotion {
    const val TabDuration = 280
    private const val Enter = 240
    private const val Exit = 200
    private const val DocumentEnter = 300
    private const val DocumentExit = 260

    fun enterLayer() = tween<Float>(180, easing = LinearOutSlowInEasing)
    fun enterLayerSize() = tween<IntSize>(180, easing = FastOutSlowInEasing)

    fun enter(direction: Int, tab: Boolean = false, document: Boolean = false, reveal: Boolean = true): EnterTransition {
        if (document) return if (!reveal) EnterTransition.None else
            fadeIn(tween(DocumentEnter, easing = FastOutSlowInEasing)) +
                scaleIn(tween(DocumentEnter, easing = LinearOutSlowInEasing), initialScale = .984f)
        val duration = if (tab) TabDuration else Enter
        val fade = if (tab || reveal) fadeIn(tween(duration, easing = LinearOutSlowInEasing)) else EnterTransition.None
        return if (tab) fade else fade + slideInHorizontally(tween(duration, easing = FastOutSlowInEasing)) {
            direction * it / 24
        }
    }

    fun exit(direction: Int, tab: Boolean = false, document: Boolean = false, conceal: Boolean = true): ExitTransition {
        if (document) return if (!conceal) ExitTransition.None else
            fadeOut(tween(DocumentExit, easing = FastOutSlowInEasing)) +
                scaleOut(tween(DocumentExit, easing = FastOutSlowInEasing), targetScale = .984f)
        val duration = if (tab) TabDuration else Exit
        val fade = if (tab || conceal) fadeOut(tween(duration, easing = FastOutSlowInEasing)) else ExitTransition.None
        return if (tab) fade else fade + slideOutHorizontally(tween(duration, easing = FastOutSlowInEasing)) {
            direction * it / 40
        }
    }

    fun galleryReveal() = tween<Float>(DocumentEnter, easing = FastOutSlowInEasing)

    fun previewReveal() = tween<Float>(160, easing = FastOutSlowInEasing)
}

@Composable
internal fun folioSectionEntrance(section: Any? = Unit, animateInitial: Boolean = true): Modifier {
    val amount = remember { Animatable(if (animateInitial) 0f else 1f) }
    var hasShown by remember { mutableStateOf(false) }
    LaunchedEffect(section) {
        if (hasShown && amount.value == 1f) amount.snapTo(0f)
        hasShown = true
        amount.animateTo(1f, FolioMotion.enterLayer())
    }
    return Modifier.graphicsLayer {
        alpha = .88f + .12f * amount.value
        translationY = (1f - amount.value) * 4.dp.toPx()
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}
