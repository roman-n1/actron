package actron.decompose.session

import com.arkivanov.essenty.statekeeper.SerializableContainer
import com.arkivanov.essenty.statekeeper.StateKeeper
import com.arkivanov.essenty.statekeeper.StateKeeperDispatcher
import kotlinx.serialization.Serializable

/** StateKeeper handles small task state, not a history log or a long-lived store. */
internal sealed interface SessionStatePersistence {
    data object Disabled : SessionStatePersistence

    data class Saved(
        val key: String,
    ) : SessionStatePersistence {
        init {
            require(key.isNotBlank()) { "The session saved-state key must not be blank" }
        }
    }
}

@Serializable
internal sealed interface SavedSessionState {
    @Serializable
    data class Complete(
        val checkpoint: String,
    ) : SavedSessionState

    @Serializable
    data class NavigationOnly(
        val routes: SerializableContainer,
    ) : SavedSessionState
}

internal class SessionStartup(
    val stateKeeper: StateKeeperDispatcher = StateKeeperDispatcher(),
    val machines: Map<String, SavedMachine> = emptyMap(),
    val fromSavedState: Boolean = false,
)

internal fun StateKeeper.restoreSession(
    persistence: SessionStatePersistence,
    schema: SessionSchema<SerializableContainer>,
): SessionStartup {
    if (persistence !is SessionStatePersistence.Saved) return SessionStartup()
    return try {
        val saved = consume(persistence.key, SavedSessionState.serializer()) ?: return SessionStartup()
        when (saved) {
            is SavedSessionState.Complete -> {
                val checkpoint = schema.decode(saved.checkpoint)
                SessionStartup(StateKeeperDispatcher(schema.routes(checkpoint)), checkpoint.document.machines, fromSavedState = true)
            }

            is SavedSessionState.NavigationOnly -> {
                SessionStartup(StateKeeperDispatcher(saved.routes), fromSavedState = true)
            }
        }
    } catch (_: IllegalArgumentException) {
        // An older or invalid state must not prevent the host from opening.
        SessionStartup()
    }
}

internal const val MAX_SAVED_CHECKPOINT_CHARS = 128 * 1024
