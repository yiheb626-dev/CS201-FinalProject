/**
 * 文件职责：悬浮在地图上的搜索控制条，把下拉框与日期输入翻译成 ReportIndex.Filter，
 *          并在窗口变窄时自动折成两行。
 * 展示对应：PPT 第 5 页“交互与界面”；第 4 页讲 search() 时回头指这里——Filter 正是由本类构造的。
 * 核心概念：Swing JPanel 组合、GridBagLayout（gridx/gridy 定位，fill/insets 控制拉伸与间距）、
 *           BorderLayout、JComboBox 混放类型、Lambda 事件监听、instanceof 模式匹配、日期解析异常。
 */
import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/** Floating controls for combining filters, resetting the map view and opening a report draft. */
/**
 * 【角色】搜索栏控件容器：两个下拉框 + 两个日期框 + Search / Clear / + 三个按钮。
 * 【关键设计决策】
 *   - 继承 JPanel 而不是自己画：直接放进主窗口布局，事件交给 Swing 事件分发线程处理。
 *   - 用两个子面板（selectors / datesAndActions）分组：窄屏时只移动一整组，不必重排 7 个控件。
 *   - 通过三个 Runnable 回调（onSearch / onClear / onAdd）把业务交给外部；本类不碰数据层，职责边界清晰。
 * 【术语】GridBagLayout：Swing 最灵活的布局管理器，用 GridBagConstraints 指定 gridx/gridy（第几列/行）、
 *         anchor（靠哪边）、fill（是否撑满）、insets（外边距）；本类用它做两行自适应。
 */
final class SearchBar extends JPanel {
    // 保存成字段才能在 fitToWidth() 里改约束；局部变量改不了已经 add 进去的组件。
    private final GridBagLayout controlsLayout = new GridBagLayout();
    private final JPanel controls = Ui.surface(16, Color.WHITE);
    // 两组控件各自用 GridBagLayout；fitToWidth() 移动的是“整组”，所以输入和焦点都不会丢。
    private final JPanel selectors = filterRow();
    private final JPanel datesAndActions = filterRow();
    // 【术语】JComboBox<Object>：一个下拉框里混放 String 提示项（"All types"）和 ItemType 枚举值，
    //         元素类型只能用 Object；filter() 再用 instanceof 区分它们。
    private final JComboBox<Object> type = new JComboBox<>();
    private final JComboBox<Object> area = new JComboBox<>();
    // 日期用自由输入的 JTextField 而不是日期选择器：格式固定 YYYY-MM-DD，解析统一交给 parseDate()。
    private final JTextField from = Ui.field(8);
    private final JTextField through = Ui.field(8);
    private final Dimension singleRowSize;
    private boolean compact;

