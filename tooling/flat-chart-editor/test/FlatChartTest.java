package actron.flat.editor;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JList;
import javax.swing.SwingUtilities;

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

    public static void main(String[] args) throws Exception {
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

        SwingUtilities.invokeAndWait(FlatChartTest::verifyDenseRoutesAndSelection);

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

    private static void verifyDenseRoutesAndSelection() {
        var single = FlatChart.empty().addState("Top").addState("Bottom")
            .addEdge(new FlatChart.Edge("Top", "Loop0", "Top"));
        var many = single;
        for (int i = 1; i < 48; i++) {
            many = many.addEdge(new FlatChart.Edge("Top", "Loop" + i, "Top"));
        }
        check(samePixels(render(diagram(single)), render(diagram(many))),
            "48 self-loops at the top node must render as exactly one overview route");

        var oneWay = FlatChart.empty().addState("Top").addState("Bottom")
            .addEdge(new FlatChart.Edge("Top", "Go0", "Bottom"));
        var repeated = oneWay;
        for (int i = 1; i < 47; i++) {
            repeated = repeated.addEdge(new FlatChart.Edge("Top", "Go" + i, "Bottom"));
        }
        check(samePixels(render(diagram(oneWay)), render(diagram(repeated))),
            "Repeated actions on one directed pair must not grow the overview");
        var both = repeated.addEdge(new FlatChart.Edge("Bottom", "Back", "Top"));
        check(!samePixels(render(diagram(repeated)), render(diagram(both))),
            "A reversed direction is a separate route");
        var view = diagram(both);
        var list = new JList<FlatChart.Edge>();
        FlatChartEditor.bindTransitionSelection(list, view);
        list.setListData(both.edges().toArray(FlatChart.Edge[]::new));

        list.setSelectedIndex(0);
        var firstRoute = renderedHighlight(view);
        check(!firstRoute.isEmpty(), "Selecting a transition paints a blue route");
        list.setSelectedIndex(46);
        check(view.getAccessibleContext().getAccessibleDescription().equals("Transition 47: Top  —Go46→  Bottom"),
            "A repeated route still identifies the specific action and list row");
        check(firstRoute.equals(renderedHighlight(view)), "Same endpoints highlight the same geometry");
        list.setSelectedIndex(47);
        check(view.getAccessibleContext().getAccessibleDescription().contains("Transition 48: Bottom  —Back→  Top"),
            "The 48th row identifies the reverse transition");
        var reverseRoute = renderedHighlight(view);
        check(!reverseRoute.isEmpty() && !reverseRoute.equals(firstRoute),
            "Selecting the reverse highlights different geometry");

        var renamed = both.renameState("Bottom", "Ready");
        view.update(renamed);
        list.setListData(renamed.edges().toArray(FlatChart.Edge[]::new));
        check(list.getSelectedIndex() == -1 && renderedHighlight(view).isEmpty(), "Rename resets stale selection");
        list.setSelectedIndex(47);
        check(view.getAccessibleContext().getAccessibleDescription().contains("Ready  —Back→  Top"),
            "Reselection uses the renamed endpoint");
        var deleted = renamed.withoutEdge(47);
        view.update(deleted);
        list.setListData(deleted.edges().toArray(FlatChart.Edge[]::new));
        check(list.getSelectedIndex() == -1 && renderedHighlight(view).isEmpty(), "Delete resets stale selection");
        check(both.kotlinSource().contains("on<ActionGo46>(\"Go46\", StateId(\"Bottom\"))")
            && both.kotlinSource().contains("on<ActionBack>(\"Back\", StateId(\"Top\"))"),
            "Grouping is visual only, action labels and endpoints still export individually");

        var loopView = diagram(many);
        var loopsList = new JList<FlatChart.Edge>();
        FlatChartEditor.bindTransitionSelection(loopsList, loopView);
        loopsList.setListData(many.edges().toArray(FlatChart.Edge[]::new));
        loopsList.setSelectedIndex(47);
        var selectedLoop = render(loopView);
        check(loopView.getAccessibleContext().getAccessibleDescription().contains("Transition 48: Top  —Loop47→  Top"),
            "The 48th self-loop remains individually selectable");
        check(!renderedHighlight(loopView).isEmpty(), "The last self-loop is visible");
        for (int x = 0; x < selectedLoop.getWidth(); x++) {
            check(selectedLoop.getRGB(x, 0) == Color.WHITE.getRGB(), "Loop must not clip at the top border");
        }
    }

    private static FlatDiagram diagram(FlatChart chart) {
        var diagram = new FlatDiagram();
        diagram.setSize(690, 415);
        diagram.update(chart);
        return diagram;
    }

    private static java.util.BitSet renderedHighlight(FlatDiagram diagram) {
        var surface = render(diagram);
        var mask = new java.util.BitSet();
        final int blue = new Color(27, 89, 174).getRGB();
        int width = surface.getWidth();
        for (int y = 0; y < surface.getHeight(); y++) {
            for (int x = 0; x < width; x++) {
                if (surface.getRGB(x, y) == blue) mask.set(y * width + x);
            }
        }
        return mask;
    }

    private static BufferedImage render(FlatDiagram diagram) {
        var surface = new BufferedImage(690, 415, BufferedImage.TYPE_INT_RGB);
        var graphics = surface.createGraphics();
        try {
            diagram.paint(graphics);
        } finally {
            graphics.dispose();
        }
        return surface;
    }

    private static boolean samePixels(BufferedImage first, BufferedImage second) {
        int width = first.getWidth();
        int height = first.getHeight();
        return java.util.Arrays.equals(first.getRGB(0, 0, width, height, null, 0, width),
            second.getRGB(0, 0, width, height, null, 0, width));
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
