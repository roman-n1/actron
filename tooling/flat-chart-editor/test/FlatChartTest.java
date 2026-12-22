package actron.flat.editor;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class FlatChartTest {
    private static final String EXPECTED = """
        import actron.core.Action
        import actron.statechart.StateId
        import actron.statechart.stateChart

        data object ActionRetry : Action

        data object ActionStop : Action

        val draftChart =
            stateChart(StateId("Idle")) {
                state(StateId("Idle")) {
                    on<ActionRetry>("Retry", StateId("Busy"))
                    on<ActionStop>("Stop", StateId("Idle"))
                }
                state(StateId("Busy")) {
                    on<ActionRetry>("Retry", StateId("Idle"))
                }
            }
        """;

    public static void main(String[] args) throws IOException {
        var empty = FlatChart.empty();
        expectFailure(IllegalStateException.class, empty::kotlinSource);
        var chart = fixture();
        check(chart.kotlinSource().equals(EXPECTED), "Stable, readable Kotlin output for the whole graph");
        check(chart.kotlinSource().equals(chart.kotlinSource()), "Determinism");
        expectFailure(IllegalArgumentException.class, () -> chart.addState("Idle"));
        expectFailure(IllegalArgumentException.class, () -> chart.addState("Bad\"Name"));
        expectFailure(IllegalArgumentException.class, () -> chart.addEdge(new FlatChart.Edge("Idle", "Retry", "Idle")));
        expectFailure(IllegalArgumentException.class, () -> chart.addEdge(new FlatChart.Edge("Idle", "Reset", "Gone")));
        expectFailure(IllegalArgumentException.class, () -> chart.addEdge(new FlatChart.Edge("Idle", "run()", "Busy")));
        expectFailure(IllegalArgumentException.class, () -> chart.makeInitial("Gone"));
        expectFailure(IllegalArgumentException.class, () -> chart.renameState("Idle", "Busy"));
        var rename = chart.renameState("Idle", "Ready");
        check(rename.initial().equals("Ready"), "Rename preserves the entry state");
        check(rename.edges().contains(new FlatChart.Edge("Busy", "Retry", "Ready")), "Rename retargets inbound edges");
        check(rename.edges().contains(new FlatChart.Edge("Ready", "Stop", "Ready")), "Rename keeps both ends of a self-loop");
        var replacing = new FlatChart.Edge("Busy", "Reset", "Busy");
        check(chart.replaceEdge(2, replacing).edges().get(2).equals(replacing), "Edit replaces one transition in order");
        check(chart.withoutEdge(0).edges().equals(chart.edges().subList(1, 3)), "Delete drops only the selected edge");
        var removed = chart.withoutState("Idle");
        check(removed.initial().equals("Busy") && removed.edges().isEmpty(), "Deleting a node removes incident edges and resets initial");
        check(chart.states().equals(List.of("Idle", "Busy")) && chart.edges().size() == 3, "Edits do not mutate old drafts");

        var surface = new BufferedImage(690, 415, BufferedImage.TYPE_INT_RGB);
        var graphics = surface.createGraphics();
        try {
            var diagram = new FlatDiagram();
            diagram.setSize(690, 415);
            diagram.update(chart);
            diagram.paint(graphics);
        } finally {
            graphics.dispose();
        }
        check(surface.getRGB(345, 207) == Color.WHITE.getRGB(), "Between nodes the background stays clear");
        check(surface.getRGB(301, 75) == new Color(202, 228, 248).getRGB(), "Initial node is visibly marked");
        check(surface.getRGB(301, 339) == new Color(235, 239, 244).getRGB(), "Second node is drawn distinctly");

        var directory = Files.createTempDirectory("actron-flat-editor");
        var destination = directory.resolve("Draft.kt");
        try {
            expectFailure(IllegalArgumentException.class, () -> chart.saveNew(directory.resolve("Draft.txt")));
            check(Files.notExists(directory.resolve("Draft.txt")), "Rejected save writes nothing");
            var incomplete = chart.addState("Unreachable");
            check(incomplete.unreachableStates().equals(List.of("Unreachable")), "Validate reachability from the initial state");
            expectFailure(IllegalArgumentException.class, () -> incomplete.saveNew(destination));
            check(Files.notExists(destination), "Unreachable graph must not be written");
            chart.saveNew(destination);
            check(Files.readString(destination).equals(EXPECTED), "Preview equals exported bytes");
            expectFailure(FileAlreadyExistsException.class, () -> rename.saveNew(destination));
            check(Files.readString(destination).equals(EXPECTED), "Existing source must survive later export");
        } finally {
            Files.deleteIfExists(destination);
            Files.delete(directory);
        }
        if (args.length == 1) chart.saveNew(Path.of(args[0]));
        System.out.println("Flat chart contracts passed");
    }

    private static FlatChart fixture() {
        return FlatChart.empty().addState("Idle").addState("Busy")
            .addEdge(new FlatChart.Edge("Idle", "Retry", "Busy"))
            .addEdge(new FlatChart.Edge("Idle", "Stop", "Idle"))
            .addEdge(new FlatChart.Edge("Busy", "Retry", "Idle"));
    }

    private static void expectFailure(Class<? extends Exception> type, ThrowingCheck action) {
        try {
            action.run();
        } catch (Exception error) {
            if (type.isInstance(error)) return;
            throw new AssertionError("Expected " + type.getSimpleName(), error);
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }

    @FunctionalInterface
    private interface ThrowingCheck {
        void run() throws IOException;
    }
}
