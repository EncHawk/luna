package app.luna.chess.ui.loading

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.luna.chess.R
import app.luna.chess.di.Startup
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The knight leaves the logo, lands and makes one move; when everything is ready at once, the app opens then. */
private const val MIN_MILLIS = (FIRST_LANDING + MOVE).toLong()
/** For players who turned animations off in Android: long enough not to flash. */
private const val MIN_STILL_MILLIS = 600L
/** The board, games and settings work without Stockfish, so a very slow start never locks the player out. */
private const val MAX_MILLIS = 10_000L
private const val SLOW_MILLIS = 2_500L
private const val OPEN_MILLIS = 480
/** What is happening is only worth reading when the start takes longer than the animation. */
private const val MESSAGE_AT = 1_250f

/** Shows [LoadingScreen] until the app has started, then the moon opens onto [content]. Not shown again while the app stays in memory. */
@Composable
fun LoadingGate(startup: StateFlow<Startup>, onDone: () -> Unit = {}, content: @Composable () -> Unit) {
    var done by rememberSaveable { mutableStateOf(startup.value == Startup.READY) }
    var covered by remember { mutableStateOf(!done) }
    var step by remember { mutableStateOf(startup.value) }
    val moving = remember { ValueAnimator.areAnimatorsEnabled() }
    val open = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (!done) {
            val began = System.nanoTime()
            withTimeoutOrNull(MAX_MILLIS) { startup.first { step = it; it == Startup.READY } }
            delay((if (moving) MIN_MILLIS else MIN_STILL_MILLIS) - (System.nanoTime() - began) / 1_000_000)
            done = true
            repeat(2) { withFrameNanos {} } // the app's first frame is a slow one; it must not eat the opening
            open.animateTo(1f, tween(OPEN_MILLIS, easing = LinearEasing))
            covered = false
        }
        onDone()
    }
    Box(Modifier.fillMaxSize()) {
        if (done) content()
        if (covered) Box(
            Modifier.fillMaxSize()
                .graphicsLayer { if (!moving) alpha = 1 - open.value }
                .drawWithContent { moonOpens(if (moving) open.value else 0f) { this@drawWithContent.drawContent() } },
        ) { LoadingScreen(step) }
    }
}

/** Starts as the logo, exactly where Android's splash screen left it; then the knight jumps out and goes round the moon. */
@Composable
fun LoadingScreen(step: Startup, startSlow: Boolean = false) {
    val moving = remember { ValueAnimator.areAnimatorsEnabled() }
    var time by remember { mutableFloatStateOf(if (moving) 0f else MESSAGE_AT + 300) }
    var slow by remember { mutableStateOf(startSlow) }
    LaunchedEffect(Unit) { delay(SLOW_MILLIS); slow = true }
    LaunchedEffect(Unit) {
        if (!moving) return@LaunchedEffect
        var last = withInfiniteAnimationFrameMillis { it }
        // While the phone is busy starting the app, a late frame slows the knight down instead of making it skip.
        while (true) withInfiniteAnimationFrameMillis { now -> time += (now - last).coerceAtMost(34); last = now }
    }
    // Swallows taps, so nothing underneath is pressed while the moon opens.
    BoxWithConstraints(Modifier.fillMaxSize().background(colorResource(R.color.luna_night)).pointerInput(Unit) { detectTapGestures {} }) {
        Canvas(Modifier.fillMaxSize()) { knightsCircuit(time) }
        Column(
            Modifier.align(Alignment.TopCenter).padding(top = maxHeight / 2 + 112.dp, start = 24.dp, end = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Name(stringResource(R.string.app_name)) { time }
            Text(
                message(step, slow), color = Color(0xFFC9BFF2), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.graphicsLayer { alpha = ((time - MESSAGE_AT) / 250).coerceIn(0f, 1f) },
            )
        }
    }
}

/** The app's name; its letters jump up one after another. */
@Composable
private fun Name(name: String, time: () -> Float) {
    val style = MaterialTheme.typography.headlineMedium.copy(color = Color.White, fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val laid = remember(name, style) { measurer.measure(name, style) }
    val (width, height) = with(LocalDensity.current) { laid.size.width.toDp() to laid.size.height.toDp() }
    Canvas(Modifier.size(width, height).semantics { text = AnnotatedString(name) }) {
        name.indices.forEach { i ->
            val x = ((time() - 470 - i * 42) / 360).coerceIn(0f, 1f)
            if (x == 0f) return@forEach
            val box = laid.getBoundingBox(i)
            translate(top = (1 - springy(x)) * 26.dp.toPx()) {
                clipRect(box.left, -size.height, box.right, size.height * 2) { drawText(laid, alpha = (x * 2.5f).coerceAtMost(1f)) }
            }
        }
    }
}

private fun message(step: Startup, slow: Boolean) = when {
    step == Startup.SETTINGS -> "Setting up the board…"
    step == Startup.ENGINE && slow -> "Waking Stockfish… The first start takes a little longer."
    step == Startup.ENGINE -> "Waking Stockfish…"
    else -> "Ready"
}

@Preview(widthDp = 400, heightDp = 860)
@Composable
private fun LoadingScreenPreview() = LoadingScreen(Startup.ENGINE)
