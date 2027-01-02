package app.luna.chess.ui.welcome

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * The demos of the welcome cards: pictures of the real app (assets/tour, made by TourRecorder) that are played as a film.
 * The cursor goes to what is tapped, and the picture moves along with it, so the place that matters is always in view.
 */

/** One picture of the app and where the cursor goes on it, as a share of its width and height. After a [tap] comes the next one. */
internal data class DemoFrame(val file: String, val step: Int, val x: Float, val y: Float, val tap: Boolean)

/** When everything in a demo happens. All times in milliseconds. */
internal class DemoTiming(val frames: List<DemoFrame>) {
    val starts: List<Float>
    val length: Float
    init {
        var at = 0f
        starts = frames.mapIndexed { i, f ->
            at.also {
                at += GO + if (f.tap) REST + TAP else LOOK
                if (i == 0 || frames[i - 1].step != f.step) at += READ // time for the new step's words
            }
        }
        length = at + END
    }
    fun index(t: Float) = starts.indexOfLast { it <= t }.coerceAtLeast(0)
    private fun end(i: Int) = starts.getOrElse(i + 1) { length }

    fun cursor(t: Float): Offset {
        val i = index(t)
        val to = Offset(frames[i].x, frames[i].y)
        val from = if (i == 0) Offset(0.5f, 0.62f) else Offset(frames[i - 1].x, frames[i - 1].y)
        val x = ((t - starts[i] - PAUSE) / (GO - PAUSE)).coerceIn(0f, 1f)
        return ease(x).let { Offset(lerp(from.x, to.x, it), lerp(from.y, to.y, it)) }
    }
    /** 0 before the tap, 1 when the next picture comes. */
    fun tap(t: Float): Float { val i = index(t); return if (!frames[i].tap) 0f else ((t - end(i) + TAP) / TAP).coerceIn(0f, 1f) }
    /** 0 when the picture has just changed, 1 when nothing of the last one is left. */
    fun fresh(t: Float): Float = ((t - starts[index(t)]) / FADE).coerceIn(0f, 1f)
    fun zoom(t: Float): Float {
        fun of(i: Int) = if (frames[i].tap) 1.2f else 1.04f
        val i = index(t)
        return lerp(if (i == 0) 1f else of(i - 1), of(i), ease(((t - starts[i]) / GO).coerceIn(0f, 1f)))
    }
    /** A step's first moment with the cursor where it belongs. */
    fun startOf(step: Int) = starts[frames.indexOfFirst { it.step == step }.coerceAtLeast(0)] + GO

    companion object {
        const val PAUSE = 180f; const val GO = 900f; const val REST = 260f; const val TAP = 260f; const val LOOK = 1_900f; const val READ = 500f; const val END = 900f; const val FADE = 220f
        private fun ease(x: Float) = x * x * (3 - 2 * x)

        /** Lines of "clip file step x y tap|look". */
        fun read(text: String, clip: String) = DemoTiming(
            text.lines().map { it.split(' ') }.filter { it[0] == clip }.map { DemoFrame(it[1], it[2].toInt(), it[3].toFloat(), it[4].toFloat(), it[5] == "tap") },
        )
    }
}

@Stable
internal class Demo(val timing: DemoTiming) {
    var time by mutableFloatStateOf(0f)
    var paused by mutableStateOf(false)
    val pictures = mutableStateMapOf<String, ImageBitmap>()
    val step by derivedStateOf { timing.frames[timing.index(time)].step }
    fun show(step: Int) { time = timing.startOf(step) }
}

private const val FOLDER = "tour"
private fun AssetManager.picture(file: String): ImageBitmap? = runCatching { open("$FOLDER/$file").use { BitmapFactory.decodeStream(it) }?.asImageBitmap() }.getOrNull()

/** Plays while [playing], from the start each time the card comes back. Only the card in the middle ([near]) keeps all its pictures in memory. */
@Composable
internal fun rememberDemo(clip: String, playing: Boolean, near: Boolean): Demo {
    val assets = LocalContext.current.assets
    val demo = remember(clip) { Demo(DemoTiming.read(assets.open("$FOLDER/tour.txt").bufferedReader().use { it.readText() }, clip)) }
    LaunchedEffect(demo, near) {
        val files = demo.timing.frames.map { it.file }
        if (!near) { demo.time = 0f; demo.paused = false; files.drop(1).forEach(demo.pictures::remove) }
        for (file in if (near) files else files.take(1)) if (file !in demo.pictures) withContext(Dispatchers.IO) { assets.picture(file) }?.let { demo.pictures[file] = it }
    }
    LaunchedEffect(demo, playing, demo.paused) {
        if (!playing || demo.paused) return@LaunchedEffect
        var last = withInfiniteAnimationFrameMillis { it }
        while (true) withInfiniteAnimationFrameMillis { now -> demo.time = (demo.time + (now - last).coerceAtMost(34)) % demo.timing.length; last = now }
    }
    return demo
}

