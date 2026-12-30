package actron.developer.inspector

import actron.core.Action
import actron.core.Event
import actron.core.InputAttribution
import actron.statechart.machine.Decision
import actron.statechart.machine.DecisionObserver
import actron.statechart.machine.Machine
import actron.statechart.machine.MachineInput
import actron.statechart.machine.MachineSnapshot
import actron.statechart.machine.MachineStore
import kotlinx.coroutines.flow.StateFlow

/** Checkout-only composition-root registry. The application owns the returned Stores and their lifetime. */
internal class StructuralInspectorRegistry : AutoCloseable {
    private enum class Phase { Registering, Constructing, Frozen, Closed }

    private class Binding(
        val definition: InspectorMetadataDefinition,
        val grant: () -> OwnerApprovedMetadataAttachment,
        val retire: () -> Unit,
    )

    private var phase = Phase.Registering
    private val bindings = linkedMapOf<String, Binding>()

    /** The trusted application factory must install the supplied observer in its ordinary, single Store. */
    @Synchronized
    fun <C : Any, A : Action, CMD : Any, E : Event> register(
        instance: String,
        machine: Machine<C, A, CMD, E>,
        create: (DecisionObserver<C, A, CMD, E>) -> MachineStore<C, A, CMD, E>,
    ): MachineStore<C, A, CMD, E> {
        check(phase == Phase.Registering)
        require(bindings.size < 8 && instance !in bindings)
        val definition = structuralDefinition(instance, machine)
        val capture = StructuralCapture<C, A, CMD, E>(definition)
        // JVM monitors are reentrant: a factory cannot register/close/freeze this registry
        // while its outer registration has not yet been installed. The app owns any Store
        // it created, including cleanup if its factory throws.
        phase = Phase.Constructing
        try {
            val store = create(capture)
            // Retain only a structural reader, never a Store, factory or action capability.
            capture.bind(store.state)
            bindings[instance] = Binding(definition, capture::grant, capture::retire)
            return store
        } catch (error: Throwable) {
            capture.retire()
            throw error
        } finally {
            phase = Phase.Registering
        }
    }

    /** The app starts its Stores and awaits readiness before freezing its chosen structural vocabulary. */
    @Synchronized
    fun freeze(selectedInstances: List<String>): FrozenStructuralSelection {
        check(phase == Phase.Registering || phase == Phase.Frozen)
        val selection = selectedInstances.toList()
        require(selection.size in 1..8 && selection.distinct().size == selection.size)
        require(selection.all { it in bindings })
        val chosen = selection.map(bindings::getValue)
        val definitions = chosen.map { it.definition }
        require(
            MetadataGroupWire
                .vocabulary(definitions)
                .toString()
                .encodeToByteArray()
                .size <= MAX_METADATA_BYTES,
        )
        phase = Phase.Frozen
        return FrozenStructuralSelection(definitions) {
            val acquired = mutableListOf<OwnerApprovedMetadataAttachment>()
            runCatching {
                chosen.forEach { acquired += it.grant() }
                OwnerApprovedMetadataGroup(acquired)
            }.onFailure { acquired.forEach { it.close() } }.getOrThrow()
        }
    }

    /** Revoke before app teardown; this never stops, starts or closes an application Store. */
    @Synchronized
    override fun close() {
        check(phase != Phase.Constructing)
        phase = Phase.Closed
        bindings.values.forEach { it.retire() }
        bindings.clear()
    }
}

/** The trusted local owner feeds [grant] to the existing protected session, not to an MCP client. */
internal class FrozenStructuralSelection(
    definitions: List<InspectorMetadataDefinition>,
    private val ownerGrant: () -> OwnerApprovedMetadataGroup,
) {
    private val definitions = definitions.toList()

    fun vocabulary(): List<InspectorMetadataDefinition> = definitions.toList()

    fun grant(): OwnerApprovedMetadataGroup = ownerGrant()
}

private fun structuralDefinition(
    instance: String,
    machine: Machine<*, *, *, *>,
): InspectorMetadataDefinition {
    val definition = machine.id.value
    val version = machine.version.value
    val nodes = machine.chart.states.map { it.id.value }
    // Same finite ASCII identifier contract as the v3 structural metadata reader.
    val identifier = Regex("[A-Za-z0-9_./:-]{1,128}")
    require(listOf(instance, definition, version).all(identifier::matches) && nodes.all(identifier::matches))
    return InspectorMetadataDefinition(instance, definition, version, nodes.toSet(), machine.chart.transitions.size)
}

