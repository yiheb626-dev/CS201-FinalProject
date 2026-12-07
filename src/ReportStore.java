import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;

/**
 * Persists each report and photo together in a UUID-named file.
 * The header contains a format marker and metadata, followed by the JPEG bytes.
 */
final class ReportStore { // Final means cannot inherit.
    private static final int FORMAT = 0x444B5501; // DKU followed by the format version.
    private static final UUID DEMO_ID = UUID.fromString("81456755-30e2-4efa-bcb9-55537500ee82"); // The fixed ID of the packaged example.
    private static final String DEMO_DISABLED = ".demo-disabled";
    private final Path folder; // The directory where report files are stored.

    // Return the readable reports and the unreadable count together.
    record Loaded(List<FoundItem> reports, int unreadableCount) {}

    // Constructor.
    ReportStore(Path folder) throws IOException {
        this.folder = Files.createDirectories(folder); // Create a new directory. Does nothing if already exists.
    }

    /** Seeds an empty release data directory with the single packaged example.
     * @param demo a packaged .report stream.*/
    void installDemo(InputStream demo) throws IOException {
        if (Files.exists(folder.resolve(DEMO_DISABLED))) return;
        try (var files = Files.newDirectoryStream(folder, "*.report")) {
            if (files.iterator().hasNext()) return; // Skip if the record already exists.
        }
        Path temporary = Files.createTempFile(folder, "demo-", ".tmp");
        try {
            Files.copy(demo, temporary, StandardCopyOption.REPLACE_EXISTING); // Copy the data in demo to temporary.
            Files.move(temporary, pathFor(DEMO_ID), StandardCopyOption.ATOMIC_MOVE); // Move temporary to the final directory.
        } finally {
            Files.deleteIfExists(temporary); // Delete the temporary file.
        }
    }

    /** Reads report headers for indexing. An unreadable report is left on disk and counted. */
    Loaded load() throws IOException {
        List<FoundItem> reports = new ArrayList<>(); // Create a new ArrayList which will store the read reports.
        int unreadable = 0; // Start with zero unreadable reports.
        try (var files = Files.newDirectoryStream(folder, "*.report")) { // Select only .report files.
            for (Path file : files) {
                // Close each file before moving on to the next one.
                try (DataInputStream stream = open(file)) {
                    reports.add(readMetadata(stream, file)); // Read the report details without decoding the photo.
                } catch (IOException | IllegalArgumentException | java.time.DateTimeException error) {
                    unreadable++; // Count the failed read and continue with the next file.
                }
            }
        }
        // The caller can use the list to build the search index.
        return new Loaded(reports, unreadable);
    }

    /** Saves the report details and the JPEG photo in one .report file.
     * @param item the details to save
     * @param photo the image to encode as JPEG
     */
    void save(FoundItem item, BufferedImage photo) throws IOException {
        FoundItem.validateEmailForNewReport(item.email()); // Check the email before creating the temporary file.
        // A completed file is moved into place on the same filesystem. Incomplete writes use
        // another extension and are ignored when the app reloads the report index.
        Path temporary = Files.createTempFile(folder, "pending-", ".tmp"); // Write to a temporary path first.
        try {
            // The buffer batches writes. The data stream lets us write integers and strings.
            try (var stream = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                stream.writeInt(FORMAT); // Start with the file format marker and version.
                stream.writeUTF(item.type().name()); // Save the enum name so valueOf() can read it back.
                stream.writeUTF(item.foundAt().toString()); // Save the time as text so LocalDateTime.parse() can read it back.
                stream.writeInt(item.areaId()); // Save the area ID as an integer.
                // The reader must read the following text fields in the same order.
                stream.writeUTF(item.name());
                stream.writeUTF(item.description());
                stream.writeUTF(item.phone());
                stream.writeUTF(item.email());
                // Put the JPEG directly after the last text field.
                if (!ImageIO.write(photo, "jpg", stream)) throw new IOException("JPEG writer unavailable.");
            }
            // The output stream has closed. Move the complete file to its final name.
            Files.move(temporary, pathFor(item.id()), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary); // Remove the temporary file if it is still there.
        }
    }

    /** Deletes the report and its embedded JPEG in one filesystem operation. */
    void delete(UUID id) throws IOException {
        // Persist this before removing a report so an intentionally empty folder stays empty.
        Files.write(folder.resolve(DEMO_DISABLED), new byte[0], StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        Files.deleteIfExists(pathFor(id));
    }

    /** Reads the saved image on demand after the user opens the report details. */
    BufferedImage readPhoto(FoundItem item) throws IOException {
        // Use the record ID to find the file that contains the photo.
        Path file = pathFor(item.id());
        try (DataInputStream stream = open(file)) {
            readMetadata(stream, file); // Read through the header and stop at the first JPEG byte.
            BufferedImage photo = ImageIO.read(stream); // Decode the saved photo from the rest of the file.
            // Report a read failure if ImageIO cannot recognize the image data.
            if (photo == null) throw new IOException("The item photo could not be read.");
            return photo;
        }
    }

    // Build the path using the record ID as the file name.
    private Path pathFor(UUID id) { return folder.resolve(id + ".report"); }

    // Open a report for reading. The caller closes the returned stream.
    private static DataInputStream open(Path file) throws IOException {
        InputStream input = Files.newInputStream(file); // Open the file as a stream of bytes.
        return new DataInputStream(new BufferedInputStream(input)); // The buffered stream supports mark() and reset().
    }

    /** Reads the report details and leaves the stream at the start of the JPEG.
     * @param stream an open stream positioned at the start of the report
     * @param file the path used to recover the report ID
     * @return the report details
     */
    private static FoundItem readMetadata(DataInputStream stream, Path file) throws IOException {
        if (stream.readInt() != FORMAT) throw new IOException("Unknown report file format."); // Check the format before reading the fields.
        String fileName = file.getFileName().toString();
        // Remove the .report suffix and convert the rest of the file name to a UUID.
        UUID id = UUID.fromString(fileName.substring(0, fileName.length() - ".report".length()));
        // Keep the read order in sync with save() when changing the file format.
        FoundItem item = new FoundItem(id, ItemType.valueOf(stream.readUTF()), LocalDateTime.parse(stream.readUTF()),
                stream.readInt(), stream.readUTF(), stream.readUTF(), stream.readUTF(), stream.readUTF()); // Finish reading the fields in the save() order.
        // Detect a missing photo at startup without decoding every report image.
        stream.mark(2); // Remember the current position before reading two bytes.
        // The two JPEG start bytes are FF and D8.
        if (stream.read() != 0xFF || stream.read() != 0xD8) throw new EOFException("Missing JPEG photo.");
        stream.reset(); // Return to the first JPEG byte so ImageIO can read it.
        return item;
    }
}
