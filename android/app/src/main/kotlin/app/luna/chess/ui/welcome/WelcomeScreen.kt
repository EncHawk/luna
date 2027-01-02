package app.luna.chess.ui.welcome

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.luna.chess.core.DailyPuzzles
import app.luna.chess.core.GameSite
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.model.PieceType
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.ui.board.drawPiece
import app.luna.chess.ui.common.ErrorText
import app.luna.chess.Store
import app.luna.chess.ui.daily.BackgroundWork
import app.luna.chess.ui.daily.Reminders
import app.luna.chess.ui.daily.rememberAskAndroid
import app.luna.chess.ui.theme.LunaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.roundToInt
import kotlin.math.sin

/** A card has either [text], or a demo with the [steps] that it shows. */
internal enum class WelcomeCard(val title: String, val says: String, val text: String = "", val clip: String? = null, val steps: List<String> = emptyList()) {
    HELLO("Chess that learns from you", "Hi, I'm Knightly! I move in funny ways, but I know my chess.", "Here is how it works, in a minute. Watch the cursor on each card, and tap a step to see it again."),
    PLAY("Play Stockfish or Maia", "Maia plays like people do, mistakes and all. Pick your fight!", clip = "play", steps = listOf(
        "Choose Stockfish 1 to 8, or Maia.", "Tap a piece, then its square.", "Stuck? Tap Hint, or Move to see the best one.")),
    REVIEW("Look back at your games", "Knight to f6?? Ouch. That could have been any of us. See what Stockfish says.", clip = "review", steps = listOf(
        "Open Games and tap one of yours.", "Critical moments lists your slips.", "The summary tells you what was better.")),
    LUNA("Ask Luna why", "Luna is the coach here. You get an answer in words, not just numbers.", clip = "luna", steps = listOf(
        "Tap the moon under the board.", "Pick a question, or type your own.", "Tap a move in the answer to see it.")),
    TRAIN("Your mistakes become puzzles", "You missed it once, so I kept it for you. Find the move this time!", clip = "train", steps = listOf(
        "Open Train: up to ${DailyPuzzles.PUZZLES_PER_DAY} puzzles a day.", "Find the move you missed.", "What you get wrong comes back.")),
    ANALYZE("Analyze any position", "Got a position in your head? Put it on the board and poke at it.", clip = "analyze", steps = listOf(
        "Move the pieces, for both sides.", "Stockfish lists its best lines below.", "The arrow plays its best move.")),
    OPENINGS("Learn your openings", "The same first moves every time? Let's give them a name.", clip = "openings", steps = listOf(
        "Pick an opening for your colour.", "Tap a book move, or play your own.", "Weak spots shows what goes wrong.")),
    NAMES("Where do you play?", "What do they call you out there? I'll go and fetch your games.", "One name is enough. Only your public games are read, so no password."),
    WATCH("New puzzles while you're away", "You rest, I'll keep watch. Knights sleep standing up anyway.", if (Store.play) "Knightly looks for your new games in the background, even when the app is closed. Allow notifications, and it reminds you when there are puzzles to solve."
        else "Let Knightly work in the background: it looks for your new games about every hour, even when the app is closed, and reminds you when there are puzzles to solve. Android asks you to confirm."),
}

