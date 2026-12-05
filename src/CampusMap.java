import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.ToolTipManager;
import javax.swing.event.MouseInputAdapter;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * Draws the map and its floating controls. A single transform connects source image pixels
 * to the Swing component so selection still works after resizing, zooming or panning.
 */
final class CampusMap extends JPanel {
    private static final int MAP_BOTTOM_MARGIN = 42;
    private static final Color AREA_OUTLINE = translucent(Ui.BLUE, 32);
    private static final Color AREA_HOVERED = translucent(Ui.GREEN, 42);
    private static final Color AREA_SELECTED = translucent(Ui.GREEN, 72);
    private final BufferedImage image;
    private final SearchBar search;
    private final JPanel mapHint = Ui.surface(15, Color.WHITE);
    private final JPanel zoomControls = Ui.row(3);
    private final JLabel source = Ui.label("DKU campus map · 2023", 12, Font.PLAIN, Ui.MUTED);
    private CampusArea hovered;
    private CampusArea selected;
    private double zoom = 1;
    private double panX, panY;
    private Point press;
    private Point lastDrag;
    private boolean dragged;

    CampusMap(SearchBar search, Consumer<CampusArea> onSelect) throws IOException {
        this.search = search;
        try (var asset = CampusMap.class.getResourceAsStream("/campus-map.jpg")) {
            if (asset == null) throw new IOException("campus-map.jpg must be on the application classpath.");
            image = ImageIO.read(asset);
            if (image == null) throw new IOException("Could not read the campus map.");
        }
        setLayout(null);
        setOpaque(true);
        setBackground(Ui.SURFACE);
        addControls();
        ToolTipManager.sharedInstance().registerComponent(this);

        MouseInputAdapter mouse = new MouseInputAdapter() {
            @Override public void mouseMoved(MouseEvent event) { hover(event.getPoint()); }
            @Override public void mouseExited(MouseEvent event) { hover(null); }

            @Override public void mousePressed(MouseEvent event) {
                if (event.getButton() != MouseEvent.BUTTON1) return;
                press = event.getPoint();
                lastDrag = press;
                dragged = false;
            }

            @Override public void mouseDragged(MouseEvent event) {
                // Allow slight mouse movement during a click, then treat further movement as a drag.
                if (press == null || (!dragged && press.distance(event.getPoint()) < 5)) return;
                dragged = true;
                if (zoom > 1) {
                    panX += event.getX() - lastDrag.x;
                    panY += event.getY() - lastDrag.y;
                    limitPan();
                    setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                    repaint();
                }
                lastDrag = event.getPoint();
            }

            @Override public void mouseReleased(MouseEvent event) {
                if (press == null || event.getButton() != MouseEvent.BUTTON1) return;
                press = null;
                hover(event.getPoint());
                if (!dragged && hovered != null) onSelect.accept(hovered);
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(event -> {
            zoomAt(Math.pow(1.18, -event.getPreciseWheelRotation()), event.getPoint());
            hover(event.getPoint());
        });
    }

    private void addControls() {
        mapHint.setBorder(BorderFactory.createEmptyBorder(12, 15, 12, 15));
        mapHint.add(Ui.label("Click a numbered area to set the found location", 14, Font.BOLD, Ui.GREEN));
        mapHint.setVisible(false);

        JButton zoomOut = Ui.button("−", false);
        JButton zoomIn = Ui.button("+", false);
        JButton reset = Ui.button("Fit map", false);
        zoomOut.getAccessibleContext().setAccessibleName("Zoom out");
        zoomIn.getAccessibleContext().setAccessibleName("Zoom in");
        zoomOut.addActionListener(ignored -> zoomBy(1 / 1.25));
        zoomIn.addActionListener(ignored -> zoomBy(1.25));
        reset.addActionListener(ignored -> resetView());
        zoomControls.add(zoomOut);
        zoomControls.add(zoomIn);
        zoomControls.add(reset);

        // Swing paints the map as this panel's background, then paints its controls on top.
        // Repainting a transparent control now uses this same coordinate system.
        add(search);
        add(mapHint);
        add(zoomControls);
        add(source);
    }

    @Override public void doLayout() {
        int width = getWidth();
        int height = getHeight();
        search.fitToWidth(width - 26);
        place(search, 13, height - search.getPreferredSize().height - 17, width - 26);
        place(mapHint, 13, height - mapHint.getPreferredSize().height - 23, width - 26);
        place(zoomControls, width - zoomControls.getPreferredSize().width - 14, 12, width);
        place(source, width - source.getPreferredSize().width - 15, height - 16, width);
        limitPan();
        if (hovered != null) hover(null);
    }

    private static void place(JComponent control, int x, int y, int maxWidth) {
        Dimension size = control.getPreferredSize();
        control.setBounds(Math.max(0, x), Math.max(0, y), Math.max(0, Math.min(size.width, maxWidth)), size.height);
    }

    void setReportMode(boolean reporting) {
        JComponent outgoing = reporting ? search : mapHint;
        JComponent incoming = reporting ? mapHint : search;
        outgoing.setVisible(false);
        incoming.setVisible(true);
        hover(null);
    }

    void setSelection(CampusArea area) {
        selected = area;
        repaint();
    }

    private void zoomBy(double factor) {
        zoomAt(factor, new Point(getWidth() / 2, getHeight() / 2));
    }

    private void resetView() {
        zoom = 1;
        panX = panY = 0;
        repaint();
    }

    // Fit the entire map at 1x under the floating controls. At higher zooms panning brings
    // the outside edges back into the viewport.
    private double scale() {
        return Math.max(.001, Math.min((double) getWidth() / image.getWidth(),
                (double) viewportHeight() / image.getHeight())) * zoom;
    }

    private int viewportHeight() {
        int extra = search.isVisible() ? search.extraHeight() : 0;
        return Math.max(1, getHeight() - MAP_BOTTOM_MARGIN - extra);
    }

    private AffineTransform mapToScreen() {
        double scale = scale();
        return new AffineTransform(scale, 0, 0, scale,
                (getWidth() - image.getWidth() * scale) / 2 + panX,
                (viewportHeight() - image.getHeight() * scale) / 2 + panY);
    }

    private Point2D mapPoint(Point screenPoint) {
        // Invert the drawing transform before testing the source-image polygons.
        AffineTransform transform = mapToScreen();
        return new Point2D.Double((screenPoint.x - transform.getTranslateX()) / transform.getScaleX(),
                (screenPoint.y - transform.getTranslateY()) / transform.getScaleY());
    }

    private void zoomAt(double factor, Point reference) {
        // Keep the same map point beneath the cursor where the pan limits permit it.
        Point2D before = mapPoint(reference);
        zoom = Math.max(1, Math.min(4.5, zoom * factor));
        Point2D after = mapToScreen().transform(before, null);
        panX += reference.x - after.getX();
        panY += reference.y - after.getY();
        limitPan();
        repaint();
    }

    private void limitPan() {
        // Clamp to the image edges on each axis. Center an axis whose image is smaller than the viewport.
        double maxX = Math.max(0, (image.getWidth() * scale() - getWidth()) / 2);
        double maxY = Math.max(0, (image.getHeight() * scale() - viewportHeight()) / 2);
        panX = Math.max(-maxX, Math.min(panX, maxX));
        panY = Math.max(-maxY, Math.min(panY, maxY));
    }

    private CampusArea areaAt(Point point) {
        Point2D map = mapPoint(point);
        return CampusArea.at(map.getX(), map.getY());
    }

    private void hover(Point point) {
        CampusArea next = point == null ? null : areaAt(point);
        setCursor(Cursor.getPredefinedCursor(next == null ? Cursor.DEFAULT_CURSOR : Cursor.HAND_CURSOR));
        if (next != hovered) {
            hovered = next;
            repaint();
        }
    }

    @Override public String getToolTipText(MouseEvent event) {
        CampusArea area = areaAt(event.getPoint());
        return area == null ? null : area.toString();
    }

    @Override protected void paintComponent(Graphics original) {
        super.paintComponent(original);
        Graphics2D graphics = (Graphics2D) original.create();
        graphics.clipRect(0, 0, getWidth(), getHeight());
        Ui.antialias(graphics);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        AffineTransform transform = mapToScreen();
        graphics.drawImage(image, transform, null);

        // Render the same polygon objects used for hit detection, so outlines stay aligned on resize.
        for (CampusArea area : CampusArea.ALL) {
            Shape path = transform.createTransformedShape(area.outline());
            graphics.setColor(AREA_OUTLINE);
            graphics.setStroke(new BasicStroke(1.05f));
            graphics.draw(path);
            if (area == selected || area == hovered) {
                graphics.setColor(area == selected ? AREA_SELECTED : AREA_HOVERED);
                graphics.fill(path);
                graphics.setColor(Ui.GREEN);
                graphics.setStroke(new BasicStroke(area == selected ? 2.8f : 1.8f));
                graphics.draw(path);
            }
        }
        for (CampusArea area : CampusArea.ALL) drawBadge(graphics, transform, area);
        graphics.dispose();
    }

    private void drawBadge(Graphics2D graphics, AffineTransform transform, CampusArea area) {
        Point2D label = transform.transform(new Point2D.Double(area.labelX(), area.labelY()), null);
        int diameter = getWidth() < 820 ? 21 : 25;
        int x = (int) Math.round(label.getX()) - diameter / 2;
        int y = (int) Math.round(label.getY()) - diameter / 2;
        graphics.setColor(area == selected || area == hovered ? Ui.GREEN : Ui.BLUE);
        graphics.fillOval(x, y, diameter, diameter);
        graphics.setColor(Color.WHITE);
        graphics.setStroke(new BasicStroke(1));
        graphics.drawOval(x, y, diameter, diameter);
        graphics.setFont(new Font("Segoe UI", Font.BOLD, diameter - 11));
        String number = Integer.toString(area.id());
        FontMetrics metrics = graphics.getFontMetrics();
        graphics.drawString(number, x + (diameter - metrics.stringWidth(number)) / 2,
                y + (diameter + metrics.getAscent() - metrics.getDescent()) / 2);
    }

    private static Color translucent(Color color, int alpha) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), alpha);
    }
}
