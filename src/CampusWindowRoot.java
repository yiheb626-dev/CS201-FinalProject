import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.RepaintManager;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;

/** Paints the main window through a stable buffer at the display's native pixel scale. */
final class CampusWindowRoot extends JRootPane {
    private final PixelBuffer buffer = new PixelBuffer();

    CampusWindowRoot() {
        setOpaque(true);
        setDoubleBuffered(false);
        if (!(RepaintManager.currentManager(this) instanceof WindowRepaintManager)) {
            RepaintManager.setCurrentManager(new WindowRepaintManager());
        }
    }

    @Override protected boolean isPaintingOrigin() {
        // Swing must route a text caret's repaint through this buffer as well as full-window paints.
        return true;
    }

    @Override public void paint(Graphics graphics) {
        if (isPaintingForPrint()) super.paint(graphics);
        else buffer.paint(graphics, getWidth(), getHeight(), getContentPane().getBackground(), super::paint);
    }

    static void bufferPopup(Component menu) {
        // PopupFactory has attached the menu to its native window, but hasn't shown it yet.
        // Keep Swing's own popup sizing and input handling. Its window may be reused on reopening.
        JRootPane root = SwingUtilities.getRootPane(menu);
        if (root == null || root instanceof CampusWindowRoot || root.getContentPane() instanceof PopupPane) return;
        root.setDoubleBuffered(false);
        PopupPane pane = new PopupPane();
        root.setContentPane(pane);
        pane.add(menu, BorderLayout.CENTER);
    }

    private static final class PopupPane extends JPanel {
        private final PixelBuffer buffer = new PixelBuffer();

        PopupPane() {
            super(new BorderLayout(), false);
        }

        @Override protected boolean isPaintingOrigin() {
            // Row highlights and scrollbar repaints use the same buffer as the full popup.
            return true;
        }

        @Override public void paint(Graphics graphics) {
            if (isPaintingForPrint()) super.paint(graphics);
            else buffer.paint(graphics, getWidth(), getHeight(), getBackground(), super::paint);
        }
    }

    private static final class PixelBuffer {
        private BufferedImage image;

        void paint(Graphics graphics, int width, int height, Color background, Consumer<Graphics> paintContents) {
            if (!(graphics instanceof Graphics2D target)) {
                paintContents.accept(graphics);
                return;
            }
            Rectangle region = new Rectangle(0, 0, width, height);
            Rectangle clip = target.getClipBounds();
            if (clip != null) region = region.intersection(clip);
            if (region.isEmpty()) return;

            // Preserve the screen transform and pixel alignment at fractional display scales.
            AffineTransform toDevice = target.getTransform();
            Rectangle pixels = toDevice.createTransformedShape(region).getBounds();
            if (pixels.isEmpty()) return;
            AffineTransform imageToWindow;
            try {
                imageToWindow = toDevice.createInverse();
            } catch (NoninvertibleTransformException ignored) {
                return;
            }
            imageToWindow.translate(pixels.x, pixels.y);
            if (image == null || image.getWidth() < pixels.width || image.getHeight() < pixels.height) {
                image = new BufferedImage(pixels.width, pixels.height, BufferedImage.TYPE_INT_RGB);
            }
            BufferedImage frame = image.getSubimage(0, 0, pixels.width, pixels.height);

            // Draw into a regular image and present only the freshly drawn region.
            // This also keeps the IME caret's XOR drawing off the native window surface.
            Graphics2D staging = frame.createGraphics();
            try {
                staging.setColor(background);
                staging.fillRect(0, 0, pixels.width, pixels.height);
                staging.setRenderingHints(target.getRenderingHints());
                staging.translate(-pixels.x, -pixels.y);
                staging.transform(toDevice);
                staging.clip(region);
                paintContents.accept(staging);
            } finally {
                staging.dispose();
            }
            Graphics2D screen = (Graphics2D) target.create();
            try {
                screen.clip(region);
                screen.drawImage(frame, imageToWindow, null);
            } finally {
                screen.dispose();
            }
        }
    }

    private static final class WindowRepaintManager extends RepaintManager {
        // Child components use the buffer of their own window during both partial and full paints.
        private boolean hasOwnBuffer(Component component) {
            JRootPane root = SwingUtilities.getRootPane(component);
            return root instanceof CampusWindowRoot || root != null && root.getContentPane() instanceof PopupPane;
        }

        @Override public Image getOffscreenBuffer(Component component, int width, int height) {
            if (hasOwnBuffer(component)) return null;
            return super.getOffscreenBuffer(component, width, height);
        }

        @Override public Image getVolatileOffscreenBuffer(Component component, int width, int height) {
            if (hasOwnBuffer(component)) return null;
            return super.getVolatileOffscreenBuffer(component, width, height);
        }
    }
}
