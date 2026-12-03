package actron.example.weather.core.mvi

import actron.core.Action
import kotlinx.coroutines.CancellationException

/** Map request failures to actions, but let the Store cancel an exited entry. */
internal suspend fun <A : Action> requestAction(
    onFailure: (Exception) -> A,
    request: suspend () -> A,
): A =
    runCatching { request() }.getOrElse { error ->
        when (error) {
            is CancellationException -> throw error
            is Exception -> onFailure(error)
            else -> throw error
        }
    }
