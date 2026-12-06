/**
 * 文件职责：失物记录的“内存搜索引擎”——启动时从数据重建索引，保存新记录后同步更新，
 *          search() 先挑出最小候选集，再做精确复核与排序。
 * 展示对应：PPT 第 4 页（本组核心得分点）：三套索引 + 最小候选集 + 日期范围视图 + 提前停止计数。
 * 核心概念：record Filter、EnumMap / HashMap / TreeMap / NavigableMap、Comparator 链、
 *           Lambda 与 Stream pipeline（filter → sorted → toList）、共享不可变引用。
 * 【术语】Stream pipeline：`stream().filter(...).sorted(...).toList()` 是一条“流水线”：
 *         数据依次流过过滤、排序、收集三个操作；中间操作是惰性的，只有 toList() 才真正执行。
 */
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
 * In-memory indexes rebuilt from report metadata at startup and updated after successful saves.
 * Index buckets share references to the same immutable objects.
 */
/**
 * 【角色】纯内存的数据索引层：不依赖数据库，四类容器共存的是同一批 FoundItem 对象引用。
 * 【关键设计决策】
 *   1. byType / byArea / byDate / all 指向同一批不可变 FoundItem，不复制对象：
 *      新增一条记录只在 4 个容器各加一个引用，内存开销小，也不会出现“索引和数据不一致”。
 *   2. 索引字段正好对应 Filter 的三个可选项：有类型查 EnumMap、有区域查 HashMap、有日期查 TreeMap。
 *   3. 索引只提供“候选集”，最终答案仍由 matches() 复核全部条件——索引是加速器，不是唯一真相。
 * 【数据结构】为什么偏偏是这三套索引：
 *   - EnumMap<ItemType,List>：键只有 10 个固定枚举，内部用 ordinal() 当数组下标，O(1) 直达、无哈希计算开销。
 *   - HashMap<Integer,List>：区域 ID 是动态整数，精确等值查找平均 O(1)；不需要排序能力，所以不用 TreeMap。
 *   - TreeMap<LocalDate,List>：唯一支持按 key 范围取视图（tailMap/headMap）的结构，O(log n) 定位边界；
 *     换成 HashMap 就只能把每一天都扫一遍。
 *   - ArrayList all：无筛选时的默认候选集，顺序追加 O(1)。
 */
final class ReportIndex {
    /**
     * 【角色】搜索条件的不可变载体：4 个字段对应类型、区域 ID、起始日期、结束日期。
     * 【关键设计决策】
     *   - null 表示“不限制这一维”，4 个字段能组合出 16 种查询，不必写 16 个重载方法。
     *   - 紧凑构造器统一校验日期顺序，任何创建路径（UI / 测试）都保证 from 不晚于 through。
     * 【术语】record 不可变性：字段私有 final、没有 setter，创建后不能改；所以 Filter 可以安全地在 UI 层
     *         构造、传到索引层使用，不必担心中途被改坏。
     * 【展示讲法】台上可以这样说：“Filter 就是一张四格条件单，空格写 null 代表不限。”
     * 【可能提问】Q: 为什么区域用 Integer 而不是 int？A: 包装类型才能用 null 表示“不限”。
     */
    /** A null field means no restriction. The two date bounds are inclusive campus dates. */
    record Filter(ItemType type, Integer areaId, LocalDate from, LocalDate through) {
        Filter {
            // 紧凑构造器里的守卫：起始日晚于结束日直接抛异常，把错误挡在真正查询之前。
            if (from != null && through != null && from.isAfter(through)) {
                throw new IllegalArgumentException("The start date must be on or before the end date.");
            }
        }
    }

    // Break ties by ID so reports with the same timestamp keep a predictable order.
    /**
     * 【作用】定义结果排序规则：先按发现时间倒序（最新在前），时间相同再按 id 升序。
     * 【为什么】两条记录精确到纳秒的时间完全相同的概率虽小但存在；加 id 作为 tie-breaker 后顺序稳定，
     *          刷新或翻页时同一条记录不会忽上忽下。
     * 【术语】Comparator 链：`comparing(...).reversed().thenComparing(...)` 是“先比主关键字，相等再比次关键字”。
     *          注意 reversed() 只作用于前面的 comparing，thenComparing 追加的 id 仍是升序。
     * 【展示讲法】台上可以这样说：“排序分两段：先看谁最近捡到；同一秒捡到就按 ID 排，保证每次结果一样。”
     * 【可能提问】Q: 为什么 reversed 之后 id 还是升序？A: reversed() 只反转了前一个比较器，
     *              thenComparing 是在反转之后追加的，默认按 UUID 自然顺序升序。
     */
    private static final Comparator<FoundItem> NEWEST_FIRST = Comparator.comparing(FoundItem::foundAt)
            .reversed().thenComparing(FoundItem::id);

