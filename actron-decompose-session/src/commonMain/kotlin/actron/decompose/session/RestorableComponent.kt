package actron.decompose.session

import actron.statechart.machine.MachineClock
import com.arkivanov.decompose.ComponentContext
import com.arkivanov.decompose.DefaultComponentContext
import com.arkivanov.essenty.backhandler.BackCallback
import com.arkivanov.essenty.backhandler.BackDispatcher
import com.arkivanov.essenty.instancekeeper.InstanceKeeperDispatcher
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import com.arkivanov.essenty.lifecycle.doOnDestroy
import com.arkivanov.essenty.statekeeper.SerializableContainer
import com.arkivanov.essenty.statekeeper.StateKeeperDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.serializer
import kotlin.coroutines.CoroutineContext

/**
 * One integration point for an ordinary Decompose tree. Routers use their existing StateKeeper
 * serializers; [sessionMachine] installs restorable executors in descendants automatically.
 * Own this object for the parent's lifetime and render [component]. Replacing the generation
 * destroys the old tree, including its InstanceKeepers, even when routes have not changed.
 * Constructor/factories and navigation must run on [coroutineContext], normally Main.
 */
class RestorableComponent<T : Any> private constructor(
    private val parent: ComponentContext,
    identity: String,
    version: String,
    machines: List<SessionMachine<*, *, *, *>>,
    coroutineContext: CoroutineContext,
    clock: MachineClock,
    private val persistence: SessionStatePersistence,
    private val create: (ComponentContext) -> T,
) : AutoCloseable {
    constructor(
        parent: ComponentContext,
        identity: String,
        version: String,
        machines: List<SessionMachine<*, *, *, *>>,
        coroutineContext: CoroutineContext = Dispatchers.Main,
        clock: MachineClock = MachineClock.monotonic(),
        create: (ComponentContext) -> T,
    ) : this(parent, identity, version, machines, coroutineContext, clock, SessionStatePersistence.Disabled, create)

    /**
     * Saves this root's settled checkpoint in the parent's StateKeeper under [savedStateKey].
     * The host must persist its StateKeeper (for example, Android Activity saved instance state).
     * If a checkpoint is unsettled or too large for saved state, saves only navigation.
     */
    constructor(
        parent: ComponentContext,
        identity: String,
        version: String,
        machines: List<SessionMachine<*, *, *, *>>,
        savedStateKey: String,
        coroutineContext: CoroutineContext = Dispatchers.Main,
        clock: MachineClock = MachineClock.monotonic(),
        create: (ComponentContext) -> T,
    ) : this(parent, identity, version, machines, coroutineContext, clock, SessionStatePersistence.Saved(savedStateKey), create)

    private val schema = SessionSchema(identity, version, serializer<SerializableContainer>(), machines)
    private val navigation = Navigation()
    private val controller: SessionController<SerializableContainer>
    private var generation: Generation<T>
    private val current: MutableStateFlow<T>
    val component: StateFlow<T>
    private val back: BackCallback
    private var closed = false

    init {
        if (persistence is SessionStatePersistence.Saved) {
            require(!parent.stateKeeper.isRegistered(persistence.key)) { "Session saved-state key is already registered" }
        }
        val saved = parent.stateKeeper.restoreSession(persistence, schema)
        val (initialController, initialGeneration) = start(saved, coroutineContext, clock)
        controller = initialController
        generation = initialGeneration
        current = MutableStateFlow(generation.component)
        component = current.asStateFlow()
        back = BackCallback(onBack = { generation.back.back() })
        if (persistence is SessionStatePersistence.Saved) {
            parent.stateKeeper.register(persistence.key, SavedSessionState.serializer(), ::saveSession)
        }
        parent.backHandler.register(back)
        activate()
        controller.session.activate()
        parent.lifecycle.doOnDestroy(::close)
    }

    private fun start(
        startup: SessionStartup,
        coroutineContext: CoroutineContext,
        clock: MachineClock,
    ): Pair<SessionController<SerializableContainer>, Generation<T>> {
        val initial = SessionController(schema, navigation, coroutineContext, clock, deferStartup = true, initialMachines = startup.machines)
        return runCatching {
            val tree = createGeneration(startup.stateKeeper, initial.session)
            runCatching { initial.session.verifyRestored() }.onFailure { tree.close() }.getOrThrow()
            initial to tree
        }.getOrElse { error ->
            initial.closeNow()
            if (error is CancellationException) throw error
            if ((error is IllegalArgumentException || error is IllegalStateException) && startup.fromSavedState) {
                val fresh = SessionController(schema, navigation, coroutineContext, clock, deferStartup = true)
                fresh to createGeneration(StateKeeperDispatcher(), fresh.session)
            } else {
                throw error
            }
        }
    }

    private fun saveSession(): SavedSessionState {
        val routes = navigation.snapshot()
        return runCatching { schema.encode(schema.checkpoint(routes, controller.session.recorded(duringDecision = false))) }.fold(
            onSuccess = { checkpoint ->
                if (checkpoint.length <= MAX_SAVED_CHECKPOINT_CHARS) SavedSessionState.Complete(checkpoint) else SavedSessionState.NavigationOnly(routes)
            },
            onFailure = { error ->
                if (error is CancellationException || (error !is IllegalStateException && error !is IllegalArgumentException)) throw error
                SavedSessionState.NavigationOnly(routes)
            },
        )
    }

    suspend fun checkpoint(): SessionCheckpoint {
        check(!closed) { "Restorable component is closed" }
        return controller.checkpoint()
    }

    suspend fun continueFrom(checkpoint: SessionCheckpoint) {
        check(!closed) { "Restorable component is closed" }
        controller.restore(checkpoint)
    }

    fun encode(checkpoint: SessionCheckpoint): String = schema.encode(checkpoint)

    fun decode(saved: String): SessionCheckpoint = schema.decode(saved)

    /** Call from a decision recording observer on the owning UI dispatcher, after its commit. */
    fun recordedCheckpoint(): SessionContinuation =
        runCatching { schema.checkpoint(navigation.snapshot(), controller.session.recorded()) }
            .fold({ SessionContinuation.Ready(it) }, { SessionContinuation.Unavailable(it.message.orEmpty()) })

    override fun close() {
        if (closed) return
        closed = true
        if (persistence is SessionStatePersistence.Saved) parent.stateKeeper.unregister(persistence.key)
        controller.closeNow()
        generation.close()
        if (parent.backHandler.isRegistered(back)) parent.backHandler.unregister(back)
    }

    private fun activate() {
        if (generation.activated) return
        generation.activated = true
        generation.back.addEnabledChangedListener { back.isEnabled = it }
        back.isEnabled = generation.back.isEnabled
        parent.lifecycle.subscribe(generation.callbacks)
    }

    private fun createGeneration(
        state: StateKeeperDispatcher,
        session: MachineSession<SerializableContainer>,
    ): Generation<T> {
        val lifecycle = LifecycleRegistry()
        val keeper = InstanceKeeperDispatcher()
        val backDispatcher = BackDispatcher()
        val context = SessionComponentContext(DefaultComponentContext(lifecycle, state, keeper, backDispatcher), session)
        return runCatching {
            Generation(create(context), state, lifecycle, keeper, backDispatcher, parent.lifecycle)
        }.onFailure {
            lifecycle.destroy()
            keeper.destroy()
        }.getOrThrow()
    }

    private inner class Navigation : SessionNavigation<SerializableContainer> {
        override suspend fun pause() = Unit

        override fun snapshot(): SerializableContainer = generation.state.save()

        override suspend fun replace(
            routes: SerializableContainer,
            session: MachineSession<SerializableContainer>,
        ) {
            val next = createGeneration(StateKeeperDispatcher(routes), session)
            runCatching { session.verifyRestored() }.onFailure { next.close() }.getOrThrow()
            generation.close()
            generation = next
            current.value = next.component
        }

        override fun resume() {
            // Capture leaves the generation active; replacement subscribes a fresh lifecycle once.
            activate()
        }
    }
}

private class Generation<T : Any>(
    val component: T,
    val state: StateKeeperDispatcher,
    val lifecycle: com.arkivanov.essenty.lifecycle.LifecycleRegistry,
    val keeper: InstanceKeeperDispatcher,
    val back: BackDispatcher,
    private val parent: com.arkivanov.essenty.lifecycle.Lifecycle,
) {
    val callbacks =
        object : com.arkivanov.essenty.lifecycle.Lifecycle.Callbacks by lifecycle {
            override fun onDestroy() = lifecycle.destroy()
        }
    var activated = false

    fun close() {
        parent.unsubscribe(callbacks)
        lifecycle.destroy()
        keeper.destroy()
    }
}
