import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Standalone regression checks. Pass a fresh scratch directory and the demo report path. */
public final class ReportDeletionTest {
    public static void main(String[] args) throws IOException {
        Path folder = Path.of(args[0]);
        Path demoFile = Path.of(args[1]);
        ReportStore store = new ReportStore(folder);
        seed(store, demoFile);
        FoundItem demo = store.load().reports().get(0);

        LocalDate day = demo.foundAt().toLocalDate();
        FoundItem sameBucket = new FoundItem(UUID.randomUUID(), demo.type(), day.atTime(12, 0), demo.areaId(),
                "Another report", "", "1234567", "");
        ItemType otherType = demo.type() == ItemType.KEYS ? ItemType.BOOKS : ItemType.KEYS;
        FoundItem unrelated = new FoundItem(UUID.randomUUID(), otherType, day.plusDays(1).atTime(12, 0),
                demo.areaId() == 1 ? 2 : 1, "Unrelated report", "", "1234567", "");
        BufferedImage photo = new BufferedImage(16, 12, BufferedImage.TYPE_INT_RGB);
        store.save(sameBucket, photo);
        store.save(unrelated, photo);

        ReportIndex index = new ReportIndex();
        store.load().reports().forEach(index::add);
        ReportIndex.Filter all = new ReportIndex.Filter(null, null, null, null);
        ReportIndex.Filter type = new ReportIndex.Filter(demo.type(), null, null, null);
        ReportIndex.Filter area = new ReportIndex.Filter(null, demo.areaId(), null, null);
        ReportIndex.Filter date = new ReportIndex.Filter(null, null, day, day);
        ReportIndex.Filter combined = new ReportIndex.Filter(demo.type(), demo.areaId(), day, day);
        check(index.search(all).size() == 3, "Setup should load three reports");

        store.delete(demo.id());
        index.remove(demo);
        store.delete(demo.id());
        index.remove(demo);
        check(index.search(all).equals(List.of(unrelated, sameBucket)), "Only the chosen report should be removed");
        for (ReportIndex.Filter filter : List.of(type, area, date, combined)) {
            check(index.search(filter).equals(List.of(sameBucket)), "A shared bucket lost its remaining report");
        }
        check(Files.notExists(folder.resolve(demo.id() + ".report")), "Report and embedded photo should be gone");
        check(store.readPhoto(sameBucket).getWidth() == 16, "The remaining report photo should still be readable");

        store.delete(sameBucket.id());
        index.remove(sameBucket);
        for (ReportIndex.Filter filter : List.of(type, area, date, combined)) {
            check(index.search(filter).isEmpty(), "A filter still returned a deleted report");
        }
        check(new ReportStore(folder).load().reports().equals(List.of(unrelated)), "Removal did not survive reload");

        store.delete(unrelated.id());
        index.remove(unrelated);
        ReportStore reopened = new ReportStore(folder);
        seed(reopened, demoFile);
        check(reopened.load().reports().isEmpty(), "The app restored the demo after deletion");

        // A nonempty directory at the target path makes the delete fail on every supported OS.
        Path blocked = Files.createDirectory(folder.resolve(unrelated.id() + ".report"));
        Path child = Files.createFile(blocked.resolve("child"));
        try {
            reopened.delete(unrelated.id());
            throw new AssertionError("Deleting a blocked path should fail");
        } catch (DirectoryNotEmptyException expected) {
            check(Files.exists(child), "A failed delete changed the blocked target");
        }
        System.out.println("Report deletion tests passed.");
    }

    private static void seed(ReportStore store, Path demoFile) throws IOException {
        try (InputStream input = Files.newInputStream(demoFile)) {
            store.installDemo(input);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