/** Always white with purple and blue, also in the dark theme: it follows the start-up screen's moon. */
@Composable
fun WelcomeScreen(vm: WelcomeViewModel, onDone: () -> Unit) = LunaTheme(ThemeMode.LIGHT) {
    MaterialTheme(MaterialTheme.colorScheme.copy(primary = Violet, background = Color.White, surface = Color.White, onSurface = Ink, onBackground = Ink)) {
        val s by vm.state.collectAsStateWithLifecycle()
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val focus = LocalFocusManager.current
        val pager = rememberPagerState { WelcomeCard.entries.size }
        val card = WelcomeCard.entries[pager.currentPage]
        val time = remember { mutableFloatStateOf(FIRST_MOMENT) }
        val moving = remember { ValueAnimator.areAnimatorsEnabled() }
        fun go(to: WelcomeCard) { scope.launch { if (moving) pager.animateScrollToPage(to.ordinal, animationSpec = tween(520)) else pager.scrollToPage(to.ordinal) } }

        LaunchedEffect(Unit) {
            if (!moving) return@LaunchedEffect
            var last = withInfiniteAnimationFrameMillis { it }
            while (true) withInfiniteAnimationFrameMillis { now -> time.floatValue += (now - last).coerceAtMost(34); last = now }
        }
        LaunchedEffect(Unit) { vm.done.collect { focus.clearFocus(); if (pager.currentPage == WelcomeCard.NAMES.ordinal) { delay(900); go(WelcomeCard.WATCH) } } }
        // Swiping on is as good as Connect.
        LaunchedEffect(pager.settledPage) { if (pager.settledPage != WelcomeCard.NAMES.ordinal) { focus.clearFocus(); if (!s.failed) vm.connect() } }
        BackHandler(pager.currentPage > 0) { go(WelcomeCard.entries[pager.currentPage - 1]) }

        val allowed = remember { !BackgroundWork.canAsk(context) }
        val reminds = remember { Reminders.allowed(context) }
        fun finish() { BackgroundWork.answered(context); onDone() }
        val ask = rememberAskAndroid(::finish)
        val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0

        Box(Modifier.fillMaxSize().background(Color.White)) {
            Canvas(Modifier.fillMaxSize()) { whiteHall(time.floatValue, pager.currentPage + pager.currentPageOffsetFraction) }
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                val wide = maxWidth > maxHeight && maxHeight < 520.dp && !(typing && maxWidth < 520.dp)
                val low = maxHeight < 600.dp
                val header = @Composable { Speaker(says(card, s), mood(card, s), pager, { time.floatValue }, moving, if (low) 84 else 124) }
                val controls = @Composable {
                    Controls(card, s, pager, showWay = !typing, allow = if (!allowed) "Allow in the background" else if (!reminds) "Turn on notifications" else null,
                        onNext = {
                            when {
                                card == WelcomeCard.NAMES && s.waiting -> vm.connect()
                                card == WelcomeCard.WATCH -> ask()
                                else -> go(WelcomeCard.entries[card.ordinal + 1])
                            }
                        },
                        onSkip = { when (card) { WelcomeCard.NAMES -> go(WelcomeCard.WATCH); WelcomeCard.WATCH -> finish(); else -> go(WelcomeCard.NAMES) } },
                    )
                }
                if (wide) Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(0.85f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.SpaceBetween) { header(); if (!typing) controls() }
                    Cards(pager, s, vm, { time.floatValue }, moving, Modifier.weight(1f).fillMaxHeight())
                } else Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    header()
                    Cards(pager, s, vm, { time.floatValue }, moving, Modifier.weight(1f).fillMaxWidth())
                    controls()
                }
            }
        }
    }
}

private fun mood(card: WelcomeCard, s: WelcomeUi) = when {
    card.ordinal < WelcomeCard.NAMES.ordinal -> Mood.CALM
    s.failed -> Mood.PUZZLED
    s.player != null && !s.busy -> Mood.HAPPY
    else -> Mood.CALM
}

private fun says(card: WelcomeCard, s: WelcomeUi): String {
    val looking = s.names.entries.firstOrNull { it.value.checking }
    return when {
        card.ordinal < WelcomeCard.NAMES.ordinal -> card.says
        looking != null -> "Galloping over to ${looking.key.label}…"
        s.failed && card == WelcomeCard.WATCH -> "One name didn't work. Swipe back and have a look."
        s.failed -> "Hm, that didn't work. The reason is under the name."
        s.player != null && card == WelcomeCard.NAMES -> "Nice to meet you, ${s.player}!"
        s.player != null -> "I'm on your games already, ${s.player}. Find your puzzles under Train."
        else -> card.says
    }
}

