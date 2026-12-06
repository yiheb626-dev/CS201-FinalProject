import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/** Holds editable report fields until they can be turned into a validated draft for saving. */
final class ReportForm extends JPanel {
    /** Captures the validated metadata and decoded image together at the point of submission. */
    record Draft(FoundItem item, BufferedImage photo) {}

    static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    private final JTextField name = Ui.field(18);
    private final JComboBox<ItemType> type = new JComboBox<>(ItemType.values());
    private final JTextField time = Ui.field(18);
    private final JComboBox<CampusArea> area = new JComboBox<>(CampusArea.ALL.toArray(CampusArea[]::new));
    private final JTextArea description = Ui.multiline("", 3);
    private final JTextField phone = Ui.field(18);
    private final JTextField email = Ui.field(18);
    private final JLabel preview = Ui.label("JPEG or PNG", 13, Font.PLAIN, Ui.MUTED);
    private final JTextArea feedback = Ui.multiline("", 2);
    private final JButton submit = Ui.button("Save report", true);
    private final JButton choose = Ui.button("Choose photo", false);
    private BufferedImage photo;

    ReportForm(CampusArea initialArea, Consumer<CampusArea> onArea, Consumer<Draft> onSave) {
        super(new BorderLayout());
        setOpaque(false);
        JPanel fields = Ui.column();
        fields.setBorder(BorderFactory.createEmptyBorder(0, 2, 8, 7));
        type.setSelectedIndex(-1);
        area.setSelectedItem(initialArea);
        area.addActionListener(ignored -> onArea.accept(selectedArea()));
        time.setText(WHEN.format(LocalDateTime.now(CAMPUS_ZONE)));
        time.setToolTipText("Campus time, YYYY-MM-DD HH:MM (24-hour clock)");
        email.setToolTipText("Enter a phone number, email address, or both.");

        field(fields, "Item name", name, name);
        field(fields, "Item type", type, type);
        field(fields, "Found at  /  YYYY-MM-DD HH:MM", time, time);
        field(fields, "Location  /  choose here or click the map", area, area);
        JScrollPane notes = new JScrollPane(description);
        // Repaint the viewport through the window buffer when the composing caret scrolls.
        notes.getViewport().setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
        notes.setBorder(BorderFactory.createLineBorder(Ui.LINE));
        notes.setPreferredSize(new Dimension(220, 59));
        field(fields, "Description (optional)", notes, description);
        JPanel contacts = new JPanel(new GridLayout(1, 2, 7, 0));
        contacts.setOpaque(false);
        JPanel phoneColumn = Ui.column();
        JPanel emailColumn = Ui.column();
        field(phoneColumn, "Phone", phone, phone);
        field(emailColumn, "Email", email, email);
        contacts.add(phoneColumn);
        contacts.add(emailColumn);
        field(fields, "Finder contact  /  at least one", contacts, phone);

        JPanel photos = new JPanel(new BorderLayout(6, 6));
        photos.setOpaque(false);
        photos.setPreferredSize(new Dimension(220, 63));
        photos.add(choose, BorderLayout.WEST);
        photos.add(preview, BorderLayout.CENTER);
        preview.getAccessibleContext().setAccessibleName("Selected photo preview");
        field(fields, "Item photo", photos, choose);
        choose.addActionListener(ignored -> choosePhoto());

        feedback.setOpaque(false);
        feedback.setEditable(false);
        feedback.setFocusable(false);
        feedback.setForeground(Ui.ERROR);
        feedback.setBorder(null);
        feedback.setVisible(false);

        JPanel footer = new JPanel(new BorderLayout(0, 4));
        footer.setOpaque(false);
        footer.add(feedback, BorderLayout.NORTH);
        footer.add(submit, BorderLayout.SOUTH);
        JScrollPane fieldScroll = scroll(fields);
        // A menu is anchored to its field's screen position when opened. Scrolling moves that anchor.
        fieldScroll.getViewport().addChangeListener(ignored -> {
            type.hidePopup();
            area.hidePopup();
        });
        add(fieldScroll, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);

        submit.addActionListener(ignored -> {
            feedback("");
            try {
                onSave.accept(readDraft());
            } catch (IllegalArgumentException error) {
                feedback(error.getMessage());
            }
        });
    }

    void setArea(CampusArea selection) { area.setSelectedItem(selection); }