    // EnumMap indexes a fixed set of types. HashMap serves exact area lookups.
    // 【数据结构】三套索引 + 一份全量：四个容器里放的是同一批 FoundItem 引用，不复制对象。
    // 【术语】computeIfAbsent(key, k -> new ArrayList<>())：key 不存在时才新建桶并返回，存在则直接取旧桶；
    //         这是构建“键 → 列表”索引的标准写法，省掉手写 containsKey + put 两步。
    // EnumMap 用 ItemType 的 ordinal() 当数组下标：10 个固定类别 → 长度 10 的数组 → O(1)，无哈希开销。
    private final Map<ItemType, List<FoundItem>> byType = new EnumMap<>(ItemType.class);
    // HashMap 按区域 ID 精确查找，平均 O(1)；区域 ID 取值范围大且动态，不适合用数组。
    private final Map<Integer, List<FoundItem>> byArea = new HashMap<>();
    // TreeMap can visit only the dates between the two inclusive bounds.
    // NavigableMap 是 TreeMap 实现的接口，提供 tailMap / headMap 这类“按 key 范围取视图”的能力。
    private final NavigableMap<LocalDate, List<FoundItem>> byDate = new TreeMap<>();
    // 全量列表：没有任何筛选条件时直接拿它当候选集，省去重新拼装。
    private final List<FoundItem> all = new ArrayList<>();

    /**
     * 【作用】新增一条上报：把同一个 FoundItem 引用分别放进全量列表和三套索引的对应桶。
     * 【为什么】保存成功后立刻同步内存索引，用户马上搜索就能看到新记录；
     *          四处添加的先后不影响正确性，因为索引只是加速结构、matches() 会复核。
     * 【展示讲法】台上可以这样说：“add() 只做一件事：把同一个对象登记到四本账上。
     *             因为它是 immutable 的，四本账共享引用也不会互相污染。”
     * 【可能提问】Q: 为什么 byDate 的键是 LocalDate 而不是 LocalDateTime？A: 用户按“哪天捡到”筛选，
     *              日期粒度足够；去掉时分秒还能把同一天的记录合并进一个桶。
     *             Q: 同一区域同一天有多条记录怎么办？A: computeIfAbsent 只建一次桶，后续都往同一个 list 追加。
     * 【术语】FoundItem 是不可变 record，所以这里存引用而非拷贝是安全的。
     */
    void add(FoundItem item) {
        all.add(item);
        // 按类别分桶；k -> new ArrayList<>() 是 Lambda，只有桶不存在时才执行。
        byType.computeIfAbsent(item.type(), key -> new ArrayList<>()).add(item);
        // 按区域 ID 分桶，供精确等值查找。
        byArea.computeIfAbsent(item.areaId(), key -> new ArrayList<>()).add(item);
        // foundAt().toLocalDate() 丢掉时分秒，按“发现日期”分桶，才能使用日期范围视图。
        byDate.computeIfAbsent(item.foundAt().toLocalDate(), key -> new ArrayList<>()).add(item);
    }

