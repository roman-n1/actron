package actron.flat.editor;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.CubicCurve2D;
import java.awt.geom.Path2D;
import java.awt.geom.QuadCurve2D;
import java.io.Serial;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import javax.swing.JPanel;

final class FlatDiagram extends JPanel {
    @Serial private static final long serialVersionUID = 1L;
    private static final int NODE_WIDTH = 116;
    private static final int NODE_HEIGHT = 32;
    private static final Color INK = new Color(40, 49, 64);
    private static final Color OVERVIEW = new Color(120, 132, 148);
    private static final Color HIGHLIGHT = new Color(27, 89, 174);
    private transient FlatChart draft = FlatChart.empty();
    private int selectedTransition = -1;

    FlatDiagram() {
        setBackground(Color.WHITE);
        setPreferredSize(new Dimension(690, 415));
    }

    void update(FlatChart chart) {
        draft = chart;
        selectTransition(-1);
    }

    void selectTransition(int index) {
        selectedTransition = index >= 0 && index < draft.edges().size() ? index : -1;
        getAccessibleContext().setAccessibleDescription(selectedTransition < 0
            ? "Select a transition in the list to highlight its route."
            : "Transition " + (selectedTransition + 1) + ": " + draft.edges().get(selectedTransition));
        repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        var g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(INK);
            int size = draft.states().size();
            if (size == 0) {
                g.drawString("Add a state to see the diagram.", 18, 30);
                return;
            }
            var positions = positions(size);
            var routes = new LinkedHashSet<Route>();
            for (FlatChart.Edge edge : draft.edges()) routes.add(Route.of(edge));
            if (selectedTransition < 0) {
                for (Route route : routes) drawRoute(g, positions, route, false);
            } else {
                var focused = Route.of(draft.edges().get(selectedTransition));
                for (Route route : routes) {
                    if (!route.equals(focused)) drawRoute(g, positions, route, false);
                }
                drawRoute(g, positions, focused, true);
            }
            for (int i = 0; i < size; i++) drawNode(g, positions.get(i), draft.states().get(i));
            g.setColor(INK);
            g.drawString(selectedTransition < 0 ? "Select a transition to highlight its route."
                : "Transition " + (selectedTransition + 1) + " highlighted", 18, 22);
        } finally {
            g.dispose();
        }
    }

    private List<Point> positions(int size) {
        var result = new ArrayList<Point>();
        double horizontal = Math.max(100, getWidth() / 2.0 - 92);
        double vertical = Math.max(65, getHeight() / 2.0 - 75);
        for (int i = 0; i < size; i++) {
            double angle = (2 * Math.PI * i) / size - Math.PI / 2;
            result.add(new Point(getWidth() / 2.0 + horizontal * Math.cos(angle),
                getHeight() / 2.0 + (size == 1 ? 0 : vertical * Math.sin(angle))));
        }
        return result;
    }

    private void drawRoute(Graphics2D g, List<Point> positions, Route route, boolean highlighted) {
        var from = positions.get(draft.states().indexOf(route.from()));
        var to = positions.get(draft.states().indexOf(route.to()));
        g.setColor(highlighted ? HIGHLIGHT : OVERVIEW);
        g.setStroke(new BasicStroke(highlighted ? 2.8f : 1.3f));
        if (from.equals(to)) {
            double lift = 43;
            var start = new Point(from.x() - 24, from.y() - NODE_HEIGHT / 2.0);
            var end = new Point(from.x() + 24, start.y());
            g.draw(new CubicCurve2D.Double(start.x(), start.y(), start.x() - 16, start.y() - lift,
                end.x() + 16, end.y() - lift, end.x(), end.y()));
            arrow(g, new Point(end.x() + 16, end.y() - lift), end);
            return;
        }

        double dx = to.x() - from.x();
        double dy = to.y() - from.y();
        double length = Math.hypot(dx, dy);
        double bend = 23;
        var center = new Point((from.x() + to.x()) / 2.0 - bend * dy / length,
            (from.y() + to.y()) / 2.0 + bend * dx / length);
        var start = border(from, center);
        var end = border(to, center);
        g.draw(new QuadCurve2D.Double(start.x(), start.y(), center.x(), center.y(), end.x(), end.y()));
        arrow(g, center, end);
    }

    private static Point border(Point node, Point toward) {
        double dx = toward.x() - node.x();
        double dy = toward.y() - node.y();
        double ratio = 1 / Math.max(Math.abs(dx) / (NODE_WIDTH / 2.0), Math.abs(dy) / (NODE_HEIGHT / 2.0));
        return new Point(node.x() + dx * ratio, node.y() + dy * ratio);
    }

    private static void arrow(Graphics2D g, Point control, Point end) {
        double angle = Math.atan2(end.y() - control.y(), end.x() - control.x());
        var path = new Path2D.Double();
        path.moveTo(end.x(), end.y());
        path.lineTo(end.x() - 9 * Math.cos(angle - 0.4), end.y() - 9 * Math.sin(angle - 0.4));
        path.lineTo(end.x() - 9 * Math.cos(angle + 0.4), end.y() - 9 * Math.sin(angle + 0.4));
        path.closePath();
        g.fill(path);
    }

    private void drawNode(Graphics2D g, Point center, String name) {
        int x = (int) center.x() - NODE_WIDTH / 2;
        int y = (int) center.y() - NODE_HEIGHT / 2;
        boolean initial = name.equals(draft.initial());
        g.setColor(initial ? new Color(202, 228, 248) : new Color(235, 239, 244));
        g.fillRoundRect(x, y, NODE_WIDTH, NODE_HEIGHT, 12, 12);
        g.setColor(INK);
        g.setStroke(new BasicStroke(1.3f));
        g.drawRoundRect(x, y, NODE_WIDTH, NODE_HEIGHT, 12, 12);
        String label = initial ? "* " + name : name;
        if (g.getFontMetrics().stringWidth(label) > NODE_WIDTH - 12) {
            do {
                label = label.substring(0, label.length() - 1);
            } while (g.getFontMetrics().stringWidth(label + "…") > NODE_WIDTH - 12);
            label += "…";
        }
        drawCentered(g, label, center);
    }

    private static void drawCentered(Graphics2D g, String text, Point center) {
        var font = g.getFontMetrics();
        g.drawString(text, (float) (center.x() - font.stringWidth(text) / 2.0),
            (float) (center.y() + (font.getAscent() - font.getDescent()) / 2.0));
    }

    private record Route(String from, String to) {
        static Route of(FlatChart.Edge edge) {
            return new Route(edge.from(), edge.to());
        }
    }

    private record Point(double x, double y) {}
}
