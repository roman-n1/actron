package com.tencent.compose

import actron_smoke_native.actron_native_smoke_observe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

private val runLock = Mutex()

private val ignorePhase: (Int) -> Unit = {}

@OptIn(ExperimentalAtomicApi::class)
private val receiver = AtomicReference(ignorePhase)

@OptIn(ExperimentalAtomicApi::class)
private fun observePhase(phase: Int) {
    // The smoke's callback is synchronous and reports at most three phases.
    receiver.load()(phase)
}

@OptIn(ExperimentalAtomicApi::class, ExperimentalForeignApi::class)
internal suspend fun observeActronSmoke(onPhase: (Int) -> Unit): Int =
    runLock.withLock {
        coroutineScope {
            val phases = Channel<Int>(capacity = 3)
            receiver.store { phase -> phases.trySend(phase) }
            try {
                val result =
                    async(Dispatchers.Default) {
                        try {
                            actron_native_smoke_observe(staticCFunction(::observePhase))
                        } finally {
                            phases.close()
                        }
                    }
                // Runs on the caller's Compose coroutine context, never the C worker thread.
                for (phase in phases) onPhase(phase)
                result.await()
            } finally {
                receiver.store(ignorePhase)
            }
        }
    }
