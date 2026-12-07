import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;

/** Coordinates the map, search results, report details and the active entry form. */
final class LostAndFoundWindow extends JFrame {
    private static final int SIDEBAR_WIDTH = 330;

    private final ReportStore store;
    private final ReportIndex index = new ReportIndex();
    private final CampusMap map;
    private final SearchBar search;
    private final JPanel workspace = new JPanel(new BorderLayout());
    private final JPanel sidebar = new JPanel(new BorderLayout(0, 12));
    private final JPanel sidebarHeader = new JPanel(new BorderLayout(5, 0));
    private final JLabel status = Ui.label("Select a numbered area to browse reports", 14, Font.PLAIN, Ui.HEADER_TEXT);
    private final JLabel savedCount = Ui.label("", 13, Font.BOLD, Ui.HEADER_TEXT);
    private final JButton close = Ui.button("Close", false);
    private final JComponent resultHeading = Ui.label("Search results", 23, Font.BOLD, Ui.INK);
    private final int unreadableCount;
    private int reportCount;
    private ReportForm form;
    private JComponent sidebarTitle;
    private JComponent sidebarContent;
    private List<FoundItem> results = List.of();
    private boolean reportWriteInProgress;

    LostAndFoundWindow(ReportStore store) throws IOException {
        super("DKU Lost & Found");
        this.store = store;
        ReportStore.Loaded loaded = store.load();
        loaded.reports().forEach(index::add);
        reportCount = loaded.reports().size();
        unreadableCount = loaded.unreadableCount();

        search = new SearchBar(this::runSearch, this::clearSearchResults, this::startReport);
        map = new CampusMap(search, this::mapClicked);
        workspace.setBackground(Ui.SURFACE);
        sidebar.setBackground(Color.WHITE);
        sidebar.setPreferredSize(new Dimension(SIDEBAR_WIDTH, 1));
        sidebar.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, Ui.LINE),
                BorderFactory.createEmptyBorder(15, 15, 15, 15)));
        sidebar.setVisible(false);
        sidebarHeader.setOpaque(false);
        sidebarHeader.add(close, BorderLayout.EAST);
        sidebar.add(sidebarHeader, BorderLayout.NORTH);
        close.addActionListener(ignored -> dismissSidebar());

        setLayout(new BorderLayout());
        add(header(), BorderLayout.NORTH);
        workspace.add(map, BorderLayout.CENTER);
        workspace.add(sidebar, BorderLayout.EAST);
        add(workspace, BorderLayout.CENTER);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                if (!reportWriteInProgress) dispose();
            }
        });
        setMinimumSize(new Dimension(1030, 580));
        Dimension desktop = Toolkit.getDefaultToolkit().getScreenSize();
        setSize(Math.min(1320, desktop.width - 24), Math.min(800, desktop.height - 64));
        setLocationRelativeTo(null);
        updateCount();
    }

    @Override protected JRootPane createRootPane() {
        return new CampusWindowRoot();
    }

    private JComponent header() {
        JPanel header = new JPanel(new BorderLayout(22, 0));
        header.setBackground(Ui.BLUE);
        header.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 3, 0, Ui.GREEN),
                BorderFactory.createEmptyBorder(13, 20, 13, 20)));
        JPanel identity = Ui.row(0);
        identity.add(Ui.label("DKU", 21, Font.BOLD, Color.WHITE));
        identity.add(Box.createHorizontalStrut(10));
        identity.add(Ui.label("Lost & Found", 21, Font.BOLD, Color.WHITE));
        header.add(identity, BorderLayout.WEST);
        header.add(status, BorderLayout.CENTER);
        header.add(savedCount, BorderLayout.EAST);
        return header;
    }

    private void mapClicked(CampusArea area) {
        if (reportWriteInProgress) return;
        if (form != null) {
            // A map click edits the draft location while the report form is open.
            form.setArea(area);
        } else {
            // A direct map click shows all reports in that area. The search bar can refine them.
            search.showArea(area);
            runSearch();
        }
    }

    private void runSearch() {
        if (reportWriteInProgress) return;
        try {
            ReportIndex.Filter filter = search.filter();
            results = index.search(filter);
            CampusArea area = search.selectedArea();
            map.setSelection(area);
            status.setText(area == null ? "Browse found items across campus" : "Area " + area.id() + "  ·  " + area.name());
            showResults();
        } catch (IllegalArgumentException error) {
            JOptionPane.showMessageDialog(this, error.getMessage(), "Search dates", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void clearSearchResults() {
        if (reportWriteInProgress) return;
        search.clear();
        results = List.of();
        dismissSidebar();
    }

    private void showResults() {
        String count = results.size() == 1 ? "1 matching report" : results.size() + " matching reports";
        JPanel content = Ui.column();
        JLabel summary = Ui.label(count, 14, Font.PLAIN, Ui.MUTED);
        summary.setAlignmentX(LEFT_ALIGNMENT);
        content.add(summary);
        content.add(Box.createVerticalStrut(10));
        if (results.isEmpty()) {
            JTextArea message = Ui.multiline(reportCount == 0
                    ? "No items have been reported yet. Use + to add a found item."
                    : "No items match these filters. Try another type, date range, or area.", 3);
            message.setOpaque(false);
            message.setEditable(false);
            message.setFocusable(false);
            message.setBorder(null);
            message.setAlignmentX(LEFT_ALIGNMENT);
            content.add(message);
        }
        for (FoundItem item : results) {
            JButton card = itemCard(item);
            card.addActionListener(ignored -> showItem(item));
            content.add(card);
            content.add(Box.createVerticalStrut(6));
        }
        showSidebar(resultHeading, ReportForm.scroll(content));
    }

    private JButton itemCard(FoundItem item) {
        JButton card = Ui.button("", false);
        card.setLayout(new BorderLayout(0, 4));
        card.setAlignmentX(LEFT_ALIGNMENT);
        card.getAccessibleContext().setAccessibleName("View report for " + item.name());
        JPanel meta = Ui.column();
        JLabel name = Ui.label(item.name(), 16, Font.BOLD, Ui.INK);
        name.setToolTipText(item.name().replace("<", "‹"));
        meta.add(Ui.label(item.type() + "  ·  " + ReportForm.WHEN.format(item.foundAt()), 13, Font.PLAIN, Ui.MUTED));
        meta.add(Ui.label(CampusArea.byId(item.areaId()).toString(), 13, Font.PLAIN, Ui.MUTED));
        card.add(name, BorderLayout.NORTH);
        card.add(meta, BorderLayout.CENTER);
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, card.getPreferredSize().height));
        return card;
    }

    private void showItem(FoundItem item) {
        JPanel detail = Ui.column();
        JButton delete = Ui.destructiveButton("Delete report");
        delete.setAlignmentX(LEFT_ALIGNMENT);
        delete.addActionListener(ignored -> deleteReport(item, delete));
        detail.add(delete);
        detail.add(Box.createVerticalStrut(10));

        JButton photo = Ui.button("Loading photo…", false);
        photo.setEnabled(false);
        photo.setHorizontalTextPosition(SwingConstants.CENTER);
        photo.setVerticalTextPosition(SwingConstants.BOTTOM);
        photo.setIconTextGap(7);
        photo.setAlignmentX(LEFT_ALIGNMENT);
        detail.add(photo);
        detail.add(Box.createVerticalStrut(12));
        addDetail(detail, "Item", item.name());
        addDetail(detail, "Type", item.type().toString());
        addDetail(detail, "Found at", ReportForm.WHEN.format(item.foundAt()) + "  ·  campus time");
        addDetail(detail, "Location", CampusArea.byId(item.areaId()).toString());
        if (!item.description().isEmpty()) addDetail(detail, "Description", item.description());
        if (!item.phone().isEmpty()) addDetail(detail, "Finder’s phone", item.phone());
        if (!item.email().isEmpty()) addDetail(detail, "Finder’s email", item.email());

        JButton back = Ui.button("Back to results", false);
        back.addActionListener(ignored -> {
            if (reportWriteInProgress) return;
            map.setSelection(search.selectedArea());
            showResults();
        });
        map.setSelection(CampusArea.byId(item.areaId()));
        showSidebar(back, ReportForm.scroll(detail));

        new SwingWorker<BufferedImage, Void>() {
            @Override protected BufferedImage doInBackground() throws Exception {
                return store.readPhoto(item);
            }

            @Override protected void done() {
                try {
                    // The thumbnail is small, but the viewer uses the entire saved image.
                    BufferedImage image = get();
                    photo.setIcon(new ImageIcon(PhotoFiles.fit(image, 240, 185)));
                    photo.setText("View photo");
                    photo.addActionListener(ignored -> {
                        if (!reportWriteInProgress) {
                            new PhotoViewer(LostAndFoundWindow.this, item.name(), image).setVisible(true);
                        }
                    });
                    photo.setEnabled(true);
                } catch (ExecutionException error) {
                    photo.setText("Photo could not be loaded");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    photo.setText("Photo loading interrupted");
                }
            }
        }.execute();
    }

    private void deleteReport(FoundItem item, JButton button) {
        if (reportWriteInProgress) return;
        String[] choices = {"Delete", "Cancel"};
        int choice = JOptionPane.showOptionDialog(this,
                "Permanently delete this report and its saved photo?", "Delete report",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, choices, choices[1]);
        if (choice != 0) return;

        String previousStatus = status.getText();
        status.setText("Deleting report…");
        setReportWriteInProgress(true);
        button.setEnabled(false);
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws IOException {
                store.delete(item.id());
                return null;
            }

            @Override protected void done() {
                setReportWriteInProgress(false);
                button.setEnabled(true);
                try {
                    get();
                    // Publish the removal only after disk I/O succeeds. Preserve the last result list.
                    index.remove(item);
                    reportCount--;
                    updateCount();
                    results = results.stream().filter(result -> !result.id().equals(item.id())).toList();
                    map.setSelection(search.selectedArea());
                    showResults();
                    status.setText("Report deleted");
                } catch (ExecutionException error) {
                    deleteFailed(previousStatus, "Could not delete the report. " + error.getCause().getMessage());
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    deleteFailed(previousStatus, "The deletion was interrupted.");
                }
            }
        }.execute();
    }

    private void deleteFailed(String previousStatus, String message) {
        status.setText(previousStatus);
        JOptionPane.showMessageDialog(this, message, "Delete report", JOptionPane.ERROR_MESSAGE);
    }

    private static void addDetail(JPanel panel, String title, String value) {
        JLabel label = Ui.label(title, 13, Font.BOLD, Ui.MUTED);
        JTextArea body = Ui.multiline(value, 0);
        body.setOpaque(false);
        body.setEditable(false);
        body.setBorder(BorderFactory.createEmptyBorder(2, 0, 10, 2));
        label.setLabelFor(body);
        label.setAlignmentX(LEFT_ALIGNMENT);
        body.setAlignmentX(LEFT_ALIGNMENT);
        // Let wrapped notes measure at the actual sidebar width.
        body.setSize(277, Short.MAX_VALUE);
        body.setMaximumSize(new Dimension(Integer.MAX_VALUE, body.getPreferredSize().height));
        panel.add(label);
        panel.add(body);
    }

    private void startReport() {
        if (reportWriteInProgress) return;
        // Reuse the current search area as a starting location, which the user can still change.
        CampusArea area = search.selectedArea();
        form = new ReportForm(area, map::setSelection, this::save);
        map.setSelection(area);
        map.setReportMode(true);
        status.setText("Report an item you found");
        showSidebar(Ui.label("Report a found item", 22, Font.BOLD, Ui.INK), form);
        SwingUtilities.invokeLater(form::focusItemName);
    }

    private void save(ReportForm.Draft draft) {
        // Freeze the draft while disk I/O runs. A failed save leaves the form available to retry.
        setReportWriteInProgress(true);
        form.setSaving(true);
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                store.save(draft.item(), draft.photo());
                return null;
            }

            @Override protected void done() {
                setReportWriteInProgress(false);
                try {
                    get();
                    // Publish the report to in-memory search only after it is on disk.
                    index.add(draft.item());
                    reportCount++;
                    updateCount();
                    leaveForm();
                    search.showArea(CampusArea.byId(draft.item().areaId()));
                    runSearch();
                    status.setText("Report saved  ·  " + CampusArea.byId(draft.item().areaId()).name());
                } catch (ExecutionException error) {
                    form.setSaving(false);
                    form.feedback("Could not save the report. " + error.getCause().getMessage());
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    form.setSaving(false);
                    form.feedback("The save was interrupted.");
                }
            }
        }.execute();
    }

    private void dismissSidebar() {
        if (reportWriteInProgress) return;
        leaveForm();
        sidebar.setVisible(false);
        sidebar.setSize(0, 0);
        map.setSelection(search.selectedArea());
        status.setText("Select a numbered area to browse reports");
        refreshWorkspace();
    }

    private void setReportWriteInProgress(boolean inProgress) {
        reportWriteInProgress = inProgress;
        close.setEnabled(!inProgress);
    }

    private void leaveForm() {
        form = null;
        map.setReportMode(false);
    }

    private void showSidebar(JComponent title, JComponent content) {
        if (sidebarTitle != null) sidebarHeader.remove(sidebarTitle);
        if (sidebarContent != null) sidebar.remove(sidebarContent);
        sidebarTitle = title;
        sidebarContent = content;
        sidebarHeader.add(title, BorderLayout.WEST);
        sidebar.add(content, BorderLayout.CENTER);
        sidebar.setVisible(true);
        refreshWorkspace();
    }

    private void refreshWorkspace() {
        // The sidebar and map share space. Finish layout in this event before either
        // can repaint or receive focus using bounds left over from the previous view.
        validate();
        workspace.repaint();
    }

    private void updateCount() {
        String text = reportCount == 1 ? "1 saved report" : reportCount + " saved reports";
        savedCount.setText(unreadableCount == 0 ? text : text + "  ·  " + unreadableCount + " unreadable");
        if (unreadableCount > 0) {
            savedCount.setToolTipText("Some report files could not be read. The files are still on disk.");
        }
    }
}
