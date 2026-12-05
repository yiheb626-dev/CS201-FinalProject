import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.io.InputStream;
import java.nio.file.Path;

/** Starts the Swing application and resolves the location of its local report store. */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        // Create Swing components on the event dispatch thread (EDT).
        SwingUtilities.invokeLater(() -> {
            Ui.installDefaults();
            try (InputStream demo = Main.class.getResourceAsStream("/demo/la-tiao.report")) {
                // The coursework JAR has its own data directory so it opens with the sample
                // report even on a machine that already has ordinary app data.
                String folderName = demo == null ? "DKU Lost and Found" : "DKU Lost and Found Demo";
                Path defaultFolder = Path.of(System.getProperty("user.home"), folderName);
                Path dataFolder = Path.of(System.getProperty("dku.data.dir", defaultFolder.toString()));
                ReportStore store = new ReportStore(dataFolder);
                if (demo != null) store.installDemo(demo);
                new LostAndFoundWindow(store).setVisible(true);
            } catch (Exception error) {
                JOptionPane.showMessageDialog(null, error.getMessage(), "Could not start Lost & Found",
                        JOptionPane.ERROR_MESSAGE);
            }
        });
    }
}
