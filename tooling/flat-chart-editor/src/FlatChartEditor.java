package actron.flat.editor;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.io.IOException;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;

final class FlatChartEditor {
    private final JFrame window = new JFrame("Actron flat chart sketch");
    private final JList<String> states = new JList<>();
    private final JList<FlatChart.Edge> edges = new JList<>();
    private final JTextArea source = new JTextArea(14, 50);
    private final JLabel status = new JLabel(" ");
    private final FlatDiagram diagram = new FlatDiagram();
    private final JButton save = new JButton("Save new .kt…");
    private FlatChart draft = FlatChart.empty();

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new FlatChartEditor().show());
    }

    private void show() {
        states.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        edges.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        bindTransitionSelection(edges, diagram);
        var edgeRenderer = new DefaultListCellRenderer();
        edges.setCellRenderer((list, edge, index, selected, focused) -> edgeRenderer.getListCellRendererComponent(
            list, (index + 1) + ". " + edge, index, selected, focused));
        source.setEditable(false);
        source.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        save.addActionListener(event -> save());

        var edit = new JPanel(new GridLayout(2, 1, 0, 6));
        edit.add(listPanel("States (* initial)", states,
            button("Add…", this::addState), button("Rename…", this::renameState),
            button("Make initial", this::chooseInitial), button("Remove", this::removeState)));
        edit.add(listPanel("Transitions", edges,
            button("Add…", () -> editEdge(-1)), button("Edit…", this::editSelectedEdge),
            button("Remove", this::removeEdge)));

        var graph = new JScrollPane(diagram);
        graph.setBorder(BorderFactory.createTitledBorder("Diagram · select a transition in the list"));
        var top = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, edit, graph);
        top.setResizeWeight(0.35);
        var preview = new JScrollPane(source);
        preview.setBorder(BorderFactory.createTitledBorder("Read-only Kotlin preview"));
        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, top, preview);
        split.setResizeWeight(0.62);

        var footer = new JPanel(new BorderLayout());
        footer.add(status, BorderLayout.CENTER);
        footer.add(save, BorderLayout.LINE_END);
        var layout = new JPanel(new BorderLayout(0, 8));
        layout.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        layout.add(new JLabel("Flat action transitions only. No imports, guards, timers, effects or nested states."), BorderLayout.PAGE_START);
        layout.add(split, BorderLayout.CENTER);
        layout.add(footer, BorderLayout.PAGE_END);
        window.setContentPane(layout);
        window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        window.setMinimumSize(new Dimension(790, 640));
        window.setSize(1000, 790);
        refresh("Add a state to start.");
        window.setLocationByPlatform(true);
        window.setVisible(true);
    }

    private void addState() {
        String name = JOptionPane.showInputDialog(window, "State name:");
        if (name != null) perform(() -> draft.addState(name.strip()));
    }

    private void renameState() {
        int selected = states.getSelectedIndex();
        if (selected < 0) {
            status.setText("Select a state to rename.");
            return;
        }
        String from = draft.states().get(selected);
        String to = JOptionPane.showInputDialog(window, "State name:", from);
        if (to != null) perform(() -> draft.renameState(from, to.strip()));
    }

    private void chooseInitial() {
        int selected = states.getSelectedIndex();
        if (selected < 0) status.setText("Select an initial state.");
        else perform(() -> draft.makeInitial(draft.states().get(selected)));
    }

    private void removeState() {
        int selected = states.getSelectedIndex();
        if (selected < 0) {
            status.setText("Select a state to remove.");
            return;
        }
        String name = draft.states().get(selected);
        if (JOptionPane.showConfirmDialog(window, "Remove " + name + " and its transitions?",
            "Remove state", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            perform(() -> draft.withoutState(name));
        }
    }

    private void editSelectedEdge() {
        int selected = edges.getSelectedIndex();
        if (selected < 0) status.setText("Select a transition to edit.");
        else editEdge(selected);
    }

    private void editEdge(int index) {
        if (draft.states().isEmpty()) {
            status.setText("Add a state before editing transitions.");
            return;
        }
        String[] names = draft.states().toArray(String[]::new);
        var from = new JComboBox<>(names);
        var to = new JComboBox<>(names);
        var action = new JTextField();
        if (index >= 0) {
            var edge = draft.edges().get(index);
            from.setSelectedItem(edge.from());
            to.setSelectedItem(edge.to());
            action.setText(edge.action());
        }
        var fields = new JPanel(new GridLayout(3, 2, 6, 6));
        fields.add(new JLabel("From:"));
        fields.add(from);
        fields.add(new JLabel("Action:"));
        fields.add(action);
        fields.add(new JLabel("To:"));
        fields.add(to);
        if (JOptionPane.showConfirmDialog(window, fields, "Transition", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            var edge = new FlatChart.Edge(names[from.getSelectedIndex()], action.getText().strip(), names[to.getSelectedIndex()]);
            if (index < 0) perform(() -> draft.addEdge(edge));
            else perform(() -> draft.replaceEdge(index, edge));
        }
    }

    private void removeEdge() {
        int selected = edges.getSelectedIndex();
        if (selected < 0) status.setText("Select a transition to remove.");
        else perform(() -> draft.withoutEdge(selected));
    }

    private void save() {
        var chooser = new JFileChooser();
        chooser.setDialogTitle("Save to a new Kotlin file");
        if (chooser.showSaveDialog(window) != JFileChooser.APPROVE_OPTION) return;
        try {
            var location = chooser.getSelectedFile().toPath();
            draft.saveNew(location);
            status.setText("Saved " + location.getFileName());
        } catch (IOException | IllegalArgumentException error) {
            status.setText("Not saved: " + error.getMessage());
        }
    }

    private void perform(java.util.function.Supplier<FlatChart> update) {
        try {
            draft = update.get();
            refresh(" ");
        } catch (IllegalArgumentException error) {
            status.setText(error.getMessage());
        }
    }

    private void refresh(String message) {
        states.setListData(draft.states().stream().map(name -> name.equals(draft.initial()) ? "* " + name : name)
            .toArray(String[]::new));
        diagram.update(draft);
        edges.setListData(draft.edges().toArray(FlatChart.Edge[]::new));
        boolean exportable = !draft.states().isEmpty();
        source.setText(exportable ? draft.kotlinSource() : "");
        source.setCaretPosition(0);
        var unreachable = draft.unreachableStates();
        save.setEnabled(exportable && unreachable.isEmpty());
        status.setText(unreachable.isEmpty()
            ? message : "Connect from the initial state: " + String.join(", ", unreachable));
    }

    static void bindTransitionSelection(JList<FlatChart.Edge> list, FlatDiagram diagram) {
        list.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) diagram.selectTransition(list.getSelectedIndex());
        });
    }

    private static JPanel listPanel(String title, JList<?> items, JButton... buttons) {
        var result = new JPanel(new BorderLayout(0, 4));
        result.setBorder(BorderFactory.createTitledBorder(title));
        result.add(new JScrollPane(items), BorderLayout.CENTER);
        var controls = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 2));
        for (var button : buttons) controls.add(button);
        result.add(controls, BorderLayout.PAGE_END);
        return result;
    }

    private static JButton button(String name, Runnable action) {
        var button = new JButton(name);
        button.addActionListener(event -> action.run());
        return button;
    }
}