    /**
     * 【作用】搭建整个搜索栏：填下拉选项、设尺寸、排布控件、绑定事件回调，并记录单行时的自然尺寸。
     * 【为什么】把“创建控件”和“绑定行为”放在一个构造器里，展示时一眼能看完整个界面的装配过程。
     * 【展示讲法】台上可以这样说：“构造器做三件事：填选项、摆位置、接事件。三个 Runnable 是和主窗口的约定，
     *             点按钮时我这边只负责喊一声，不直接去改数据。”
     * 【可能提问】Q: 为什么下拉框第一项是字符串？A: 它代表“不限”，filter() 里用 instanceof 判断，
     *              不是 ItemType 就当 null 处理。
     *             Q: 为什么 + 按钮要单独包一层 addSlot？A: 让它固定在最右侧（EAST），折行时不被控制区挤走。
     */
    SearchBar(Runnable onSearch, Runnable onClear, Runnable onAdd) {
        // 主区放控制条、东侧放 + 按钮；水平间距 8 像素，垂直间距 0。
        super(new BorderLayout(8, 0));
        // 不画自己的背景，露出底层面板/地图的底色。
        setOpaque(false);

        // 第 0 项是“全部/不限”，后面才是枚举值；filter() 把第 0 项翻译成 null（=不加过滤）。
        type.addItem("All types");
        // ItemType.values() 返回全部 10 个枚举常量，顺序就是声明顺序，也是 EnumMap 的键集合来源。
        for (ItemType value : ItemType.values()) type.addItem(value);
        area.addItem("All areas");
        // CampusArea.ALL 是校区位置列表；选中后取 id()，进 HashMap 做精确查找。
        for (CampusArea value : CampusArea.ALL) area.addItem(value);
        // 下拉框按最长选项撑宽度，避免展开弹出菜单时布局跳动。
        sizeForOptions(type);
        sizeForOptions(area);
        // 日期框给固定像素尺寸：单行/两行布局下宽度都稳定，不至于把按钮挤走。
        for (JTextField date : new JTextField[]{from, through}) {
            date.setPreferredSize(new Dimension(101, 35));
            date.setMinimumSize(new Dimension(96, 35));
        }
        // 工具提示直接写出期望格式和“含边界”，减少用户输入错误。
        from.setToolTipText("Start date in YYYY-MM-DD (inclusive)");
        through.setToolTipText("End date in YYYY-MM-DD (inclusive)");

        // GridBagLayout 负责控制区内部排布；empty border 留出 9/10 像素内边距。
        controls.setLayout(controlsLayout);
        controls.setBorder(BorderFactory.createEmptyBorder(9, 10, 9, 10));

        // 三个按钮：Search / Clear 由 Ui.button 统一风格；+ 用主色强调“新增上报”。
        JButton search = Ui.button("Search", true);
        JButton reset = Ui.button("Clear", false);
        JButton add = Ui.button("+", true);
        // + 按钮放大字号到 26f、固定 45x55，并同时设置 tooltip 与无障碍名称（屏幕阅读器可读）。
        add.setFont(add.getFont().deriveFont(26f));
        add.setPreferredSize(new Dimension(45, 55));
        add.setToolTipText("Report a found item");
        add.getAccessibleContext().setAccessibleName("Report a found item");

        // 用 gridx/gridy 把标签和控件放进两行；rowPosition() 给第二行加 6 像素上间距。
        addControl(selectors, "Item type", type, 0);
        addControl(selectors, "Location", area, 1);
        addControl(datesAndActions, "From date", from, 0);
        addControl(datesAndActions, "Through date", through, 1);
        addButton(datesAndActions, search, 2);
        addButton(datesAndActions, reset, 3);
        controls.add(selectors, rowPosition(0, 0));
        controls.add(datesAndActions, rowPosition(1, 0));

        // 【术语】Lambda：`ignored -> onSearch.run()` 是只实现单一方法的监听器对象，
        //         参数 ignored 表示事件内容用不到。Search 按钮和两个日期框回车都会触发搜索。
        search.addActionListener(ignored -> onSearch.run());
        from.addActionListener(ignored -> onSearch.run());
        through.addActionListener(ignored -> onSearch.run());
        // Clear 先清界面再回调 onClear（让地图复位）；顺序要紧：界面状态先同步。
        reset.addActionListener(ignored -> {
            clear();
            onClear.run();
        });
        // + 按钮只回调 onAdd，由主窗口负责打开上报表单。
        add.addActionListener(ignored -> onAdd.run());
        // 控制区放中间，+ 按钮放东侧。
        add(controls, BorderLayout.CENTER);
        // + 按钮再包一层 GridBagLayout 面板，这样它不受内层控制区布局约束的影响。
        JPanel addSlot = new JPanel(new GridBagLayout());
        addSlot.setOpaque(false);
        addSlot.add(add);
        add(addSlot, BorderLayout.EAST);
        // 记录“单行自然尺寸”：fitToWidth() 用它判断是否折行，extraHeight() 用它算多出的高度。
        singleRowSize = getPreferredSize();
    }