/** The knight and what it says. The words come one letter at a time, and its mouth moves with them. */
@Composable
private fun Speaker(words: String, mood: Mood, pager: PagerState, time: () -> Float, moving: Boolean, knight: Int) {
    val spoken = remember(words) { Animatable(if (moving) 0f else words.length.toFloat()) }
    LaunchedEffect(spoken) { spoken.animateTo(words.length.toFloat(), tween(words.length * 26, delayMillis = 160, easing = LinearEasing)) }
    val hop = remember { Animatable(1f) }
    LaunchedEffect(pager.currentPage, mood) { if (moving) { hop.snapTo(0f); hop.animateTo(1f, tween(460, easing = LinearEasing)) } }
    Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(knight.dp).semantics { contentDescription = "Knightly, the knight" }) {
            val t = time()
            val talking = spoken.value > 0f && spoken.value < words.length
            val mouth = if (talking) abs(sin(t / 75)) * (0.45f + 0.55f * abs(sin(t / 210))) else 0f
            val blink = (1 - abs(t % 3_400f - 120f) / 90f).coerceIn(0f, 1f)
            talkingKnight(t, mouth, blink, hop.value, mood)
        }
        Box(Modifier.weight(1f).shadow(10.dp, Bubble, ambientColor = Violet, spotColor = Violet).background(Brush.linearGradient(listOf(Violet, Blue)), Bubble).padding(start = 26.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)) {
            val until = spoken.value.roundToInt()
            Text(
                // The rest is there but invisible, so the bubble has its size from the start and screen readers get the whole sentence.
                buildAnnotatedString { append(words.take(until)); withStyle(SpanStyle(color = Color.Transparent)) { append(words.drop(until)) } },
                color = Color.White, style = if (knight > 100) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                minLines = if (knight > 100) 3 else 2, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** A speech bubble that points at the knight on its left. */
private val Bubble = GenericShape { size, _ ->
    val tail = size.height * 0.12f
    addRoundRect(RoundRect(tail, 0f, size.width, size.height, CornerRadius(size.height * 0.24f)))
    moveTo(tail * 1.05f, size.height * 0.42f); lineTo(0f, size.height * 0.60f); lineTo(tail * 1.05f, size.height * 0.68f); close()
}

@Composable
private fun Cards(pager: PagerState, s: WelcomeUi, vm: WelcomeViewModel, time: () -> Float, moving: Boolean, modifier: Modifier) {
    HorizontalPager(pager, modifier, contentPadding = PaddingValues(horizontal = 30.dp, vertical = 14.dp), pageSpacing = 14.dp, beyondViewportPageCount = 1) { page ->
        val card = WelcomeCard.entries[page]
        val enter = remember { Animatable(if (moving) 0f else 1f) }
        val here = pager.currentPage == page
        LaunchedEffect(here) { if (moving) { if (here) enter.animateTo(1f, tween(900)) else { delay(400); enter.snapTo(0f) } } }
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val small = maxHeight < 420.dp // a small phone, or the keyboard is open
            val picture = (maxHeight - if (card.clip == null) 215.dp else 232.dp).coerceIn(90.dp, 360.dp) // the words need the rest
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth()
                    .graphicsLayer {
                        val off = ((pager.currentPage - page) + pager.currentPageOffsetFraction).coerceIn(-1f, 1f)
                        val scale = 1 - 0.08f * off.absoluteValue
                        scaleX = scale; scaleY = scale; rotationZ = -3.5f * off
                    }
                    .shadow(18.dp, CardShape, ambientColor = Violet, spotColor = Violet).clip(CardShape).background(Color.White).border(1.dp, Color(0xFFE4DDFF), CardShape)
                    .verticalScroll(rememberScrollState()),
            ) {
                val demo = card.clip?.let { rememberDemo(it, playing = here && moving, near = here) }
                if (demo != null) DemoPlayer(demo, card.title, time, Modifier.fillMaxWidth().height(picture))
                else if (card == WelcomeCard.NAMES) Picture(if (small) 58 else 110) { peekingPicture(time(), enter.value, joy = s.player != null) }
                else {
                    val text = rememberTextMeasurer()
                    Picture(picture.value.roundToInt()) { if (card == WelcomeCard.HELLO) crewPicture(time(), enter.value) else nightPicture(time(), enter.value, text) }
                }
                Column(Modifier.padding(horizontal = if (small) 16.dp else 22.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(card.title, style = if (small) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Ink, modifier = Modifier.semantics { heading() })
                    if (demo != null) card.steps.forEachIndexed { i, step -> Step(i + 1, step, now = i == demo.step) { demo.show(i) } }
                    else Text(card.text, style = MaterialTheme.typography.bodyLarge, color = Color(0xFF5A5175))
                    if (card == WelcomeCard.NAMES) Names(s, vm)
                }
            }
        }
    }
}

/** One thing to do; it lights up while the demo does it, and a tap plays it again. */
@Composable
private fun Step(number: Int, text: String, now: Boolean, onClick: () -> Unit) {
    val lit by animateFloatAsState(if (now) 1f else 0f, tween(250), label = "step")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClick = onClick).semantics { selected = now }
            .background(lerp(Color.Transparent, Mist, lit)).padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(24.dp).background(lerp(Color(0xFFE6E0FF), Violet, lit), CircleShape), contentAlignment = Alignment.Center) {
            Text("$number", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = lerp(Violet, Color.White, lit))
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = lerp(Color(0xFF6A6185), Ink, lit))
    }
}

