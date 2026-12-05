import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/** Floating controls for combining filters, resetting the map view and opening a report draft. */
final class SearchBar extends JPanel {
    private final GridBagLayout controlsLayout = new GridBagLayout();
    private final JPanel controls = Ui.surface(16, Color.WHITE);
    private final JPanel selectors = filterRow();
    private final JPanel datesAndActions = filterRow();
    private final JComboBox<Object> type = new JComboBox<>();
    private final JComboBox<Object> area = new JComboBox<>();
    private final JTextField from = Ui.field(8);
    private final JTextField through = Ui.field(8);
    private final Dimension singleRowSize;
    private boolean compact;

    SearchBar(Runnable onSearch, Runnable onClear, Runnable onAdd) {
        super(new BorderLayout(8, 0));
        setOpaque(false);

        type.addItem("All types");
        for (ItemType value : ItemType.values()) type.addItem(value);
        area.addItem("All areas");
        for (CampusArea value : CampusArea.ALL) area.addItem(value);
        sizeForOptions(type);
        sizeForOptions(area);
        for (JTextField date : new JTextField[]{from, through}) {
            date.setPreferredSize(new Dimension(101, 35));
            date.setMinimumSize(new Dimension(96, 35));
        }
        from.setToolTipText("Start date in YYYY-MM-DD (inclusive)");
        through.setToolTipText("End date in YYYY-MM-DD (inclusive)");

        controls.setLayout(controlsLayout);
        controls.setBorder(BorderFactory.createEmptyBorder(9, 10, 9, 10));

        JButton search = Ui.button("Search", true);
        JButton reset = Ui.button("Clear", false);
        JButton add = Ui.button("+", true);
        add.setFont(add.getFont().deriveFont(26f));
        add.setPreferredSize(new Dimension(45, 55));
        add.setToolTipText("Report a found item");
        add.getAccessibleContext().setAccessibleName("Report a found item");

        addControl(selectors, "Item type", type, 0);
        addControl(selectors, "Location", area, 1);
        addControl(datesAndActions, "From date", from, 0);
        addControl(datesAndActions, "Through date", through, 1);
        addButton(datesAndActions, search, 2);
        addButton(datesAndActions, reset, 3);
        controls.add(selectors, rowPosition(0, 0));
        controls.add(datesAndActions, rowPosition(1, 0));

        search.addActionListener(ignored -> onSearch.run());
        from.addActionListener(ignored -> onSearch.run());
        through.addActionListener(ignored -> onSearch.run());
        reset.addActionListener(ignored -> {
            clear();
            onClear.run();
        });
        add.addActionListener(ignored -> onAdd.run());
        add(controls, BorderLayout.CENTER);
        JPanel addSlot = new JPanel(new GridBagLayout());
        addSlot.setOpaque(false);
        addSlot.add(add);
        add(addSlot, BorderLayout.EAST);
        singleRowSize = getPreferredSize();
    }

    void fitToWidth(int width) {
        boolean needsTwoRows = width < singleRowSize.width;
        if (needsTwoRows == compact) return;
        compact = needsTwoRows;
        // Move groups instead of recreating fields, so resizing preserves the query and focus.
        controlsLayout.setConstraints(datesAndActions, compact ? rowPosition(0, 1) : rowPosition(1, 0));
        controls.invalidate();
        invalidate();
    }

    int extraHeight() { return getPreferredSize().height - singleRowSize.height; }

    ReportIndex.Filter filter() {
        // The first option in each selector represents the absence of that filter.
        CampusArea location = selectedArea();
        return new ReportIndex.Filter(type.getSelectedItem() instanceof ItemType value ? value : null,
                location == null ? null : location.id(), parseDate(from), parseDate(through));
    }

    CampusArea selectedArea() {
        return area.getSelectedItem() instanceof CampusArea value ? value : null;
    }

    void showArea(CampusArea selected) {
        // A map click starts a fresh area query. Users can then add date or type filters.
        clear();
        area.setSelectedItem(selected);
    }

    void clear() {
        type.setSelectedIndex(0);
        area.setSelectedIndex(0);
        from.setText("");
        through.setText("");
    }

    private static LocalDate parseDate(JTextField field) {
        String value = field.getText().strip();
        if (value.isEmpty()) return null;
        try {
            if (value.length() != 10) throw new DateTimeParseException("Use a four-digit year", value, 0);
            return LocalDate.parse(value);
        } catch (DateTimeParseException error) {
            field.requestFocusInWindow();
            throw new IllegalArgumentException("Enter search dates as YYYY-MM-DD, for example 2026-12-05.");
        }
    }

    private static void sizeForOptions(JComboBox<?> combo) {
        // Swing measures all option labels for its natural width. Leave room for the popup scrollbar too.
        Dimension size = combo.getPreferredSize();
        int scrollbarWidth = new JScrollBar(JScrollBar.VERTICAL).getPreferredSize().width;
        Dimension fullSize = new Dimension(size.width + scrollbarWidth + 8, Math.max(size.height, 34));
        combo.setPreferredSize(fullSize);
        combo.setMinimumSize(fullSize);
    }

    private static JPanel filterRow() {
        JPanel row = new JPanel(new GridBagLayout());
        row.setOpaque(false);
        return row;
    }

    private static GridBagConstraints rowPosition(int column, int row) {
        GridBagConstraints position = new GridBagConstraints();
        position.gridx = column;
        position.gridy = row;
        position.anchor = GridBagConstraints.WEST;
        if (row > 0) position.insets = new Insets(6, 0, 0, 0);
        return position;
    }

    private static void addControl(JPanel panel, String title, JComponent control, int column) {
        GridBagConstraints position = new GridBagConstraints();
        position.gridx = column;
        position.gridy = 0;
        position.anchor = GridBagConstraints.LINE_START;
        position.insets = new Insets(0, 3, 2, 3);
        JLabel label = Ui.label(title, 12, Font.BOLD, Ui.MUTED);
        label.setLabelFor(control);
        panel.add(label, position);
        position.gridy = 1;
        position.fill = GridBagConstraints.BOTH;
        position.insets = new Insets(0, 3, 0, 3);
        panel.add(control, position);
    }

    private static void addButton(JPanel panel, JButton button, int column) {
        GridBagConstraints position = new GridBagConstraints();
        position.gridx = column;
        position.gridy = 1;
        position.anchor = GridBagConstraints.SOUTH;
        position.insets = new Insets(0, 3, 0, 1);
        panel.add(button, position);
    }
}