    /**
     * 【作用】按可用宽度决定控制条排一行还是两行：放不下时把“日期+按钮”那组挪到第二行。
     * 【为什么】只改 GridBagConstraints（setConstraints + invalidate），不重建、不重新 add 组件，
     *          所以缩放窗口时用户的输入、下拉选择和键盘焦点都能保留。
     * 【展示讲法】台上可以这样说：“窗口变窄时我不重画控件，只把第二组挪到下一行，
     *             搜索条件不会因为我拖了一下窗口就被清空。”
     * 【可能提问】Q: 为什么 needsTwoRows == compact 就直接 return？A: 状态没变就不用重排，
     *              避免每次缩放都触发无意义的布局计算。
     *             Q: invalidate() 做什么？A: 标记布局已失效，下一次绘制时按新约束重新摆放组件。
     */
    void fitToWidth(int width) {
        // 与“单行所需宽度”比较：小于它才折行。
        boolean needsTwoRows = width < singleRowSize.width;
        // 状态没变直接返回，省掉无意义的重排。
        if (needsTwoRows == compact) return;
        compact = needsTwoRows;
        // Move groups instead of recreating fields, so resizing preserves the query and focus.
        // 关键一行：compact 时把 datesAndActions 放到 (0,1)，否则放回 (1,0)；selectors 始终在 (0,0)。
        controlsLayout.setConstraints(datesAndActions, compact ? rowPosition(0, 1) : rowPosition(1, 0));
        // invalidate() 通知布局管理器重新计算；不重建 JTextField，所以输入得以保留。
        controls.invalidate();
        invalidate();
    }

    /**
     * 【作用】返回折行后比单行多出的像素高度，供主窗口调整整体布局。
     * 【为什么】把高度差封装成一个方法，主窗口不必知道内部到底排了几行。
     * 【展示讲法】台上可以这样说：“折行会变高，这个方法把多出来的高度报给主窗口。”
     * 【可能提问】Q: 单行时返回多少？A: 0，因为当前高度就等于记录下来的单行自然高度。
     */
    int extraHeight() { return getPreferredSize().height - singleRowSize.height; }

    /**
     * 【作用】把界面状态打包成 ReportIndex.Filter：类型 / 区域 ID / 起止日期，空值表示“不加这个条件”。
     * 【为什么】控件到数据模型的转换集中在这一个地方；ReportIndex 完全不需要知道 Swing 的存在。
     * 【展示讲法】台上可以这样说：“Filter 就是一张四个格子的搜索条件单，没填的格子写 null，
     *             ReportIndex 看到 null 就跳过这个索引——这是第 4 页最小候选集算法的入口。”
     * 【可能提问】Q: 为什么用 instanceof 模式匹配？A: 下拉框混放 String 和枚举；
     *              `x instanceof ItemType value` 一次完成类型判断 + 强转 + 赋值，不是 ItemType（第一项）就是 null。
     *             Q: parseDate 抛异常怎么办？A: 由调用 onSearch 的上层捕获并提示用户，这里不吞掉错误。
     * 【术语】instanceof 模式匹配：`x instanceof Type v` 为真时自动声明并初始化 v，不必再写 (Type) x。
     */
    ReportIndex.Filter filter() {
        // 【关键约定】每个下拉框的第 0 项代表“不限”，最终翻译成 null（Filter 里 null = 无约束）。
        // The first option in each selector represents the absence of that filter.
        // 区域先取 CampusArea 对象再取 id()，因为索引的键是 Integer 区域 ID，不是显示名。
        CampusArea location = selectedArea();
        return new ReportIndex.Filter(type.getSelectedItem() instanceof ItemType value ? value : null,
                location == null ? null : location.id(), parseDate(from), parseDate(through));
    }

    /**
     * 【作用】读出当前选中的 CampusArea；选中“All areas”时返回 null。
     * 【为什么】抽成单独方法，filter() 和外部都能共用同一套“第 0 项 = 不限”的判断。
     * 【展示讲法】台上可以这样说：“selectedArea() 把界面对象翻译成数据层用的区域 ID。”
     * 【可能提问】Q: 为什么返回 null 而不是 Optional？A: 与 Filter 的 null 约定保持一致，简单直接。
     */
    CampusArea selectedArea() {
        return area.getSelectedItem() instanceof CampusArea value ? value : null;
    }

