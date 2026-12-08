package actron.statechart.machine

import actron.core.Action
import actron.core.ActronStoreDsl
import actron.core.Event
import actron.statechart.StateId
import actron.statechart.Trigger
import kotlin.reflect.KClass

/** Immutable context at rule evaluation. */
@ActronStoreDsl
class TransitionRuleScope<C : Any> internal constructor(
    val state: C,
)

/**
 * A declaration, not an action callback. Specify one [target] or [reenter]. A guard runs before exit hooks.
 * The target reads the context after exit hooks and supplies the complete destination value.
 */
@ActronStoreDsl
class TransitionRuleBuilder<C : Any, S : Any, T : Any, From : Any>
    @PublishedApi
    internal constructor(
        private val reference: (KClass<out S>) -> StateId,
        private val applyTarget: (C, S) -> C,
        private val readSource: (C) -> From,
    ) {
        private val declarations = mutableSetOf<String>()
        private var guardLabel = ""
        private var rejectionReason = ""
        private var condition: TransitionRuleScope<From>.(T) -> Boolean = { true }

        // A missing required declaration is a definition error, never a runtime fallback target.
        private var complete: (StateId) -> RuleDestination<C, T> = { throw IllegalArgumentException("Specify exactly one target or reenter") }

        fun guard(predicate: TransitionRuleScope<From>.(T) -> Boolean) {
            require(declarations.add("guard")) { "guard is declared twice" }
            condition = predicate
        }

        /** Names this predicate in decisions and diagrams. Labels must be unique within the machine. */
        fun guard(
            label: String,
            rejectionReason: String = "",
            predicate: TransitionRuleScope<From>.(T) -> Boolean,
        ) {
            require(label.isNotBlank()) { "guard label must not be blank" }
            require(!label.startsWith("dsl.transition.")) { "guard label uses a reserved prefix" }
            require(rejectionReason.isEmpty() || rejectionReason.isNotBlank()) { "guard rejection reason must not be blank" }
            guard(predicate)
            guardLabel = label
            this.rejectionReason = rejectionReason
        }

        inline fun <reified Target : S> target(noinline factory: TransitionRuleScope<From>.(T) -> Target) {
            destination(type = Target::class, factory = factory)
        }

        /** Exits and re-enters the declaring state without replacing its data. */
        fun reenter() {
            declareDestination { source -> RuleDestination(source) { context, _ -> context } }
        }

        @PublishedApi
        internal fun destination(
            type: KClass<out S>,
            factory: TransitionRuleScope<From>.(T) -> S,
        ) {
            declareDestination {
                RuleDestination(reference(type)) { context, input ->
                    val target = factory(TransitionRuleScope(state = readSource(context)), input)
                    require(target::class == type) { "target must return its declared concrete type" }
                    applyTarget(context, target)
                }
            }
        }

        private fun declareDestination(resolve: (StateId) -> RuleDestination<C, T>) {
            require(declarations.add("destination")) { "Specify exactly one target or reenter" }
            complete = resolve
        }

        @PublishedApi
        internal fun <A : Action, CMD : Any, E : Event> register(
            delegate: MachineStateBuilder<C, A, CMD, E>,
            trigger: Trigger,
            action: (Action) -> T,
        ) {
            val destination = complete(delegate.source)
            val guard = condition
            delegate.addDeclared(
                target = destination.id,
                trigger = trigger,
                rule =
                    DeclaredRule(
                        guarded = "guard" in declarations,
                        guardLabel = guardLabel,
                        rejectionReason = rejectionReason,
                        guard = { context, input -> guard(TransitionRuleScope(state = readSource(context)), action(input)) },
                        reduce = { context, input -> destination.reduce(context, action(input)) },
                    ),
            )
        }
    }

private class RuleDestination<C : Any, T : Any>(
    val id: StateId,
    val reduce: (C, T) -> C,
)

internal class DeclaredRule<C : Any>(
    val guarded: Boolean,
    val guardLabel: String,
    val rejectionReason: String,
    val guard: (C, Action) -> Boolean,
    val reduce: (C, Action) -> C,
)
