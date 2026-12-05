import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;

/** A scrollable view of the saved photo, independent of the report's thumbnail. */
final class PhotoViewer extends JDialog {
    private static final double MAX_ZOOM = 8;
    private final PhotoCanvas canvas;
    private final JScrollPane scroll;
    private final JLabel percentage = Ui.label("", 13, Font.PLAIN, Ui.MUTED);
    private boolean fitting = true;

    PhotoViewer(Window owner, String itemName, BufferedImage image) {
        super(owner, "Photo — " + itemName, ModalityType.DOCUMENT_MODAL);
        canvas = new PhotoCanvas(image);
        scroll = new JScrollPane(canvas);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(28);
        scroll.getHorizontalScrollBar().setUnitIncrement(28);
        scroll.getViewport().setBackground(canvas.getBackground());
        scroll.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent ignored) {
                if (fitting) fitWindow();
            }
        });
        add(toolbar(), BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        getRootPane().registerKeyboardAction(ignored -> dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);

        GraphicsConfiguration screen = owner.getGraphicsConfiguration();
        Rectangle bounds = screen.getBounds();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
        int availableWidth = Math.max(1, bounds.width - insets.left - insets.right - 40);
        int availableHeight = Math.max(1, bounds.height - insets.top - insets.bottom - 40);
        setMinimumSize(new Dimension(Math.min(470, availableWidth), Math.min(280, availableHeight)));
        setSize(Math.min(960, availableWidth), Math.min(780, availableHeight));
        setLocationRelativeTo(owner);
    }

    private JComponent toolbar() {
        JPanel toolbar = new JPanel(new BorderLayout(7, 0));
        toolbar.setBackground(Ui.SURFACE);
        toolbar.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));

        JPanel tools = Ui.row(5);
        JButton fit = Ui.button("Fit window", false);
        JButton actualSize = Ui.button("100%", false);
        JButton zoomOut = Ui.button("−", false);
        JButton zoomIn = Ui.button("+", false);
        JButton close = Ui.button("Close", false);
        actualSize.setToolTipText("Show saved photo at its actual size");
        zoomOut.getAccessibleContext().setAccessibleName("Zoom out");
        zoomIn.getAccessibleContext().setAccessibleName("Zoom in");
        fit.addActionListener(ignored -> fitWindow());
        actualSize.addActionListener(ignored -> zoomTo(1));
        zoomOut.addActionListener(ignored -> zoomTo(canvas.zoom / 1.35));
        zoomIn.addActionListener(ignored -> zoomTo(canvas.zoom * 1.35));
        close.addActionListener(ignored -> dispose());
        for (JComponent tool : new JComponent[]{fit, actualSize, zoomOut, zoomIn, percentage}) tools.add(tool);
        toolbar.add(tools, BorderLayout.CENTER);
        toolbar.add(close, BorderLayout.EAST);
        return toolbar;
    }

    private double fitZoom() {
        // Measure the whole scroll pane. Current scrollbars might disappear when the image fits.
        return Math.min((double) scroll.getWidth() / canvas.image.getWidth(),
                (double) scroll.getHeight() / canvas.image.getHeight());
    }

    private void fitWindow() {
        fitting = true;
        double zoom = fitZoom();
        if (zoom > 0) updateZoom(Math.min(zoom, MAX_ZOOM));
    }

    private void zoomTo(double requested) {
        fitting = false;
        updateZoom(Math.max(Math.min(1, fitZoom()), Math.min(requested, MAX_ZOOM)));
    }

    private void updateZoom(double zoom) {
        canvas.zoom = zoom;
        canvas.revalidate();
        canvas.repaint();
        percentage.setText(Math.round(zoom * 100) + "%");
    }

    private static final class PhotoCanvas extends JPanel implements Scrollable {
        private final BufferedImage image;
        private double zoom = 1;

        PhotoCanvas(BufferedImage image) {
            this.image = image;
            setBackground(Ui.INK);
            getAccessibleContext().setAccessibleName("Enlarged item photo");
        }

        @Override public Dimension getPreferredSize() {
            return new Dimension(Math.max(1, (int) (image.getWidth() * zoom)),
                    Math.max(1, (int) (image.getHeight() * zoom)));
        }

        @Override protected void paintComponent(Graphics original) {
            super.paintComponent(original);
            Graphics2D graphics = (Graphics2D) original.create();
            Dimension size = getPreferredSize();
            // Scale at paint time, without allocating a new, larger bitmap on every zoom.
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, (getWidth() - size.width) / 2, (getHeight() - size.height) / 2,
                    size.width, size.height, null);
            graphics.dispose();
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int axis, int direction) { return 28; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int axis, int direction) {
            return Math.max(28, (axis == SwingConstants.VERTICAL ? visible.height : visible.width) - 28);
        }
        // Fill the viewport on axes that already fit so the image stays centered.
        @Override public boolean getScrollableTracksViewportWidth() {
            return getParent() instanceof JViewport viewport && getPreferredSize().width <= viewport.getWidth();
        }
        @Override public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof JViewport viewport && getPreferredSize().height <= viewport.getHeight();
        }
    }
}