    /**
     * 【作用】地图点击某个区域后，先清空旧条件，再把该区域设为当前筛选条件。
     * 【为什么】“点地图”是一次全新查询；不清空会残留上次的类型/日期，结果不符合用户直觉。
     * 【展示讲法】台上可以这样说：“在地图上点一个区域，搜索栏会重置后填入这个区域，
     *             此时你可以再补类型或日期，条件会叠加。”
     * 【可能提问】Q: setSelectedItem 会不会触发事件？A: 这里只是同步界面状态，真正的查询由上层主动发起。
     */
    void showArea(CampusArea selected) {
        // 注释说得很清楚：地图点击 = 新查询，而不是在旧条件上追加。
        // A map click starts a fresh area query. Users can then add date or type filters.
        clear();
        area.setSelectedItem(selected);
    }

    /**
     * 【作用】把两个下拉框回到第 0 项、两个日期框清空。
     * 【为什么】Clear 按钮和地图点击都要复用这段逻辑，避免两处代码不一致。
     * 【展示讲法】台上可以这样说：“clear() 只动界面；地图复位由 onClear 回调交给主窗口。”
     * 【可能提问】Q: 为什么不直接 new 一个新的 SearchBar？A: 重建会丢失引用和焦点，代价也大。
     */
    void clear() {
        type.setSelectedIndex(0);
        area.setSelectedIndex(0);
        from.setText("");
        through.setText("");
    }

    /**
     * 【作用】解析 YYYY-MM-DD 文本；空串返回 null（无日期约束），格式错误则聚焦输入框并抛异常。
     * 【为什么】先查长度正好 10 再交给 LocalDate.parse，能把“位数不对”变成友好提示；
     *          requestFocusInWindow() 让用户一眼看到该改哪个框。
     * 【展示讲法】台上可以这样说：“日期框是纯文本，我们自己把格式守住；空着就是不限，
     *             写错就聚焦并抛异常，不会把坏数据传给 ReportIndex。”
     * 【可能提问】Q: 为什么不用 SimpleDateFormat？A: java.time.LocalDate 是线程安全的新日期 API，
     *              且严格校验日期是否真实存在（如 2026-02-30 会被拒绝）。
     *             Q: 日期含不含当天？A: 含。Filter 把 from/through 两个包含边界传给 TreeMap 的 tailMap/headMap。
     * 【术语】DateTimeParseException：java.time 解析失败时抛出的异常；这里主动 new 一个来统一错误分支。
     */
    private static LocalDate parseDate(JTextField field) {
        // strip() 去首尾空白；用户粘贴时带空格也不会导致解析失败。
        String value = field.getText().strip();
        // 空串 = 用户没填 = 不加日期约束。
        if (value.isEmpty()) return null;
        try {
            // 先挡长度不是 10 的输入，并抛同样的异常类型，让下面的 catch 统一处理。
            if (value.length() != 10) throw new DateTimeParseException("Use a four-digit year", value, 0);
            // LocalDate.parse 默认就认 ISO 的 yyyy-MM-dd，且会校验日期真实存在。
            return LocalDate.parse(value);
        // 解析失败：把焦点还给出错的输入框，再抛带示例的异常交给上层显示。
        } catch (DateTimeParseException error) {
            field.requestFocusInWindow();
            throw new IllegalArgumentException("Enter search dates as YYYY-MM-DD, for example 2026-12-05.");
        }
    }

    /**
     * 【作用】把下拉框的优选/最小宽度设为“最长选项 + 滚动条宽度 + 8”，高度至少 34。
     * 【为什么】JComboBox 默认只按当前显示项量宽度，展开后若选项更长会跳动；预留滚动条空间更稳。
     * 【展示讲法】台上可以这样说：“这几个像素补偿让下拉框展开前后宽度不变，界面不抖。”
     * 【可能提问】Q: 为什么 preferred 和 minimum 都设？A: 防止 GridBagLayout 在空间紧张时把框压得比内容还窄。
     */
    private static void sizeForOptions(JComboBox<?> combo) {
        // 注释说明了动机：按所有选项测宽，并为弹出滚动条留位。
        // Swing measures all option labels for its natural width. Leave room for the popup scrollbar too.
        Dimension size = combo.getPreferredSize();
        // 造一个临时竖直滚动条，读它的首选宽度作为预留量。
        int scrollbarWidth = new JScrollBar(JScrollBar.VERTICAL).getPreferredSize().width;
        Dimension fullSize = new Dimension(size.width + scrollbarWidth + 8, Math.max(size.height, 34));
        combo.setPreferredSize(fullSize);
        combo.setMinimumSize(fullSize);
    }