    CampusArea selectedArea() { return (CampusArea) area.getSelectedItem(); }

    void focusItemName() { name.requestFocusInWindow(); }

    void setSaving(boolean saving) {
        for (JComponent component : new JComponent[]{name, type, time, area, description, phone, email, choose, submit}) {
            component.setEnabled(!saving);
        }
        submit.setText(saving ? "Saving…" : "Save report");
    }

    void feedback(String message) {
        feedback.setText(message);
        feedback.setVisible(!message.isBlank());
    }

    private Draft readDraft() {
        if (type.getSelectedItem() == null) throw new IllegalArgumentException("Choose an item type.");
        CampusArea location = selectedArea();
        if (location == null) throw new IllegalArgumentException("Click a map area or choose a location.");
        String address = email.getText().strip();
        try {
            FoundItem.validateEmailForNewReport(address);
        } catch (IllegalArgumentException error) {
            email.requestFocusInWindow();
            throw error;
        }
        if (photo == null) throw new IllegalArgumentException("Attach a photo of the item.");
        LocalDateTime foundAt;
        try {
            foundAt = LocalDateTime.parse(time.getText().strip(), WHEN);
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("Enter the found time as YYYY-MM-DD HH:MM.");
        }
        // A record stores campus wall-clock time, independent of the machine's time zone.
        if (foundAt.isAfter(LocalDateTime.now(CAMPUS_ZONE))) {
            throw new IllegalArgumentException("The found time cannot be in the future.");
        }
        return new Draft(new FoundItem(UUID.randomUUID(), (ItemType) type.getSelectedItem(), foundAt,
                location.id(), name.getText(), description.getText(), phone.getText(), address), photo);
    }

    private void choosePhoto() {
        // AWT uses the operating system's file picker. PhotoFiles validates the selected contents.
        FileDialog dialog = new FileDialog(JOptionPane.getFrameForComponent(this),
                "Choose a photo of the found item", FileDialog.LOAD);
        File[] selection;
        try {
            dialog.setVisible(true);
            selection = dialog.getFiles();
        } finally {
            dialog.dispose();
        }
        if (selection.length == 0) return;
        Path path = selection[0].toPath();
        feedback("");
        choose.setEnabled(false);
        submit.setEnabled(false);

        // Decode large photos away from Swing's event dispatch thread.
        new SwingWorker<BufferedImage, Void>() {
            @Override protected BufferedImage doInBackground() throws Exception { return PhotoFiles.importPhoto(path); }

            @Override protected void done() {
                try {
                    // Keep the previously chosen photo if this import fails.
                    photo = get();
                    preview.setText("");
                    preview.setIcon(new ImageIcon(PhotoFiles.fit(photo, 110, 58)));
                } catch (ExecutionException error) {
                    feedback(error.getCause().getMessage());
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    feedback("Photo selection was interrupted.");
                } finally {
                    choose.setEnabled(true);
                    submit.setEnabled(true);
                }
            }
        }.execute();
    }

    private static void field(JPanel fields, String title, JComponent holder, JComponent control) {
        JLabel label = Ui.label(title, 13, Font.BOLD, Ui.INK);
        label.setLabelFor(control);
        label.setAlignmentX(LEFT_ALIGNMENT);
        holder.setAlignmentX(LEFT_ALIGNMENT);
        holder.setMaximumSize(new Dimension(Integer.MAX_VALUE, holder.getPreferredSize().height));
        fields.add(label);
        fields.add(Box.createVerticalStrut(4));
        fields.add(holder);
        fields.add(Box.createVerticalStrut(7));
    }

    static JScrollPane scroll(JComponent content) {
        // Track the sidebar width even when two form fields have a larger combined preferred width.
        JScrollPane scroll = new JScrollPane(new SidebarViewport(content), ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);
        scroll.setBackground(Color.WHITE);
        JViewport viewport = scroll.getViewport();
        viewport.setBackground(Color.WHITE);
        // Repaint the sidebar contents when scrolling so it owns all pixels above its background.
        viewport.setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    private static final class SidebarViewport extends JPanel implements Scrollable {
        SidebarViewport(JComponent content) {
            super(new BorderLayout());
            setOpaque(false);
            add(content, BorderLayout.NORTH);
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int axis, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int axis, int direction) {
            return Math.max(16, visible.height - 16);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}