    /**
     * 【作用】按 Filter 返回匹配结果：先挑“最小候选集”，再逐条复核所有条件并排序。
     * 【为什么】四套容器都能给出候选，但规模天差地别；先看哪个桶最小，能少做很多次 matches() 检查。
     *          这是全项目最重要的性能设计，也是 PPT 第 4 页的主角。
     * 【算法分步】
     *   1. 默认候选 = 全量 all（示例：20 条）。
     *   2. 有类型 → 换成 byType 桶（示例：8 条）。
     *   3. 有区域 → 看看 byArea 桶，只在它更小时才换（示例：3 条）。
     *   4. 有日期 → 用 TreeMap 范围视图，边数边提前停止；确实更小才展开成候选列表。
     *   5. matches() 复核全部 4 个条件 → NEWEST_FIRST 排序 → toList()。
     * 【展示讲法】台上可以这样说：“我不急着遍历全部数据。先看类型桶 8 条，再看区域桶 3 条，
     *             就拿 3 条当候选；日期只是额外防线——它边数边发现已经够多就立刻停手。
     *             最后再用 matches() 把四个条件全部复核一遍，保证结果准确。”
     * 【可能提问】
     *   Q: 既然已经按类型/区域取过候选，为什么还要 matches()？A: 索引只能缩小范围；
     *      两个条件并存时，类型桶里仍有别的区域，必须复核交集。
     *   Q: tailMap / headMap 会复制数据吗？A: 不会，它们是原 TreeMap 的“视图”，原 map 的变化会反映到视图上。
     *   Q: 日期边界含当天吗？A: 含。tailMap(from, true) 和 headMap(through, true) 的 true 就是 inclusive。
     *   Q: 20 / 8 / 3 是什么？A: 展示用的示例计数：全量 20 → 类型桶 8 → 区域桶 3，最终选 3 条做候选。
     * 【术语】NavigableMap：TreeMap 实现的接口，提供 tailMap(key, inclusive)、headMap(key, inclusive)、
     *         subMap 等“按 key 范围取视图”的方法；HashMap 没有这个能力。
     */
    /**
     * Choose the smallest candidate set among the active indexes before testing all filters.
     * The date index exposes a bounded TreeMap view so the search can skip unrelated days.
     */
    List<FoundItem> search(Filter filter) {
        // 第 1 步：默认候选是全量列表（示例：20 条）。
        List<FoundItem> candidates = all;
        // 第 2 步：有类型就换成该类型的桶（示例：8 条）。getOrDefault(..., List.of()) 让不存在的类型得到空列表而不是 null。
        if (filter.type() != null) candidates = byType.getOrDefault(filter.type(), List.of());
        // 第 3 步：有区域条件时，先看该区域桶有多大。
        if (filter.areaId() != null) {
            // List.of() 是不可变空列表，省掉 null 判断。
            List<FoundItem> area = byArea.getOrDefault(filter.areaId(), List.of());
            // 【最小候选集】只在区域桶确实更小时才替换；这里是“取更小的桶”，不是“叠加过滤”。
            if (area.size() < candidates.size()) candidates = area;
        }
        // 第 4 步：日期是唯一需要范围查询的维度，下面进入 TreeMap 视图逻辑。
        if (filter.from() != null || filter.through() != null) {
            // 先拿整张 byDate；tailMap / headMap 返回的是视图，不会复制整张地图。
            NavigableMap<LocalDate, List<FoundItem>> dates = byDate;
            // tailMap(from, true)：只保留 >= from 的日期，true 表示包含 from 当天。
            if (filter.from() != null) dates = dates.tailMap(filter.from(), true);
            // headMap(through, true)：只保留 <= through 的日期，true 表示包含 through 当天。
            if (filter.through() != null) dates = dates.headMap(filter.through(), true);
            // values() 拿到这段日期区间里所有“天的桶”，每个桶是一个 List<FoundItem>。
            Collection<List<FoundItem>> days = dates.values();
            // Stop counting as soon as a type or area bucket is cheaper to scan.
            // 【提前停止】先只数条数、不建新列表；一旦累计数 >= 当前候选数就 break，根本不看完整个日期区间。
            // 用 long 累加，避免极端情况下的 int 溢出（实际数据量远达不到）。
            long count = 0;
            for (List<FoundItem> day : days) {
                // 累加这一天的记录数。
                count += day.size();
                // 【关键】已经不比现有候选更小了，再数下去没有意义，立即跳出。
                if (count >= candidates.size()) break;
            }
            // 【关键】只有确实更小才展开；否则保留原来的类型/区域候选。
            if (count < candidates.size()) {
                // Only materialize the date candidates when that reduces the work.
                // materialize（物化）：把视图里的桶真正拷进新 ArrayList，只在确认更省时才做。
                // 预分配 count 容量，避免 ArrayList 反复扩容。
                candidates = new ArrayList<>((int) count);
                // 把每一天桶里的引用全部加进候选列表——仍然是引用，不复制 FoundItem 对象。
                for (List<FoundItem> day : days) candidates.addAll(day);
            }
        }
        // Each index supplies candidates. All active filters still apply to that subset.
        // 第 5 步：【Stream pipeline】filter → sorted → toList 一条流水线：先复核条件，再排序，最后收集成不可变 List。
        // Lambda 参数 item -> matches(item, filter)：对每条候选调用私有方法复核 4 个条件。
        return candidates.stream().filter(item -> matches(item, filter)).sorted(NEWEST_FIRST).toList();
    }

    /**
     * 【作用】对一条候选复核全部 4 个筛选条件，全过才返回 true。
     * 【为什么】索引只保证“可能是答案”，这里是唯一的准确性关卡；每个条件都允许 null 短路跳过。
     * 【展示讲法】台上可以这样说：“matches() 是最后一道闸门。四个条件写成一串 &&，
     *             哪个是 null 就跳过——正好对应 Filter 里 null = 不限。”
     * 【可能提问】Q: 短路求值会不会漏检查？A: 不会。&& 遇到 false 立即返回，后续条件不影响结果。
     *             Q: 为什么日期用 !day.isBefore(from) 而不是 day.isAfter(from)？A: 前者表示 day >= from，
     *              把“等于当天”算进去，与 tailMap(..., true) 的 inclusive 语义一致。
     */
    private boolean matches(FoundItem item, Filter filter) {
        // 只比较日期部分（丢掉时分秒），与 byDate 索引的分桶粒度保持一致。
        LocalDate day = item.foundAt().toLocalDate();
        // type 为 null → 跳过；否则要求完全相等（枚举比较用 == 即可）。
        return (filter.type() == null || item.type() == filter.type())
                // areaId 为 null → 跳过；否则比较 int 值。
                && (filter.areaId() == null || item.areaId() == filter.areaId())
                // !day.isBefore(from) 等价于 day >= from（含当天）。
                && (filter.from() == null || !day.isBefore(filter.from()))
                // !day.isAfter(through) 等价于 day <= through（含当天）。
                && (filter.through() == null || !day.isAfter(filter.through()));
    }
}
