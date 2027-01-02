package app.luna.chess.services.cloud

import app.luna.chess.BuildConfig
import app.luna.chess.di.LunaReport
import app.luna.chess.di.LunaReports
import kotlinx.coroutines.flow.toList

/** Sends a report to the engine server, which keeps it for the developer (cloud/README.md). */
class CloudReports(private val server: CloudServer) : LunaReports {
    override suspend fun send(report: LunaReport) {
        val body = mapOf(
            "reason" to report.reason, "answer" to report.answer.take(MAX), "question" to report.question?.take(MAX).orEmpty(),
            "fen" to report.fen.orEmpty(), "version" to BuildConfig.VERSION_NAME,
        )
        if (server.post("/report", body).toList().none { "\"ok\"" in it }) throw CloudRefusal("The report did not arrive. Try again later.")
    }
    private companion object { const val MAX = 6_000 }
}
