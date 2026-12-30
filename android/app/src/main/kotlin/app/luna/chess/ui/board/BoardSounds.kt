package app.luna.chess.ui.board

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.luna.chess.core.SoundSet
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Squares
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

enum class BoardSound { MOVE, CAPTURE, CASTLE, CHECK, PROMOTE, MATE }

/** The desktop's synthesised board sounds (web/components/board/sounds.ts): no audio files are shipped. */
object SoundSynth {
    const val RATE = 44_100
    private enum class Wave { SINE, TRIANGLE, SQUARE }
    private class Tone(val hz: Double, val wave: Wave, val seconds: Double, val gain: Double, val at: Double, val bend: Double)

    private fun tone(hz: Double, seconds: Double, gain: Double, at: Double, wave: Wave = Wave.SINE, bend: Double = 1.0) = Tone(hz, wave, seconds, gain, at, bend)
    /** A struck object: a pitch-dropping body plus short overtones. */
    private fun knock(p: Int, g: Double, at: Double = 0.0) = listOf(tone(p.toDouble(), .09, g, at, bend = .72), tone(p * 2.76, .045, g * .45, at), tone(p * 5.4, .018, g * .3, at, Wave.TRIANGLE))
    private fun pad(p: Int, g: Double, at: Double = 0.0) = listOf(tone(p.toDouble(), .11, g, at, bend = .55), tone(p * 1.9, .03, g * .25, at))
    private fun chime(p: Int, g: Double, at: Double = 0.0) = listOf(tone(p.toDouble(), .28, g, at), tone(p * 2.42, .16, g * .35, at), tone(p * 4.1, .07, g * .18, at))
    private fun blip(p: Int, g: Double, at: Double = 0.0, bend: Double = 1.35) = listOf(tone(p.toDouble(), .07, g, at, Wave.SQUARE, bend))

    private fun recipe(set: SoundSet, sound: BoardSound): List<Tone> = when (set) {
        SoundSet.WOOD -> when (sound) {
            BoardSound.MOVE -> knock(330, .32)
            BoardSound.CAPTURE -> knock(250, .31) + knock(410, .21, .038)
            BoardSound.CASTLE -> knock(330, .26) + knock(280, .28, .1)
            BoardSound.CHECK -> knock(330, .28) + chime(880, .1, .04)
            BoardSound.PROMOTE -> knock(330, .26) + chime(660, .1, .06) + chime(990, .1, .14)
            BoardSound.MATE -> knock(220, .26) + chime(523, .1, .08) + chime(659, .1, .18) + chime(784, .11, .28)
        }
        SoundSet.FELT -> when (sound) {
            BoardSound.MOVE -> pad(190, .4)
            BoardSound.CAPTURE -> pad(150, .42) + pad(230, .26, .05)
            BoardSound.CASTLE -> pad(190, .34) + pad(165, .36, .11)
            BoardSound.CHECK -> pad(190, .34) + pad(520, .16, .07)
            BoardSound.PROMOTE -> pad(190, .3) + pad(390, .18, .08) + pad(585, .16, .16)
            BoardSound.MATE -> pad(130, .38) + pad(330, .18, .12) + pad(262, .2, .26)
        }
        SoundSet.GLASS -> when (sound) {
            BoardSound.MOVE -> chime(1046, .13)
            BoardSound.CAPTURE -> chime(784, .15) + chime(1175, .1, .045)
            BoardSound.CASTLE -> chime(1046, .11) + chime(1318, .11, .1)
            BoardSound.CHECK -> chime(1318, .12) + chime(1568, .12, .08)
            BoardSound.PROMOTE -> chime(1046, .1) + chime(1318, .1, .08) + chime(1568, .11, .16)
            BoardSound.MATE -> chime(1568, .1) + chime(1318, .1, .11) + chime(1046, .1, .22) + chime(784, .13, .33)
        }
        SoundSet.ARCADE -> when (sound) {
            BoardSound.MOVE -> blip(392, .07)
            BoardSound.CAPTURE -> blip(523, .08, .0, .5) + blip(196, .08, .06, .6)
            BoardSound.CASTLE -> blip(392, .06) + blip(523, .06, .08)
            BoardSound.CHECK -> blip(784, .07) + blip(784, .07, .1)
            BoardSound.PROMOTE -> blip(523, .06) + blip(659, .06, .07) + blip(784, .06, .14) + blip(1046, .06, .21)
            BoardSound.MATE -> blip(784, .07) + blip(622, .07, .12, 1.0) + blip(523, .07, .24, 1.0) + blip(262, .08, .36, .5)
        }
    }

    /** 16-bit mono samples. */
    fun render(set: SoundSet, sound: BoardSound): ShortArray {
        val tones = recipe(set, sound)
        val mix = DoubleArray(((tones.maxOf { it.at + it.seconds } + .02) * RATE).toInt())
        for (t in tones) {
            val start = (t.at * RATE).toInt()
            val n = (t.seconds * RATE).toInt()
            var phase = 0.0
            for (i in 0 until n) {
                val x = i.toDouble() / n
                phase += 2 * PI * t.hz * t.bend.pow(x) / RATE
                val s = sin(phase)
                val wave = when (t.wave) { Wave.SINE -> s; Wave.TRIANGLE -> 2 / PI * asin(s); Wave.SQUARE -> sign(s) }
                mix[start + i] += wave * t.gain * (0.001 / t.gain).pow(x)
            }
        }
        return ShortArray(mix.size) { (mix[it].coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort() }
    }

    /** The sound for going from [before] to [after] by [lastMove][PositionView.lastMove]; null for a jump or a step back. */
    fun soundFor(before: PositionView?, after: PositionView, from: Int, to: Int): BoardSound? {
        val moved = before?.board?.get(from) ?: return null
        if (moved.side != before.turn || after.turn == before.turn || after.board[from] != null || after.board[to]?.side != moved.side) return null
        return when {
            after.status == GameStatus.CHECKMATE -> BoardSound.MATE
            after.inCheck -> BoardSound.CHECK
            after.board[to]?.type != moved.type -> BoardSound.PROMOTE
            moved.type == PieceType.KING && abs(Squares.file(from) - Squares.file(to)) == 2 -> BoardSound.CASTLE
            after.board.count { it != null } < before.board.count { it != null } -> BoardSound.CAPTURE
            else -> BoardSound.MOVE
        }
    }
}

/** Plays the synthesised sounds; each one is rendered once. */
object BoardSounds {
    private val samples = HashMap<Pair<SoundSet, BoardSound>, ShortArray>()
    private var playing: AudioTrack? = null

    suspend fun play(set: SoundSet, sound: BoardSound) = withContext(Dispatchers.Default) {
        runCatching {
            synchronized(this@BoardSounds) {
                val pcm = samples.getOrPut(set to sound) { SoundSynth.render(set, sound) }
                playing?.release()
                playing = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(SoundSynth.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
                    .also { it.write(pcm, 0, pcm.size); it.play() }
            }
        }
        Unit
    }
}