/** The app on a small phone. A tap stops the demo and starts it again. */
@Composable
internal fun DemoPlayer(demo: Demo, title: String, sky: () -> Float, modifier: Modifier) {
    val ready = demo.pictures.size == demo.timing.frames.size
    Canvas(
        modifier.clip(RoundedCornerShape(bottomStart = 26.dp, bottomEnd = 26.dp)).pointerInput(demo) { detectTapGestures { demo.paused = !demo.paused } }
            .semantics { contentDescription = if (ready) "Demo: $title" else "Demo is loading" },
    ) {
        demoSky(sky())
        val side = 20.dp.toPx(); val top = 16.dp.toPx()
        val screen = Rect(side, top, size.width - side, size.height + 24.dp.toPx())
        val corner = CornerRadius(22.dp.toPx())
        val rim = 5.dp.toPx()
        drawRoundRect(Color(0xFF1A0B45).copy(alpha = 0.35f), screen.topLeft + Offset(-rim, rim), Size(screen.width + 2 * rim, screen.height), CornerRadius(corner.x + rim))
        drawRoundRect(Ink, screen.topLeft - Offset(rim, rim), Size(screen.width + 2 * rim, screen.height + rim), CornerRadius(corner.x + rim))
        clipPath(Path().apply { addRoundRect(RoundRect(screen, corner)) }) {
            drawRect(Mist, screen.topLeft, screen.size)
            film(demo, Rect(screen.left, screen.top, screen.right, size.height))
        }
        if (demo.paused) {
            drawCircle(Ink.copy(alpha = 0.72f), 30.dp.toPx(), center)
            val r = 13.dp.toPx()
            drawPath(Path().apply { moveTo(center.x - r * 0.6f, center.y - r); lineTo(center.x + r, center.y); lineTo(center.x - r * 0.6f, center.y + r); close() }, Color.White)
        }
    }
}

private fun DrawScope.film(demo: Demo, view: Rect) {
    val t = demo.time
    val timing = demo.timing
    val i = timing.index(t)
    val now = demo.pictures[timing.frames[i].file] ?: demo.pictures[timing.frames[0].file] ?: return
    val before = if (i > 0) demo.pictures[timing.frames[i - 1].file] else null
    val width = view.width * timing.zoom(t)
    val height = width * now.height / now.width
    // The camera comes a moment after the cursor, and never shows anything beside the screen.
    val eye = timing.cursor((t - 90).coerceAtLeast(timing.starts[i]))
    val left = (view.center.x - eye.x * width).coerceIn(view.right - width, view.left)
    val top = (view.center.y - eye.y * height).coerceIn(view.bottom - height, view.top)
    fun picture(p: ImageBitmap, alpha: Float) = drawImage(p, dstOffset = IntOffset(left.roundToInt(), top.roundToInt()), dstSize = IntSize(width.roundToInt(), height.roundToInt()), alpha = alpha, filterQuality = FilterQuality.Medium)
    val fresh = timing.fresh(t)
    if (before != null && fresh < 1) { picture(before, 1f); picture(now, fresh) } else picture(now, 1f)

    val at = timing.cursor(t).let { Offset(left + it.x * width, top + it.y * height) }
    val tap = timing.tap(t)
    val ring = if (tap > 0) tap * 0.5f else if (i > 0 && timing.frames[i - 1].tap && fresh < 1) 0.5f + fresh * 0.5f else 0f
    if (ring > 0) {
        val middle = if (tap > 0) at else timing.frames[i - 1].let { Offset(left + it.x * width, top + it.y * height) }
        drawCircle(Color(0xFFF58CE8), (8 + 24 * ring).dp.toPx(), middle, alpha = 0.45f * (1 - ring))
        drawCircle(Color(0xFFF58CE8), (8 + 24 * ring).dp.toPx(), middle, alpha = 1 - ring, style = Stroke(3.dp.toPx()))
    }
    pointer(at, 1 - 0.18f * (1 - abs(2 * tap - 1)))
}

private val Arrow = Path().apply { moveTo(0f, 0f); lineTo(0f, 25f); lineTo(6.6f, 19.4f); lineTo(11f, 29f); lineTo(16f, 26.800f); lineTo(11.700f, 17.600f); lineTo(20f, 17f); close() }

private fun DrawScope.pointer(at: Offset, press: Float) = (0.95.dp.toPx() * press).let { size -> withTransform({ translate(at.x, at.y); scale(size, size, Offset.Zero) }) {
    withTransform({ translate(1.5f, 2.5f) }) { drawPath(Arrow, Color(0xFF1A0B45), alpha = 0.28f) }
    drawPath(Arrow, Color.White, style = Stroke(5f, join = StrokeJoin.Round))
    drawPath(Arrow, Brush.linearGradient(listOf(Violet, Blue), Offset.Zero, Offset(14f, 28f)))
} }
