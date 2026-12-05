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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;

/**
 * Persists each report and photo together in a UUID-named file.
 * The header contains a format marker and metadata, followed by the JPEG bytes.
 */
final class ReportStore {
    private static final int FORMAT = 0x444B5501; // DKU followed by the format version.
    private static final UUID DEMO_ID = UUID.fromString("81456755-30e2-4efa-bcb9-55537500ee82");
    private final Path folder;

    record Loaded(List<FoundItem> reports, int unreadableCount) {}

    ReportStore(Path folder) throws IOException {
        this.folder = Files.createDirectories(folder);
    }

    /** Seeds an empty release data directory with the single packaged example. */
    void installDemo(InputStream demo) throws IOException {
        try (var files = Files.newDirectoryStream(folder, "*.report")) {
            if (files.iterator().hasNext()) return;
        }
        Path temporary = Files.createTempFile(folder, "demo-", ".tmp");
        try {
            Files.copy(demo, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, pathFor(DEMO_ID), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Reads report headers for indexing. An unreadable report is left on disk and counted. */
    Loaded load() throws IOException {
        List<FoundItem> reports = new ArrayList<>();
        int unreadable = 0;
        try (var files = Files.newDirectoryStream(folder, "*.report")) {
            for (Path file : files) {
                try (DataInputStream stream = open(file)) {
                    reports.add(readMetadata(stream, file));
                } catch (IOException | IllegalArgumentException | java.time.DateTimeException error) {
                    unreadable++;
                }
            }
        }
        return new Loaded(reports, unreadable);
    }

    void save(FoundItem item, BufferedImage photo) throws IOException {
        FoundItem.validateEmailForNewReport(item.email());
        // A completed file is moved into place on the same filesystem. Incomplete writes use
        // another extension and are ignored when the app reloads the report index.
        Path temporary = Files.createTempFile(folder, "pending-", ".tmp");
        try {
            try (var stream = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                stream.writeInt(FORMAT);
                stream.writeUTF(item.type().name());
                stream.writeUTF(item.foundAt().toString());
                stream.writeInt(item.areaId());
                stream.writeUTF(item.name());
                stream.writeUTF(item.description());
                stream.writeUTF(item.phone());
                stream.writeUTF(item.email());
                if (!ImageIO.write(photo, "jpg", stream)) throw new IOException("JPEG writer unavailable.");
            }
            Files.move(temporary, pathFor(item.id()), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Reads the saved image on demand after the user opens the report details. */
    BufferedImage readPhoto(FoundItem item) throws IOException {
        Path file = pathFor(item.id());
        try (DataInputStream stream = open(file)) {
            readMetadata(stream, file);
            BufferedImage photo = ImageIO.read(stream);
            if (photo == null) throw new IOException("The item photo could not be read.");
            return photo;
        }
    }

    private Path pathFor(UUID id) { return folder.resolve(id + ".report"); }

    private static DataInputStream open(Path file) throws IOException {
        InputStream input = Files.newInputStream(file);
        return new DataInputStream(new BufferedInputStream(input));
    }

    private static FoundItem readMetadata(DataInputStream stream, Path file) throws IOException {
        if (stream.readInt() != FORMAT) throw new IOException("Unknown report file format.");
        String fileName = file.getFileName().toString();
        UUID id = UUID.fromString(fileName.substring(0, fileName.length() - ".report".length()));
        // Keep the read order in sync with save() when changing the file format.
        FoundItem item = new FoundItem(id, ItemType.valueOf(stream.readUTF()), LocalDateTime.parse(stream.readUTF()),
                stream.readInt(), stream.readUTF(), stream.readUTF(), stream.readUTF(), stream.readUTF());
        // Detect a missing photo at startup without decoding every report image.
        stream.mark(2);
        if (stream.read() != 0xFF || stream.read() != 0xD8) throw new EOFException("Missing JPEG photo.");
        stream.reset();
        return item;
    }
}
