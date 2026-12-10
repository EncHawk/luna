package app.luna.chess.core

/**
 * Feature gating boundary (SPEC-ANDROID 2.1). Only navigation and ViewModel entry points in `:app` ask
 * it; `:coach`, `:engine`, `:llm` and `:data` never see it.
 */
interface FeatureGate {
    fun isEnabled(feature: Feature): Boolean
}

enum class Feature {
    /** Narration with a local model (template narration is always available). */
    MODEL_NARRATION,

    /** Review depth above 16. */
    DEEP_REVIEW,

    /** More than the base deck size. */
    LARGE_DECK,

    /** Unlimited Socratic rounds per day. */
    UNLIMITED_SOCRATIC,

    /** Anything that needs the network: Lichess / Chess.com import and model downloads. Off in phone v1 (D6). */
    NETWORK,

    /** Human-move probabilities (lc0/Maia). Off in phone v1 (D8). */
    HUMAN_MOVES,
}

/** Every feature on. Used by previews, tests and the desktop-parity fakes. */
object AllEnabled : FeatureGate {
    override fun isEnabled(feature: Feature) = true
}

/** Phone v1 defaults: everything except [Feature.NETWORK] and [Feature.HUMAN_MOVES]. */
object PhoneV1Features : FeatureGate {
    override fun isEnabled(feature: Feature) = feature != Feature.NETWORK && feature != Feature.HUMAN_MOVES
}
