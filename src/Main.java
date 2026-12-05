import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.nio.file.Path;

/** Starts the Swing application and resolves the location of its local report store. */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        // Create Swing components on the event dispatch thread (EDT).
        SwingUtilities.invokeLater(() -> {
            Ui.installDefaults();
            // Keep reports outside the project so a rebuild cannot remove user data.
            Path defaultFolder = Path.of(System.getProperty("user.home"), "DKU Lost and Found");
            // A separate directory lets a demo or test run with its own reports.
            Path dataFolder = Path.of(System.getProperty("dku.data.dir", defaultFolder.toString()));
            try {
                new LostAndFoundWindow(new ReportStore(dataFolder)).setVisible(true);
            } catch (Exception error) {
                JOptionPane.showMessageDialog(null, error.getMessage(), "Could not start Lost & Found",
                        JOptionPane.ERROR_MESSAGE);
            }
        });
    }
}
