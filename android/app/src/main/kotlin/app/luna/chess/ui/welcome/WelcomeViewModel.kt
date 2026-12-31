package app.luna.chess.ui.welcome

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.GameSite
import app.luna.chess.di.AppContainer
import app.luna.chess.services.DailyFeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One site's name on the welcome cards. [connected] is what is followed there already. */
data class NameField(val text: String = "", val checking: Boolean = false, val error: String? = null, val connected: List<String> = emptyList()) {
    /** Typed, but not followed yet. */
    val waiting: Boolean get() = text.isNotBlank()
}

data class WelcomeUi(val names: Map<GameSite, NameField> = GameSite.entries.associateWith { NameField() }) {
    val busy: Boolean get() = names.values.any { it.checking }
    val waiting: Boolean get() = names.values.any { it.waiting }
    val failed: Boolean get() = names.values.any { it.error != null }
    val player: String? get() = names.values.firstNotNullOfOrNull { it.connected.lastOrNull() }
}

/** The names a new player gives: both sites at once, each checked with its site and then followed for the daily puzzles. */
class WelcomeViewModel(private val c: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(WelcomeUi())
    val state: StateFlow<WelcomeUi> = _state.asStateFlow()
    private val _done = Channel<Unit>(Channel.CONFLATED)
    /** Every typed name has been found. */
    val done: Flow<Unit> = _done.receiveAsFlow()

    init {
        viewModelScope.launch {
            c.daily.state.collect { d -> GameSite.entries.forEach { site -> edit(site) { f -> f.copy(connected = d.players.filter { it.site == site }.map { it.username }) } } }
        }
    }

    private fun edit(site: GameSite, change: (NameField) -> NameField) = _state.update { it.copy(names = it.names + (site to change(it.names.getValue(site)))) }

    fun type(site: GameSite, text: String) = edit(site) { it.copy(text = text, error = null) }

    /** One after the other; a name that fails keeps its text and says why, and does not hold up the other one. */
    fun connect() {
        val typed = _state.value.takeUnless { it.busy }?.names?.filterValues { it.waiting } ?: return
        if (typed.isEmpty()) return
        typed.keys.forEach { site -> edit(site) { it.copy(checking = true, error = null) } }
        viewModelScope.launch {
            typed.forEach { (site, field) ->
                val error = try { follow(site, field.text); null } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "Could not check that name. Try again." }
                edit(site) { if (error == null) it.copy(text = "", checking = false) else it.copy(checking = false, error = error) }
            }
            if (!_state.value.failed) _done.send(Unit)
        }
    }

    private suspend fun follow(site: GameSite, text: String) {
        val (where, name) = DailyFeed.parse(site, text) // a pasted link says which site it is on
        if (c.daily.state.value.players.none { it.site == where && it.username.equals(name, ignoreCase = true) }) c.daily.follow(where, name)
    }
}
