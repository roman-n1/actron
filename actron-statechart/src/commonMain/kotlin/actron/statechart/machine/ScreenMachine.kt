package actron.statechart.machine

import actron.core.Action
import actron.core.ActronStoreDsl
import actron.core.Event
import actron.statechart.ActionMatcher
import actron.statechart.StateChartDefinition
import actron.statechart.StateId
import actron.statechart.Trigger
import kotlin.reflect.KClass
import kotlin.time.Duration

/** A declared graph whose external work runs directly in its activation-owned entry blocks. */
class ScreenMachine<S : Any, A : Action, E : Event> internal constructor(
    id: DefinitionId,
    version: DefinitionVersion,
    chart: StateChartDefinition,
    implementation: MachineBuilder<S, A, Unit, E>,
) : Machine<S, A, Unit, E>(id, version, chart, implementation)

fun <S : Any, A : Action, E : Event> screenMachine(
    id: DefinitionId,
    version: DefinitionVersion,
    initial: S,
    build: ScreenMachineBuilder<S, A, E>.() -> Unit,
): ScreenMachine<S, A, E> = screenMachine(id, version, initial::class, build)

fun <S : Any, A : Action, E : Event> screenMachine(
    id: DefinitionId,
    version: DefinitionVersion,
    initialType: KClass<out S>,
    build: ScreenMachineBuilder<S, A, E>.() -> Unit,
): ScreenMachine<S, A, E> {
    val implementation = MachineBuilder<S, A, Unit, E>()
    val root = TypedStateMachineBuilder<S, S, A, Unit, E>({ it }, { _, state -> state }, implementation)
    ScreenMachineBuilder(root).apply(build).complete()
    return ScreenMachine(id, version, root.definition(initialType), implementation)
}

@ActronStoreDsl
class ScreenMachineBuilder<S : Any, A : Action, E : Event>
    @PublishedApi
    internal constructor(
        @PublishedApi internal val root: TypedStateMachineBuilder<S, S, A, Unit, E>,
    ) {
        @PublishedApi internal val states = mutableListOf<MachineStateBuilder<S, A, Unit, E>>()

        @PublishedApi internal val outputs = mutableListOf<MachineStateBuilder<S, A, Unit, E>.() -> Unit>()

        private val declarations = mutableListOf<() -> Unit>()

        /** Common MVI output. Local transitions take priority; state and activation are preserved. */
        inline fun <reified T : A> onEvent(noinline produce: (S, T) -> E) {
            outputs += {
                output(ActionMatcher.of<T>(requireNotNull(T::class.simpleName))) { state, action ->
                    require(action is T)
                    produce(state, action)
                }
            }
        }

        /** The leaf type is available to local rules and entry work; targets still return any screen state. */
        inline fun <reified T : S> state(noinline build: ScreenStateBuilder<S, T, A, E>.() -> Unit = {}) {
            enqueueState {
                root.state<T> {
                    this@ScreenMachineBuilder.states += delegate
                    ScreenStateBuilder(this) { state ->
                        require(state is T) { "Active screen state does not match its declared type" }
                        state
                    }.build()
                }
            }
        }

        /** A persistent node ID independent of the Kotlin type name. Unique within this screen. */
        inline fun <reified T : S> state(
            id: StateId,
            noinline build: ScreenStateBuilder<S, T, A, E>.() -> Unit = {},
        ) {
            root.registerStateId(T::class, id)
            state<T>(build)
        }

        @PublishedApi
        internal fun enqueueState(declare: () -> Unit) {
            declarations += declare
        }

        internal fun complete() {
            // All explicit IDs are known before any rule resolves a forward target.
            for (declare in declarations) declare()
            for (state in states) for (output in outputs) state.output()
        }
    }

@ActronStoreDsl
class ScreenStateBuilder<S : Any, From : S, A : Action, E : Event>
    @PublishedApi
    internal constructor(
        @PublishedApi internal val rules: TypedMachineStateBuilder<S, S, A, Unit, E>,
        @PublishedApi internal val readSource: (S) -> From,
    ) {
        /** Emits a domain event after commit, without changing state or restarting its work. */
        inline fun <reified T : A> onEvent(noinline produce: (From, T) -> E) {
            rules.delegate.output(ActionMatcher.of<T>(requireNotNull(T::class.simpleName))) { state, action ->
                require(action is T)
                produce(readSource(state), action)
            }
        }

        inline fun <reified T : A> on(noinline transition: TransitionRuleBuilder<S, S, T, From>.() -> Unit) = rules.declareProjected<T, From>(readSource, transition)

        fun always(transition: TransitionRuleBuilder<S, S, Unit, From>.() -> Unit) {
            rules
                .projectedDeclaration<Unit, From>(readSource)
                .apply(transition)
                .register(delegate = rules.delegate, trigger = Trigger.Eventless, action = { Unit })
        }

        fun after(
            delay: Duration,
            transition: TransitionRuleBuilder<S, S, Unit, From>.() -> Unit,
        ) {
            rules
                .projectedDeclaration<Unit, From>(readSource)
                .apply(transition)
                .register(delegate = rules.delegate, trigger = Trigger.After(delay = delay), action = { Unit })
        }

        /** Runs after commit, cancels on exit, and restarts unfinished entry work on restore. */
        fun onEnter(block: suspend ScreenEntryScope<From, A, E>.() -> Unit) {
            rules.delegate.entryActivity {
                val source = this
                val entry =
                    object : ScreenEntryScope<From, A, E> {
                        override val state: From = this@ScreenStateBuilder.readSource(source.state)

                        override suspend fun dispatch(action: A) = source.dispatch(action)

                        override suspend fun event(event: E) = source.event(event)
                    }
                entry.block()
            }
        }
    }

@ActronStoreDsl
interface ScreenEntryScope<out S : Any, in A : Action, in E : Event> {
    val state: S

    suspend fun dispatch(action: A)

    suspend fun event(event: E)
}

/** For executor adapters that also accept command-based machines. */
fun <A : Action> noCommandHandler(): CommandHandler<Unit, A> = CommandHandler { _, _ -> error("A screen machine cannot register commands") }
