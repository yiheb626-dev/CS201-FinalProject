import javax.swing.*;
import javax.swing.border.Border;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;

/** Shared palette, typography and Swing controls for the map, sidebar and photo viewer. */
final class Ui {
    // Sampled from the logo in the official DKU campus map supplied with the project.
    static final Color BLUE = new Color(0x073976);
    static final Color GREEN = new Color(0x0E693E);
    static final Color INK = new Color(0x102D52);
    static final Color MUTED = new Color(0x405A76);
    static final Color HEADER_TEXT = new Color(0xE5EFFA);
    static final Color PALE = new Color(0xE8F1F9);
    static final Color SURFACE = new Color(0xF4F7FC);
    static final Color LINE = new Color(0xCAD9E8);
    static final Color ERROR = new Color(0xA33D28);

    private Ui() {}

    static void installDefaults() {
        // Menus and tooltips can overlap a scrolling form. Give them their own
        // native window so opening or closing one never paints into the form buffer.
        PopupFactory.setSharedInstance(new PopupFactory() {
            @Override public Popup getPopup(Component owner, Component contents, int x, int y) {
                return getPopup(owner, contents, x, y, contents instanceof JPopupMenu || contents instanceof JToolTip);
            }
        });

        // Keep the Swing controls cross-platform and use reliable Windows text metrics.
        Font font = new Font("Segoe UI", Font.PLAIN, 14);
        for (Object key : java.util.Collections.list(UIManager.getDefaults().keys())) {
            if (key.toString().endsWith(".font")) UIManager.put(key, font);
        }
        UIManager.put("ComboBox.background", Color.WHITE);
        UIManager.put("ComboBox.selectionBackground", BLUE);
        UIManager.put("ComboBox.selectionForeground", Color.WHITE);
        UIManager.put("TextField.caretForeground", INK);
        UIManager.put("TextField.selectionBackground", BLUE);
        UIManager.put("TextField.selectionForeground", Color.WHITE);
        UIManager.put("TextArea.selectionBackground", BLUE);
        UIManager.put("TextArea.selectionForeground", Color.WHITE);
        UIManager.put("ToolTip.background", Color.WHITE);
        UIManager.put("ToolTip.foreground", INK);
        UIManager.put("ToolTip.border", BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE), BorderFactory.createEmptyBorder(4, 8, 4, 8)));
    }

    static JLabel label(String text, int size, int style, Color color) {
        JLabel label = new JLabel(text);
        // User-provided item names are plain text, even if they begin with "<html>".
        label.putClientProperty("html.disable", Boolean.TRUE);
        Font font = new Font("Segoe UI", style, size);
        if (text != null && font.canDisplayUpTo(text) >= 0) font = new Font(Font.SANS_SERIF, style, size);
        label.setFont(font);
        label.setForeground(color);
        return label;
    }

    static JButton button(String title, boolean primary) {
        JButton button = new JButton(title) {
            @Override protected void paintComponent(Graphics original) {
                Graphics2D graphics = (Graphics2D) original.create();
                antialias(graphics);
                Color fill = primary ? GREEN : PALE;
                if (!isEnabled()) fill = LINE;
                else if (getModel().isPressed()) fill = fill.darker();
                else if (getModel().isRollover()) fill = primary ? new Color(0x0B5935) : new Color(0xDCE9F5);
                graphics.setColor(fill);
                graphics.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                if (isFocusOwner()) {
                    graphics.setColor(primary ? Color.WHITE : BLUE);
                    graphics.drawRoundRect(3, 3, getWidth() - 7, getHeight() - 7, 8, 8);
                }
                graphics.dispose();
                super.paintComponent(original);
            }
        };
        button.setBorder(BorderFactory.createEmptyBorder(8, 13, 8, 13));
        button.setContentAreaFilled(false);
        button.setFocusPainted(false);
        button.setForeground(primary ? Color.WHITE : BLUE);
        button.setFont(new Font("Segoe UI", Font.BOLD, 14));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return button;
    }

    static JPanel row(int horizontalGap) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, horizontalGap, 0));
        panel.setOpaque(false);
        return panel;
    }

    static JPanel column() {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        return panel;
    }

    static JPanel surface(int radius, Color fill) {
        JPanel panel = new JPanel() {
            @Override protected void paintComponent(Graphics original) {
                Graphics2D graphics = (Graphics2D) original.create();
                antialias(graphics);
                graphics.setColor(fill);
                graphics.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), radius, radius));
                graphics.dispose();
            }
        };
        panel.setOpaque(false);
        return panel;
    }

    static JTextField field(int columns) {
        JTextField field = new JTextField(columns);
        // Logical fonts fall back to installed CJK fonts when the IME commits text.
        field.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        field.setBorder(fieldBorder());
        field.setForeground(INK);
        return field;
    }

    static Border fieldBorder() {
        return BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(LINE),
                BorderFactory.createEmptyBorder(7, 8, 7, 8));
    }

    static JTextArea multiline(String value, int rows) {
        JTextArea field = new JTextArea(value, rows, 24);
        field.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        field.setLineWrap(true);
        field.setWrapStyleWord(true);
        field.setForeground(INK);
        field.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        return field;
    }

    static void antialias(Graphics2D graphics) {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }
}
