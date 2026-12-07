import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * In-memory indexes rebuilt at startup and updated after successful saves and deletions.
 * Index buckets share references to the same immutable objects.
 */
final class ReportIndex {
    /** A null field means no restriction. The two date bounds are inclusive campus dates. */
    record Filter(ItemType type, Integer areaId, LocalDate from, LocalDate through) {
        Filter {
            if (from != null && through != null && from.isAfter(through)) {
                throw new IllegalArgumentException("The start date must be on or before the end date.");
            }
        }
    }

    // Break ties by ID so reports with the same timestamp keep a predictable order.
    private static final Comparator<FoundItem> NEWEST_FIRST = Comparator.comparing(FoundItem::foundAt)
            .reversed().thenComparing(FoundItem::id);

    // EnumMap indexes a fixed set of types. HashMap serves exact area lookups.
    private final Map<ItemType, List<FoundItem>> byType = new EnumMap<>(ItemType.class);
    private final Map<Integer, List<FoundItem>> byArea = new HashMap<>();
    // TreeMap can visit only the dates between the two inclusive bounds.
    private final NavigableMap<LocalDate, List<FoundItem>> byDate = new TreeMap<>();
    private final List<FoundItem> all = new ArrayList<>();

    void add(FoundItem item) {
        all.add(item);
        byType.computeIfAbsent(item.type(), key -> new ArrayList<>()).add(item);
        byArea.computeIfAbsent(item.areaId(), key -> new ArrayList<>()).add(item);
        byDate.computeIfAbsent(item.foundAt().toLocalDate(), key -> new ArrayList<>()).add(item);
    }

    void remove(FoundItem item) {
        if (!all.remove(item)) return;
        removeFrom(byType, item.type(), item);
        removeFrom(byArea, item.areaId(), item);
        removeFrom(byDate, item.foundAt().toLocalDate(), item);
    }

    private static <K> void removeFrom(Map<K, List<FoundItem>> index, K key, FoundItem item) {
        index.computeIfPresent(key, (ignored, bucket) -> {
            bucket.remove(item);
            // Drop empty buckets so date-range searches can skip days with no reports.
            return bucket.isEmpty() ? null : bucket;
        });
    }

    /**
     * Choose the smallest candidate set among the active indexes before testing all filters.
     * The date index exposes a bounded TreeMap view so the search can skip unrelated days.
     */
    List<FoundItem> search(Filter filter) {
        List<FoundItem> candidates = all;
        if (filter.type() != null) candidates = byType.getOrDefault(filter.type(), List.of());
        if (filter.areaId() != null) {
            List<FoundItem> area = byArea.getOrDefault(filter.areaId(), List.of());
            if (area.size() < candidates.size()) candidates = area;
        }
        if (filter.from() != null || filter.through() != null) {
            NavigableMap<LocalDate, List<FoundItem>> dates = byDate;
            if (filter.from() != null) dates = dates.tailMap(filter.from(), true);
            if (filter.through() != null) dates = dates.headMap(filter.through(), true);
            Collection<List<FoundItem>> days = dates.values();
            // Stop counting as soon as a type or area bucket is cheaper to scan.
            long count = 0;
            for (List<FoundItem> day : days) {
                count += day.size();
                if (count >= candidates.size()) break;
            }
            if (count < candidates.size()) {
                // Only materialize the date candidates when that reduces the work.
                candidates = new ArrayList<>((int) count);
                for (List<FoundItem> day : days) candidates.addAll(day);
            }
        }
        // Each index supplies candidates. All active filters still apply to that subset.
        return candidates.stream().filter(item -> matches(item, filter)).sorted(NEWEST_FIRST).toList();
    }

    private boolean matches(FoundItem item, Filter filter) {
        LocalDate day = item.foundAt().toLocalDate();
        return (filter.type() == null || item.type() == filter.type())
                && (filter.areaId() == null || item.areaId() == filter.areaId())
                && (filter.from() == null || !day.isBefore(filter.from()))
                && (filter.through() == null || !day.isAfter(filter.through()));
    }
}
