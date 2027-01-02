package app.luna.chess

/** Google Play's build and what differs in it (play/README.md): no access to all files, no battery question, and it shares a link. */
internal object Store {
    /** Changed only by tests. */
    @Volatile var play: Boolean = BuildConfig.PLAY

    const val LISTING = "https://play.google.com/store/apps/details?id=app.luna.chess"
    /** The tag of this very version: the GPL asks for the source that belongs to the app, and a tag never moves. */
    private const val TREE = "https://github.com/EncHawk/luna"
    const val SOURCE = "$TREE/tree/v${BuildConfig.VERSION_NAME}/android"
    const val PRIVACY = "$TREE/blob/v${BuildConfig.VERSION_NAME}/android/PRIVACY.md"
    const val ISSUES = "$TREE/issues"
}