    /**
     * 【作用】造一个透明的子面板，内部用 GridBagLayout 排一行控件。
     * 【为什么】透明（setOpaque(false)）让底层面板颜色透出来，视觉上更像悬浮工具条。
     * 【展示讲法】台上可以这样说：“一行就是一块透明小面板，两块拼成整个控制区。”
     * 【可能提问】Q: 为什么不直接用 FlowLayout？A: 后面 addControl 要精确控制“标签在上、控件在下”的两行网格。
     */
    private static JPanel filterRow() {
        JPanel row = new JPanel(new GridBagLayout());
        row.setOpaque(false);
        return row;
    }

    /**
     * 【作用】生成把组件放到指定 gridx/gridy 的 GridBagConstraints，靠左对齐，第二行额外加 6 像素上边距。
     * 【为什么】两行布局的约束代码重复，抽成方法后 fitToWidth() 换位置也只需调用它。
     * 【展示讲法】台上可以这样说：“rowPosition(列, 行) 就是给 GridBagLayout 的地址，改地址就能挪整组控件。”
     * 【可能提问】Q: insets 是什么？A: 组件四周的外边距；这里只给第二行上边加 6 像素，拉开两行距离。
     */
    private static GridBagConstraints rowPosition(int column, int row) {
        GridBagConstraints position = new GridBagConstraints();
        position.gridx = column;
        position.gridy = row;
        position.anchor = GridBagConstraints.WEST;
        if (row > 0) position.insets = new Insets(6, 0, 0, 0);
        return position;
    }

    /**
     * 【作用】在指定列放“标签 + 控件”：标签在第 0 行，控件在第 1 行并横向撑满。
     * 【为什么】标签与控件同属一列，缩放时不会错位；setLabelFor 让点击标签也能聚焦控件（无障碍友好）。
     * 【展示讲法】台上可以这样说：“每个筛选条件都是上下两层：上面写标题，下面是下拉框或输入框。”
     * 【可能提问】Q: fill=BOTH 是什么意思？A: 让控件在水平与垂直方向都填满分配到的格子。
     */
    private static void addControl(JPanel panel, String title, JComponent control, int column) {
        GridBagConstraints position = new GridBagConstraints();
        position.gridx = column;
        position.gridy = 0;
        position.anchor = GridBagConstraints.LINE_START;
        position.insets = new Insets(0, 3, 2, 3);
        JLabel label = Ui.label(title, 12, Font.BOLD, Ui.MUTED);
        // setLabelFor：点击标题即可聚焦对应控件，屏幕阅读器也能读出关联关系。
        label.setLabelFor(control);
        panel.add(label, position);
        position.gridy = 1;
        position.fill = GridBagConstraints.BOTH;
        position.insets = new Insets(0, 3, 0, 3);
        panel.add(control, position);
    }

    /**
     * 【作用】把一个按钮放到指定列的第 1 行，靠底部对齐，和上面的控件基线齐平。
     * 【为什么】按钮没有标签行，所以直接放在 gridy=1；SOUTH 对齐让不同高度的控件也能底部对齐。
     * 【展示讲法】台上可以这样说：“按钮和输入框同一行，但靠底对齐，看起来更整齐。”
     * 【可能提问】Q: 为什么不复用 addControl？A: 按钮没有标题，复用会多出一个空标签行。
     */
    private static void addButton(JPanel panel, JButton button, int column) {
        GridBagConstraints position = new GridBagConstraints();
        position.gridx = column;
        position.gridy = 1;
        position.anchor = GridBagConstraints.SOUTH;
        position.insets = new Insets(0, 3, 0, 1);
        panel.add(button, position);
    }
}