private val CardShape = RoundedCornerShape(30.dp)

@Composable
private fun Picture(height: Int, draw: DrawScope.() -> Unit) = Canvas(Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(bottomStart = 26.dp, bottomEnd = 26.dp)), draw)

@Composable
private fun Names(s: WelcomeUi, vm: WelcomeViewModel) {
    val focus = LocalFocusManager.current
    s.names.forEach { (site, field) ->
        val piece = if (site == GameSite.LICHESS) PieceType.KNIGHT else PieceType.PAWN
        if (field.connected.isNotEmpty() && !field.waiting) Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).background(Mist, FieldShape).border(1.5.dp, Violet, FieldShape).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Tile(piece)
            Column(Modifier.weight(1f)) {
                Text(field.connected.joinToString(", "), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Ink)
                Text("Connected on ${site.label}", style = MaterialTheme.typography.bodySmall, color = Violet)
            }
            Text("✓", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black, color = Violet)
        } else OutlinedTextField(
            field.text, { vm.type(site, it) }, label = { Text("${site.label} username", maxLines = 1, overflow = TextOverflow.Ellipsis) }, singleLine = true, enabled = !s.busy, isError = field.error != null, shape = FieldShape,
            leadingIcon = { Tile(piece) }, trailingIcon = if (field.checking) { { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp) } } else null,
            supportingText = field.error?.let { { ErrorText(it) } }, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = if (site == GameSite.entries.last()) ImeAction.Done else ImeAction.Next),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus(); vm.connect() }),
        )
    }
}

private val FieldShape = RoundedCornerShape(18.dp)

@Composable
private fun Tile(piece: PieceType) = Canvas(Modifier.padding(start = 4.dp).size(38.dp).background(Brush.linearGradient(listOf(Violet, Blue)), RoundedCornerShape(12.dp))) {
    drawPiece(piece, Offset(size.width * 0.08f, size.height * 0.07f), size.width * 0.84f, Color.White, Ink)
}

/** The pawn's way through the cards, the one button, and the way round it. [allow] is what the last card still has to ask. */
@Composable
private fun Controls(card: WelcomeCard, s: WelcomeUi, pager: PagerState, showWay: Boolean, allow: String?, onNext: () -> Unit, onSkip: () -> Unit) {
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (showWay) Canvas(Modifier.size(216.dp, 42.dp).semantics { contentDescription = "Card ${card.ordinal + 1} of ${WelcomeCard.entries.size}" }) {
            pawnsWay(WelcomeCard.entries.size, (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, WelcomeCard.entries.size - 1f))
        }
        val names = card == WelcomeCard.NAMES
        val enabled = !names || !s.busy && (s.waiting || s.player != null)
        Button(
            onClick = onNext, enabled = enabled, contentPadding = PaddingValues(horizontal = 24.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color.White, disabledContainerColor = Color.Transparent, disabledContentColor = Color(0xFF7D70B0)),
            modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(54.dp).background(if (enabled) Brush.horizontalGradient(listOf(Violet, Blue)) else Brush.horizontalGradient(listOf(Color(0xFFE6E0FF), Color(0xFFDDE5FF))), CircleShape),
        ) {
            Text(
                when {
                    names && s.busy -> "Looking…"
                    names && (s.waiting || s.player == null) -> "Connect"
                    card == WelcomeCard.WATCH -> allow ?: "Start playing"
                    card == WelcomeCard.HELLO -> "Let's go"
                    else -> "Next"
                },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            )
        }
        // Its room stays when there is nothing to skip, so the button never moves.
        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            val skip = when { names -> if (s.busy || s.player != null && !s.waiting) null else "Skip for now"; card == WelcomeCard.WATCH -> if (allow == null) null else "Not now"; else -> "Skip" }
            if (skip != null) TextButton(onClick = onSkip) { Text(skip) }
        }
    }
}

@Preview(widthDp = 400, heightDp = 860)
@Composable
private fun WelcomePreview() = WelcomeScreen(remember { WelcomeViewModel(FakeAppContainer()) }) {}