/** The capture holds only bounded structural frames. No app data is retained in this observer. */
private class StructuralCapture<C : Any, A : Action, CMD : Any, E : Event>(
    private val definition: InspectorMetadataDefinition,
) : DecisionObserver<C, A, CMD, E> {
    private sealed interface Capture {
        data object Unbound : Capture

        class Detached(
            val readBaseline: () -> Baseline,
        ) : Capture

        data object Retired : Capture

        class Active(
            val token: Any,
            val readBaseline: () -> Baseline,
            val baselineRevision: Long,
            var ordinal: Long,
            val pending: ArrayDeque<InspectorMetadataFrame>,
        ) : Capture
    }

    private class Baseline(
        val revision: Long,
        val frame: InspectorMetadataFrame,
    )

    private var capture: Capture = Capture.Unbound

    @Synchronized
    fun bind(state: StateFlow<MachineSnapshot<C>>) {
        check(capture == Capture.Unbound)
        capture =
            Capture.Detached {
                // The app must have started and awaited its Store first. Unlike collecting,
                // reading .value requests no startup, but an unread persistent Store can
                // evaluate its own lazy state restoration.
                val snapshot = state.value
                require(snapshot.isStarted && matches(snapshot))
                Baseline(snapshot.revision, frame(snapshot, 1, emptyList()))
            }
    }

    @Synchronized
    fun grant(): OwnerApprovedMetadataAttachment {
        val current = capture
        check(current is Capture.Detached)
        // Same lock as onCommitted: a published decision may not yet have reached this observer.
        val baseline = current.readBaseline()
        val token = Any()
        capture = Capture.Active(token, current.readBaseline, baseline.revision, 1, ArrayDeque(listOf(baseline.frame)))
        return OwnerApprovedMetadataAttachment(definition, poll = { poll(token) }, release = { release(token) })
    }

    @Synchronized
    override fun onCommitted(
        input: InputAttribution,
        machineInput: MachineInput<A>,
        decision: Decision<C, CMD, E>,
    ) {
        val current = capture
        if (current !is Capture.Active) return
        val snapshot = decision.snapshot
        if (!matches(snapshot)) {
            capture = Capture.Retired
            return
        }
        if (snapshot.revision <= current.baselineRevision) return
        val ordinal = 1 + (snapshot.revision - current.baselineRevision)
        if (ordinal <= current.ordinal) {
            capture = Capture.Retired
            return
        }
        val next =
            try {
                frame(
                    snapshot,
                    ordinal,
                    decision.transitions
                        .map { it.index }
                        .distinct()
                        .sorted(),
                )
            } catch (_: IllegalArgumentException) {
                capture = Capture.Retired
                return
            }
        // Preserve the initial baseline until polled; at most one latest later frame.
        if (current.pending.isNotEmpty() && current.pending.last().ordinal != 1L) current.pending.removeLast()
        current.pending.addLast(next)
        current.ordinal = ordinal
    }

    @Synchronized
    fun retire() {
        capture = Capture.Retired
    }

    @Synchronized
    private fun poll(token: Any): InspectorMetadataPoll {
        val current = capture
        if (current !is Capture.Active || current.token !== token) return InspectorMetadataPoll.Closed
        return if (current.pending.isNotEmpty()) {
            InspectorMetadataPoll.Ready(current.pending.removeFirst())
        } else {
            InspectorMetadataPoll.Drained(current.ordinal)
        }
    }

    @Synchronized
    private fun release(token: Any) {
        val current = capture
        if (current is Capture.Active && current.token === token) capture = Capture.Detached(current.readBaseline)
    }

    private fun matches(snapshot: MachineSnapshot<C>): Boolean = snapshot.definition.value == definition.definition && snapshot.version.value == definition.version

    private fun frame(
        snapshot: MachineSnapshot<C>,
        ordinal: Long,
        transitions: List<Int>,
    ): InspectorMetadataFrame =
        InspectorMetadataFrame(
            ordinal,
            snapshot.configuration.active
                .map { it.value }
                .sorted(),
            transitions,
        ).also(definition::validate)
}
