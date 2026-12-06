import javax.swing.JRootPane;
import javax.swing.RepaintManager;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.image.BufferedImage;

/** Paints the main window through a stable buffer at the display's native pixel scale. */
final class CampusWindowRoot extends JRootPane {
    private BufferedImage buffer;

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
        if (!(graphics instanceof Graphics2D target) || isPaintingForPrint()) {
            super.paint(graphics);
            return;
        }
        Rectangle region = new Rectangle(0, 0, getWidth(), getHeight());
        Rectangle clip = target.getClipBounds();
        if (clip != null) region = region.intersection(clip);
        if (region.isEmpty()) return;

        // Use the actual Swing transform, including its fractional device-pixel origin. Scaling
        // a logical-size bitmap afterward would blur the map and text on a high-DPI monitor.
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
        if (buffer == null || buffer.getWidth() < pixels.width || buffer.getHeight() < pixels.height) {
            buffer = new BufferedImage(pixels.width, pixels.height, BufferedImage.TYPE_INT_RGB);
        }
        BufferedImage frame = buffer.getSubimage(0, 0, pixels.width, pixels.height);

        // The IME caret uses XOR. Drawing it into a BufferedImage leaves the native surface intact.
        // Present only the freshly drawn rectangle so stale pixels cannot cover a different panel.
        Graphics2D staging = frame.createGraphics();
        try {
            staging.setColor(getContentPane().getBackground());
            staging.fillRect(0, 0, pixels.width, pixels.height);
            staging.setRenderingHints(target.getRenderingHints());
            staging.translate(-pixels.x, -pixels.y);
            staging.transform(toDevice);
            staging.clip(region);
            super.paint(staging);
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

    private static final class WindowRepaintManager extends RepaintManager {
        // Child panels can still ask Swing for a shared buffer during a top-level paint.
        // The campus root already supplies their buffer. Dialogs keep Swing's default behavior.
        @Override public Image getOffscreenBuffer(Component component, int width, int height) {
            if (SwingUtilities.getRootPane(component) instanceof CampusWindowRoot) return null;
            return super.getOffscreenBuffer(component, width, height);
        }

        @Override public Image getVolatileOffscreenBuffer(Component component, int width, int height) {
            if (SwingUtilities.getRootPane(component) instanceof CampusWindowRoot) return null;
            return super.getVolatileOffscreenBuffer(component, width, height);
        }
    }
}
