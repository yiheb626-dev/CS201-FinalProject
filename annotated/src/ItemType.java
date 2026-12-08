/**
 * 文件职责：定义失物招领系统全部 10 种固定物品类别的枚举，供界面下拉框、索引和持久化共用。
 * 展示对应：PPT 第 4 页（讲 EnumMap 为什么 O(1) 时指着这 10 个常量说明“键集合编译期固定”），
 *           以及第 2 页数据模型总览。
 * 核心概念：enum 枚举、枚举常量携带字段、构造器不可公开、toString 覆写、ordinal 与 EnumMap 数组实现。
 */
/** Fixed report categories. The UI displays the label and the store persists the enum name. */
/**
 * 【角色】全系统唯一的类别字典：UI 显示 label，磁盘存枚举名（如 ELECTRONICS），ReportIndex 用它当 EnumMap 的键。
 * 【关键设计决策】
 *   1. 用 enum 而不是 String：拼写错误在编译期就能发现，且只有这 10 种合法值。
 *   2. 每个常量自带展示标签（label）：显示文本与存储标识解耦，改显示名不影响已存数据。
 *   3. 顺序固定 → EnumMap 内部用 ordinal() 当数组下标，查找 O(1)，没有哈希计算和冲突开销。
 * 【术语】ordinal()：枚举常量声明时的序号（ELECTRONICS=0 ... OTHER=9），EnumMap 正是拿它当数组下标。
 */
enum ItemType {
    // 这 10 个固定常量就是 EnumMap 的完整键集合；“数量固定”是它能用数组而非哈希表的前提。
    ELECTRONICS("Electronics"),
    ID_AND_CARDS("IDs & cards"),
    KEYS("Keys"),
    BAGS("Bags & wallets"),
    CLOTHING("Clothing & accessories"),
    BOOKS("Books & stationery"),
    BOTTLES("Bottles & drinkware"),
    UMBRELLAS("Umbrellas"),
    SPORTS("Sports equipment"),
    OTHER("Other");

    // 【术语】final 字段：构造后不可再赋值；配合 enum 保证每个类别的展示名稳定不变。
    private final String label;

    // enum 的构造器只能是包级私有（不能写 public）：外部无法 new 出第 11 种类别。
    ItemType(String label) { this.label = label; }

    // 【作用】Swing 的 JComboBox 直接把对象的 toString() 当显示文本。
    // 【展示讲法】台上可以这样说：“下拉框里看到的是 Electronics，但程序内部和存盘用的仍是 ELECTRONICS 这个名字。”
    @Override public String toString() { return label; }
}
