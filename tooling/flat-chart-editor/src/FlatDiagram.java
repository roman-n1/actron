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
import java.util.HashMap;
import java.util.List;
import javax.swing.JPanel;

final class FlatDiagram extends JPanel {
    @Serial private static final long serialVersionUID = 1L;
    private static final int NODE_WIDTH = 116;
    private static final int NODE_HEIGHT = 32;
    private static final Color INK = new Color(40, 49, 64);
    private transient FlatChart draft = FlatChart.empty();

    FlatDiagram() {
        setBackground(Color.WHITE);
        setPreferredSize(new Dimension(690, 415));
    }

    void update(FlatChart chart) {
        draft = chart;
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
            var pairCounts = new HashMap<List<String>, Integer>();
            int number = 0;
            for (FlatChart.Edge edge : draft.edges()) {
                var from = positions.get(draft.states().indexOf(edge.from()));
                var to = positions.get(draft.states().indexOf(edge.to()));
                int lane = pairCounts.merge(List.of(edge.from(), edge.to()), 1, Integer::sum) - 1;
                drawEdge(g, from, to, ++number, lane);
            }
            for (int i = 0; i < size; i++) drawNode(g, positions.get(i), draft.states().get(i));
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

    private static void drawEdge(Graphics2D g, Point from, Point to, int number, int lane) {
        g.setColor(INK);
        g.setStroke(new BasicStroke(1.3f));
        if (from.equals(to)) {
            double lift = 43 + 10 * lane;
            var start = new Point(from.x() - 24, from.y() - NODE_HEIGHT / 2.0);
            var end = new Point(from.x() + 24, start.y());
            g.draw(new CubicCurve2D.Double(start.x(), start.y(), start.x() - 16, start.y() - lift,
                end.x() + 16, end.y() - lift, end.x(), end.y()));
            arrow(g, new Point(end.x() + 16, end.y() - lift), end);
            marker(g, new Point(from.x(), start.y() - lift * 0.75), number);
            return;
        }

        double dx = to.x() - from.x();
        double dy = to.y() - from.y();
        double length = Math.hypot(dx, dy);
        double bend = 23 + 16 * lane;
        var center = new Point((from.x() + to.x()) / 2.0 - bend * dy / length,
            (from.y() + to.y()) / 2.0 + bend * dx / length);
        var start = border(from, center);
        var end = border(to, center);
        g.draw(new QuadCurve2D.Double(start.x(), start.y(), center.x(), center.y(), end.x(), end.y()));
        arrow(g, center, end);
        marker(g, new Point((start.x() + 2 * center.x() + end.x()) / 4.0,
            (start.y() + 2 * center.y() + end.y()) / 4.0), number);
    }

    private static Point border(Point node, Point toward) {
        double dx = toward.x() - node.x();
        double dy = toward.y() - node.y();
        double ratio = 1 / Math.max(Math.abs(dx) / (NODE_WIDTH / 2.0), Math.abs(dy) / (NODE_HEIGHT / 2.0));
        return new Point(node.x() + dx * ratio, node.y() + dy * ratio);
    }

    private static void marker(Graphics2D g, Point point, int number) {
        g.setColor(Color.WHITE);
        g.fillOval((int) point.x() - 9, (int) point.y() - 9, 18, 18);
        g.setColor(INK);
        g.drawOval((int) point.x() - 9, (int) point.y() - 9, 18, 18);
        drawCentered(g, Integer.toString(number), point);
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

    private record Point(double x, double y) {}
}
