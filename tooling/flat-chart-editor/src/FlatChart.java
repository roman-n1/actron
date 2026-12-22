package actron.flat.editor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

/** The in-memory draft owns its nodes, initial selection and ordered action edges. */
final class FlatChart {
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}");
    private final List<String> states;
    private final List<Edge> edges;
    private final String initial;

    private FlatChart(List<String> states, List<Edge> edges, String initial) {
        this.states = List.copyOf(states);
        this.edges = List.copyOf(edges);
        this.initial = initial;
    }

    static FlatChart empty() {
        return new FlatChart(List.of(), List.of(), "");
    }

    List<String> states() {
        return states;
    }

    List<Edge> edges() {
        return edges;
    }

    String initial() {
        return initial;
    }

    FlatChart addState(String name) {
        validateName(name);
        require(!states.contains(name), "State already exists: " + name);
        require(states.size() < 12, "This sketch supports at most 12 states.");
        var updated = new ArrayList<>(states);
        updated.add(name);
        return new FlatChart(updated, edges, states.isEmpty() ? name : initial);
    }

    FlatChart renameState(String from, String to) {
        require(states.contains(from), "Unknown state: " + from);
        if (from.equals(to)) return this;
        validateName(to);
        require(!states.contains(to), "State already exists: " + to);
        var updated = states.stream().map(state -> substitute(state, from, to)).toList();
        var relocated = edges.stream().map(edge ->
            new Edge(substitute(edge.from(), from, to), edge.action(), substitute(edge.to(), from, to))).toList();
        return new FlatChart(updated, relocated, substitute(initial, from, to));
    }

    FlatChart withoutState(String state) {
        require(states.contains(state), "Unknown state: " + state);
        var remaining = states.stream().filter(name -> !name.equals(state)).toList();
        var retained = edges.stream().filter(edge -> !edge.from().equals(state) && !edge.to().equals(state)).toList();
        String nextInitial = initial.equals(state) ? remaining.stream().findFirst().orElse("") : initial;
        return new FlatChart(remaining, retained, nextInitial);
    }

    FlatChart makeInitial(String name) {
        require(states.contains(name), "Unknown state: " + name);
        return new FlatChart(states, edges, name);
    }

    FlatChart addEdge(Edge edge) {
        require(edges.size() < 48, "This sketch supports at most 48 transitions.");
        return withEdge(edges.size(), edge);
    }

    FlatChart replaceEdge(int index, Edge edge) {
        edges.get(index);
        return withEdge(index, edge);
    }

    private FlatChart withEdge(int index, Edge edge) {
        validateName(edge.action());
        require(states.contains(edge.from()), "Unknown source state: " + edge.from());
        require(states.contains(edge.to()), "Unknown target state: " + edge.to());
        for (int i = 0; i < edges.size(); i++) {
            Edge other = edges.get(i);
            require(i == index || !other.from().equals(edge.from()) || !other.action().equals(edge.action()),
                "This state already handles " + edge.action() + ".");
        }
        var updated = new ArrayList<>(edges);
        if (index == edges.size()) updated.add(edge);
        else updated.set(index, edge);
        return new FlatChart(states, updated, initial);
    }

    FlatChart withoutEdge(int index) {
        var updated = new ArrayList<>(edges);
        updated.remove(index);
        return new FlatChart(states, updated, initial);
    }

    String kotlinSource() {
        if (states.isEmpty()) throw new IllegalStateException("Add an initial state before exporting.");
        var text = new StringBuilder("""
            import actron.core.Action
            import actron.statechart.StateId
            import actron.statechart.stateChart

            """);
        var actions = edges.stream().map(Edge::action).distinct().toList();
        for (String action : actions) {
            text.append("data object Action").append(action).append(" : Action\n\n");
        }
        text.append("val draftChart =\n    stateChart(StateId(\"").append(initial).append("\")) {\n");
        for (String state : states) {
            text.append("        state(StateId(\"").append(state).append("\"))");
            var leaving = edges.stream().filter(edge -> edge.from().equals(state)).toList();
            if (leaving.isEmpty()) {
                text.append('\n');
                continue;
            }
            text.append(" {\n");
            for (Edge edge : leaving) {
                text.append("            on<Action").append(edge.action()).append(">(\"")
                    .append(edge.action()).append("\", StateId(\"").append(edge.to()).append("\"))\n");
            }
            text.append("        }\n");
        }
        return text.append("    }\n").toString();
    }

    List<String> unreachableStates() {
        if (states.isEmpty()) return List.of();
        var reached = new HashSet<String>();
        var next = new ArrayDeque<String>();
        reached.add(initial);
        next.add(initial);
        while (!next.isEmpty()) {
            String state = next.remove();
            for (Edge edge : edges) {
                if (edge.from().equals(state) && reached.add(edge.to())) next.add(edge.to());
            }
        }
        return states.stream().filter(state -> !reached.contains(state)).toList();
    }

    void saveNew(Path destination) throws IOException {
        var name = destination.getFileName();
        require(name != null && name.toString().endsWith(".kt"), "Choose a new .kt file.");
        var unreachable = unreachableStates();
        require(unreachable.isEmpty(), "Unreachable from the initial state: " + String.join(", ", unreachable));
        Files.writeString(destination, kotlinSource(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static String substitute(String value, String from, String to) {
        return value.equals(from) ? to : value;
    }

    private static void validateName(String name) {
        require(NAME.matcher(name).matches(), "Use a letter, then up to 31 ASCII letters, digits or underscores.");
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }

    record Edge(String from, String action, String to) {
        @Override public String toString() {
            return from + "  —" + action + "→  " + to;
        }
    }
}
