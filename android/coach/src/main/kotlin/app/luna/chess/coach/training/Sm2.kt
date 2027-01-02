package app.luna.chess.coach.training

import app.luna.chess.coach.json.JsonEncodable
import kotlin.math.floor

data class Schedule(
    val dueAt: Long,
    val intervalDays: Int,
    val ease: Double,
    val reps: Int,
    val lapses: Int,
    val lastQuality: Int?,
) : JsonEncodable {
    override fun toJson(): Map<String, Any?> = linkedMapOf("dueAt" to dueAt, "intervalDays" to intervalDays, "ease" to ease,
        "reps" to reps, "lapses" to lapses, "lastQuality" to lastQuality)
}

/** Port of server/training/sm2.ts. */
object Sm2 {
    private const val DAY_MS = 86_400_000L

    fun answerQuality(correct: Boolean, ms: Long, hintsUsed: Int): Int = when {
        !correct -> 1
        hintsUsed > 0 -> 3
        ms < 5000 -> 5
        else -> 4
    }

    fun schedule(previous: Schedule, quality: Int, now: Long): Schedule {
        require(quality in 0..5) { "Quality must be an integer from 0 to 5" }
        val delta = 5 - quality
        val ease = maxOf(1.3, previous.ease + 0.1 - delta * (0.08 + delta * 0.02))
        val reps = if (quality < 3) 0 else previous.reps + 1
        val days = when {
            reps <= 1 -> 1
            reps == 2 -> 6
            // JS Math.round: halves go up.
            else -> maxOf(1, floor(previous.intervalDays * ease + 0.5).toInt())
        }
        return Schedule(now + days * DAY_MS, days, ease, reps, previous.lapses + if (quality < 3) 1 else 0, quality)
    }
}
