package com.tencent.compose

import actron.verification.nativehost.runNativeHostSmokeWithObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope

internal suspend fun observeActronSmoke(onPhase: (Int) -> Unit): Int =
    coroutineScope {
        val phases = Channel<Int>(capacity = 3)
        val result =
            async(Dispatchers.Default) {
                try {
                    runNativeHostSmokeWithObserver(useHostDispatcher = true) { phase ->
                        check(phases.trySend(phase).isSuccess)
                    }
                } finally {
                    phases.close()
                }
            }
        for (phase in phases) onPhase(phase)
        result.await()
    }
