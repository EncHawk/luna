package app.luna.chess.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private class Part(val d: String, val stroke: Float? = null, val evenOdd: Boolean = false, val alpha: Float = 1f)

private fun icon(vararg parts: Part): Lazy<ImageVector> = lazy(LazyThreadSafetyMode.NONE) {
    val ink = SolidColor(Color.Black) // Icon() tints it
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        parts.forEach { p ->
            addPath(
                addPathNodes(p.d), pathFillType = if (p.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
                fill = ink.takeIf { p.stroke == null }, fillAlpha = p.alpha, stroke = ink.takeIf { p.stroke != null }, strokeLineWidth = p.stroke ?: 0f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()
}

/** Luna's own icon set, the same drawings as the desktop's `web/components/Icon.tsx`. */
object LunaIcons {
    val Luna by icon(Part("M14.2 2.6a9.6 9.6 0 1 0 7.2 13.5A8.2 8.2 0 0 1 14.2 2.6Zm4.1 1.2.9 2.4 2.4.9-2.4.9-.9 2.4-.9-2.4L15 7.1l2.4-.9.9-2.4Z"))
    val Analyze by icon(Part("M10.5 2.5a8 8 0 1 0 0 16 8 8 0 0 0 0-16Zm0 3.2a4.8 4.8 0 1 1 0 9.6 4.8 4.8 0 0 1 0-9.6Z", evenOdd = true), Part("m16.6 16.6 3.6 3.6", stroke = 3.6f))
    val Deck by icon(Part("m8.4 3.3 10-1.2a2 2 0 0 1 2.2 1.7l1.3 10.6a2 2 0 0 1-1.7 2.2l-1.2.2V8.5a3 3 0 0 0-3-3H6.8a2 2 0 0 1 1.6-2.2Z", alpha = .5f), Part("M4.5 7h11a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2h-11a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2Zm4.4 2.8.3 5.6h1.6l.3-5.6H8.9Zm1.1 6.8a1.2 1.2 0 1 0 0 2.4 1.2 1.2 0 0 0 0-2.4Z", evenOdd = true))
    val Book by icon(Part("M11 5.4C9 3.9 6.2 3.3 3.3 3.3A1.3 1.3 0 0 0 2 4.6v12.6c0 .7.6 1.3 1.3 1.3 2.9 0 5.7.6 7.7 2.1V5.4Zm2 0c2-1.5 4.8-2.1 7.7-2.1.7 0 1.3.6 1.3 1.3v12.6c0 .7-.6 1.3-1.3 1.3-2.9 0-5.7.6-7.7 2.1V5.4Z"))
    val Settings by icon(Part("M3.5 7.5h5M16.5 7.5h4M3.5 16.5h4M15.5 16.5h5", stroke = 2.6f), Part("M9.1 7.5a3.4 3.4 0 1 0 6.8 0a3.4 3.4 0 1 0 -6.8 0Z"), Part("M8.1 16.5a3.4 3.4 0 1 0 6.8 0a3.4 3.4 0 1 0 -6.8 0Z"))
    val Import by icon(Part("M12 3v10.5M7.5 9.5l4.5 4.5 4.5-4.5", stroke = 2.6f), Part("M2.5 14.5h4.2l1.5 2.5h7.6l1.5-2.5h4.2V19a2.5 2.5 0 0 1-2.5 2.5H5A2.5 2.5 0 0 1 2.5 19v-4.5Z"))
    val First by icon(Part("M18 5.5 11 12l7 6.5", stroke = 2.6f), Part("M6.5 4.5h0a1.5 1.5 0 0 1 1.5 1.5v12a1.5 1.5 0 0 1 -1.5 1.5h-0a1.5 1.5 0 0 1 -1.5 -1.5v-12a1.5 1.5 0 0 1 1.5 -1.5Z"))
    val Prev by icon(Part("M15 5 8 12l7 7", stroke = 2.6f))
    val Next by icon(Part("m9 5 7 7-7 7", stroke = 2.6f))
    val Last by icon(Part("m6 5.5 7 6.5-7 6.5", stroke = 2.6f), Part("M17.5 4.5h0a1.5 1.5 0 0 1 1.5 1.5v12a1.5 1.5 0 0 1 -1.5 1.5h-0a1.5 1.5 0 0 1 -1.5 -1.5v-12a1.5 1.5 0 0 1 1.5 -1.5Z"))
    val Up by icon(Part("m5 15 7-7 7 7", stroke = 2.6f))
    val Flip by icon(Part("M7.5 20V5M3.5 9l4-4.5 4 4.5M16.5 4v15M12.5 15l4 4.5 4-4.5", stroke = 2.6f))
    val More by icon(Part("M2.7 12a2.3 2.3 0 1 0 4.6 0a2.3 2.3 0 1 0 -4.6 0Z"), Part("M9.7 12a2.3 2.3 0 1 0 4.6 0a2.3 2.3 0 1 0 -4.6 0Z"), Part("M16.7 12a2.3 2.3 0 1 0 4.6 0a2.3 2.3 0 1 0 -4.6 0Z"))
    val Close by icon(Part("m6 6 12 12M18 6 6 18", stroke = 2.6f))
    val Check by icon(Part("m4.5 12.8 5 5L19.5 7", stroke = 3.2f))
    val Warning by icon(Part("M10.2 3.4a2.1 2.1 0 0 1 3.6 0l8 14.2a2.1 2.1 0 0 1-1.8 3.1H4a2.1 2.1 0 0 1-1.8-3.1l8-14.2Zm.4 5 .4 5.8h2l.4-5.8h-2.8Zm1.4 7a1.4 1.4 0 1 0 0 2.8 1.4 1.4 0 0 0 0-2.8Z", evenOdd = true))
    val Send by icon(Part("M3.3 3.6c-.5-1.1.6-2.2 1.7-1.7l16 8.5c1.3.7 1.3 2.5 0 3.2l-16 8.5c-1.1.5-2.2-.6-1.7-1.7l2.9-7 7.3-1.4-7.3-1.4-2.9-7Z"))
    val Evidence by icon(Part("M5 2.5h14A2.5 2.5 0 0 1 21.5 5v14a2.5 2.5 0 0 1-2.5 2.5H5A2.5 2.5 0 0 1 2.5 19V5A2.5 2.5 0 0 1 5 2.5Zm1.5 9.3v6h2.6v-6H6.5Zm4.2-5.5v11.5h2.6V6.3h-2.6Zm4.2 3.2v8.3h2.6V9.5h-2.6Z", evenOdd = true))
    val Threat by icon(Part("M13.9 1.9 4.3 13.1c-.6.7-.1 1.7.8 1.7h5l-1.3 6.5c-.2 1.1 1.1 1.7 1.8.9l9.2-11.5c.5-.7 0-1.7-.8-1.7h-4.7l1.4-6.2c.2-1.1-1.1-1.7-1.8-.9Z"))
    val Human by icon(Part("M12 2.2a5 5 0 1 1 0 10 5 5 0 0 1 0-10ZM3 20.2c0-4 4-6.5 9-6.5s9 2.5 9 6.5c0 .9-.7 1.6-1.6 1.6H4.6c-.9 0-1.6-.7-1.6-1.6Z"))
    val Position by icon(Part("M5 2.5h14A2.5 2.5 0 0 1 21.5 5v14a2.5 2.5 0 0 1-2.5 2.5H5A2.5 2.5 0 0 1 2.5 19V5A2.5 2.5 0 0 1 5 2.5Zm7 3H5.5V12H12v6.5h6.5V12H12V5.5Z", evenOdd = true))
    val Graph by icon(Part("M2.5 17.5 8 11l4.5 3.5L21.5 5v14a2 2 0 0 1-2 2h-15a2 2 0 0 1-2-2v-1.5Z", alpha = .5f), Part("m3 14 5-6 4.5 3.5L21 3.5", stroke = 2.6f))
    val Moments by icon(Part("M10.5 2.8a1.7 1.7 0 0 1 3 0l2.3 4.7 5.1.8c1.4.2 2 1.9 1 2.9l-3.7 3.6.9 5.2c.2 1.4-1.2 2.4-2.5 1.8L12 19.4l-4.6 2.4c-1.3.6-2.7-.4-2.5-1.8l.9-5.2-3.7-3.6c-1-1-.4-2.7 1-2.9l5.1-.8 2.3-4.7Z"))
    val Explore by icon(Part("M12 2a10 10 0 1 1 0 20 10 10 0 0 1 0-20Zm5 5-7.2 2.8L7 17l7.2-2.8L17 7Zm-5 3.6a1.4 1.4 0 1 1 0 2.8 1.4 1.4 0 0 1 0-2.8Z", evenOdd = true))
    val Memory by icon(Part("M12 2.5a9.5 9.5 0 1 1 0 19 9.5 9.5 0 0 1 0-19Zm-1.5 4v6.3l4.7 3.5 1.7-2.3-3.5-2.6V6.5h-2.9Z", evenOdd = true))
    val Annotate by icon(Part("m14.7 4.2 5.1 5.1L8.9 20.2l-5.3 1.3c-.7.2-1.3-.4-1.1-1.1l1.3-5.3L14.7 4.2Zm1.5-1.5c.9-.9 2.3-.9 3.2 0l1.9 1.9c.9.9.9 2.3 0 3.2l-.6.6-5.1-5.1.6-.6Z"))
    val Sound by icon(Part("M12.5 4.3v15.4c0 .9-1 1.4-1.7.8L6.2 16.7H3.5A1.5 1.5 0 0 1 2 15.2V8.8a1.5 1.5 0 0 1 1.5-1.5h2.7l4.6-3.8c.7-.6 1.7-.1 1.7.8Z"), Part("M16 9a4.3 4.3 0 0 1 0 6M18.8 6a8.5 8.5 0 0 1 0 12", stroke = 2.6f))
}
