/**
 * 【文件职责】全局主控窗口：把地图、搜索栏、结果侧边栏、上报表单和照片查看器串成一个 Swing 桌面应用。
 * 【展示对应 PPT】架构总览页 / 两条主链路页（查找链 + 上报链）——所有组件都在这里汇合，是讲解的“中枢图”。
 * 【核心概念】JFrame 主窗口、BorderLayout 边界布局、事件监听与回调 Lambda、SwingWorker 异步任务、
 *             EDT 事件分发线程、侧边栏卡片渲染、手动视图切换（showSidebar，效果类似 CardLayout）、
 *             WindowAdapter 关窗钩子、坐标反变换命中（在 CampusMap 内完成，结果回传到这里）。
 */
import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;

/**
 * 【角色】全局主控窗口（JFrame）：持有地图、搜索栏、侧边栏、表单、索引和存储的引用，
 *         是所有交互的调度中心。查找链和上报链两条链路都经过它。
 * 【关键设计决策】
 *   1. 组合而非继承：把组件当字段持有，本类只负责“接线”（传回调），几乎不亲自绘制。
 *   2. 磁盘 I/O（读照片、存报告）一律放进 SwingWorker，避免卡住 EDT（见【术语】）。
 *   3. 侧边栏不重建窗口，只替换标题/内容两个 JComponent 并重新布局，效果类似 CardLayout 但更可控。
 *   4. saving 布尔标志作为“保存中”的全局闸门，阻止存盘期间关窗、点地图或再次搜索。
 * 【数据结构】results: List<FoundItem> 是当前查询结果的快照；index: ReportIndex 是内存倒排索引；
 *            store: ReportStore 负责磁盘持久化；unreadableCount/reportCount 是启动时统计出的只读计数。
 * 【术语】EDT（Event Dispatch Thread，事件分发线程）：Swing 所有组件和事件回调都跑在这一个线程上；
 *         任何耗时操作都不能在它上面做，否则界面会“假死”。
 */
final class LostAndFoundWindow extends JFrame {
    private static final int SIDEBAR_WIDTH = 330;

    private final ReportStore store;                       // 磁盘仓储：读元数据、读照片、写报告文件
    private final ReportIndex index = new ReportIndex();   // 【数据结构】内存索引：按类型/区域/日期建桶，供快速筛选
    private final CampusMap map;
    private final SearchBar search;
    private final JPanel workspace = new JPanel(new BorderLayout());      // 中间工作区：地图 + 右侧栏
    private final JPanel sidebar = new JPanel(new BorderLayout(0, 12));   // 侧边栏：标题在上、内容在中
    private final JPanel sidebarHeader = new JPanel(new BorderLayout(5, 0));
    private final JLabel status = Ui.label("Select a numbered area to browse reports", 14, Font.PLAIN, Ui.HEADER_TEXT); // 右上角状态栏，显示当前链路状态
    private final JLabel savedCount = Ui.label("", 13, Font.BOLD, Ui.HEADER_TEXT); // 右上角计数：保存总数 + 坏文件数
    private final JButton close = Ui.button("Close", false);
    private final JComponent resultHeading = Ui.label("Search results", 23, Font.BOLD, Ui.INK);
    private final int unreadableCount;  // 启动时读取失败的报告文件数量（只读）
    private int reportCount;            // 成功载入 + 后来保存的报告数量
    private ReportForm form;            // 当前正在编辑的表单；null 表示不在上报模式
    private JComponent sidebarTitle;    // 当前侧边栏标题组件，切换时先移除旧的
    private JComponent sidebarContent;  // 当前侧边栏内容组件，切换时先移除旧的
    private List<FoundItem> results = List.of(); // 【数据结构】不可变列表快照：每次搜索整体替换，不就地修改
    private boolean saving;             // 后台存盘闸门：true 时禁用关闭/地图点击

    /**
     * 【作用】加载磁盘数据、创建并连接所有子组件、搭建主窗口布局、设置关窗行为与初始计数。
     * 【为什么】构造器只做一次性的“装配”：元数据只在启动时从磁盘 load 一次，之后靠 index 增量更新；
     *           子组件通过方法引用（回调）把事件回传给本窗口，形成“下传引用、上传事件”的结构。
     * 【展示讲法】"台上可以这样说：这是整个程序的接线台。启动时先读磁盘建内存索引，
     *             然后把 runSearch / mapClicked / startReport 三个方法当回调交给 SearchBar 和 CampusMap；
     *             用户一点按钮，回调就回到这里，由这里决定下一步显示什么。"
     * 【可能提问】
     *   Q: 为什么用 this::runSearch 这种写法，而不是在构造时直接 runSearch()？
     *   A: 这是方法引用形式的 Lambda（【术语】回调）。构造时并不执行搜索，只是把“将来要调用哪个方法”
     *      交给 SearchBar，等用户点 Search 时才由 Swing 触发，避免界面还没建好就跑查询。
     *   Q: 为什么 setDefaultCloseOperation(DO_NOTHING_ON_CLOSE)？
     *   A: 因为有后台存盘线程；直接关闭可能导致数据写到一半。所以在 WindowAdapter 里判断 saving，
     *      只有不在保存时才 dispose() 销毁窗口。
     */
    LostAndFoundWindow(ReportStore store) throws IOException {
        super("DKU Lost & Found");
        this.store = store;
        ReportStore.Loaded loaded = store.load();     // 一次性读所有报告“元数据”，不解码照片
        loaded.reports().forEach(index::add);         // 【查找链准备】把每条报告塞进三个索引桶
        reportCount = loaded.reports().size();
        unreadableCount = loaded.unreadableCount();   // 坏文件只计数，不中断启动

        // 三个回调分别对应：搜索按钮 → runSearch；清空 → clearSearchResults；“+” → startReport
        search = new SearchBar(this::runSearch, this::clearSearchResults, this::startReport);
        map = new CampusMap(search, this::mapClicked); // 地图点击 → mapClicked（查找链入口 / 上报时改位置）
        workspace.setBackground(Ui.SURFACE);
        sidebar.setBackground(Color.WHITE);
        sidebar.setPreferredSize(new Dimension(SIDEBAR_WIDTH, 1)); // 固定宽度，高度交给 BorderLayout 拉伸
        sidebar.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, Ui.LINE),
                BorderFactory.createEmptyBorder(15, 15, 15, 15))); // 左侧一条分隔线 + 内边距
        sidebar.setVisible(false); // 初始隐藏：没点地图前只显示地图
        sidebarHeader.setOpaque(false);
        sidebarHeader.add(close, BorderLayout.EAST);
        sidebar.add(sidebarHeader, BorderLayout.NORTH);
        close.addActionListener(ignored -> dismissSidebar()); // 【术语】Lambda 监听器：ignored 是没用到的事件对象
        
        setLayout(new BorderLayout()); // 【术语】BorderLayout：把容器分北/南/东/西/中五个区域
        add(header(), BorderLayout.NORTH);
        workspace.add(map, BorderLayout.CENTER);
        workspace.add(sidebar, BorderLayout.EAST); // 侧边栏贴在地图右边，共享工作区
        add(workspace, BorderLayout.CENTER);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE); // 不直接关闭，留给下面的 WindowAdapter 判断
        addWindowListener(new WindowAdapter() {        // 【术语】WindowAdapter：只重写关心的 windowClosing，其余用空实现
            @Override public void windowClosing(WindowEvent event) {
                if (!saving) dispose();               // 存盘中忽略关窗，防止文件写一半
            }
        });
        setMinimumSize(new Dimension(1030, 580));
        Dimension desktop = Toolkit.getDefaultToolkit().getScreenSize();
        setSize(Math.min(1320, desktop.width - 24), Math.min(800, desktop.height - 64)); // 不超过屏幕
        setLocationRelativeTo(null); // 居中显示
        updateCount();
    }

    /**
     * 【作用】替换窗口的根面板为自定义的 CampusWindowRoot（带原生像素级缓冲的双缓冲绘制）。
     * 【为什么】JFrame 默认在构造时创建根面板；重写这个工厂方法可以在组件创建前换成我们的子类，
     *           解决高 DPI 下地图和文字发虚、输入框光标破坏缓冲区的问题。
     * 【展示讲法】"台上可以这样说：这行是为了画图清晰，把 Swing 默认的根面板换成我们自己写的版本；
     *             具体画法在 CampusWindowRoot 里，这里只需要知道‘换掉了’。"
     * 【可能提问】
     *   Q: 不重写会怎样？
     *   A: 在高分屏上地图和文字会被缩放两次而变模糊，输入法光标也可能留下残影；功能不受影响但观感差。
     */
    @Override protected JRootPane createRootPane() {
        return new CampusWindowRoot();
    }

    /**
     * 【作用】构建顶部蓝色标题栏：左边 DKU 标识，中间状态文字，右边保存计数。
     * 【为什么】用 BorderLayout 的西/中/东三格即可实现“两侧固定、中间自适应”，不用手动算坐标。
     * 【展示讲法】"台上可以这样说：标题栏center那块就是右上角状态栏，查找链和上报链都会改它的文字，
     *             展示时可以指着它说‘现在显示的是匹配数/保存数’。"
     * 【可能提问】
     *   Q: header() 为什么返回 JComponent 而不是直接 add？
     *   A: 让构造器保持“组装”风格：每个部件自己负责造好并返回，构造器只管摆位置。
     */
    private JComponent header() {
        JPanel header = new JPanel(new BorderLayout(22, 0));
        header.setBackground(Ui.BLUE);
        header.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 3, 0, Ui.GREEN),
                BorderFactory.createEmptyBorder(13, 20, 13, 20))); // 底部绿线 + 内边距
        JPanel identity = Ui.row(0);
        identity.add(Ui.label("DKU", 21, Font.BOLD, Color.WHITE));
        identity.add(Box.createHorizontalStrut(10)); // 两个标签之间的固定间距
        identity.add(Ui.label("Lost & Found", 21, Font.BOLD, Color.WHITE));
        header.add(identity, BorderLayout.WEST);
        header.add(status, BorderLayout.CENTER);
        header.add(savedCount, BorderLayout.EAST);
        return header;
    }

    /**
     * 【作用】处理地图点击：上报模式下改草稿地点，浏览模式下显示该区域的报告。
     * 【为什么】同一个地图点击要根据“是否打开表单”分派到两种语义，所以用一个状态字段 form 判断。
     * 【展示讲法】"台上可以这样说：查找链从这里正式开始——
     *             CampusMap 把屏幕坐标反变换成原图坐标、命中的 CampusArea 通过回调传到这里，
     *             这里再让搜索栏设为该区域并触发真正的查询。"
     * 【可能提问】
     *   Q: 为什么 saving 为 true 时直接 return？
     *   A: 后台正在写盘，此时点地图会改到正在保存的草稿或触发新查询，造成界面与数据不一致。
     *   Q: 上报时点地图为什么不会触发搜索？
     *   A: 因为 form != null 时走 if 分支，只调用 form.setArea(area) 修改草稿地点，不跑查询。
     */
    private void mapClicked(CampusArea area) {
        if (saving) return; // 保存中全线冻结
        if (form != null) {
            // 上报模式下：地图点击只修改草稿的地点字段，不切到搜索结果。
            form.setArea(area);
        } else {
            // 【查找链】浏览模式：先把区域写进搜索栏（会清掉旧筛选），再跑一次查询。
            search.showArea(area);
            runSearch();
        }
    }

    /**
     * 【作用】执行一次查询：收集筛选条件 → 查索引 → 高亮地图 → 更新状态栏 → 渲染结果卡片。
     * 【为什么】把“查询 + 呈现”放在一个方法里，任何入口（点地图、点 Search、保存后重搜）都调它，
     *           保证界面只有一个刷新路径，不会出现状态不同步。
     * 【展示讲法】"台上可以这样说：这是查找链的主干。搜索栏交出 Filter，ReportIndex 从内存索引里
     *             挑出最小候选集再逐个校验，结果回到这里变成侧边栏上的一张张卡片。"
     * 【可能提问】
     *   Q: Filter 是什么？
     *   A: 一个 record（不可变数据载体），装着类型、区域 ID、起止日期四个筛选字段，null 表示“不筛选”。
     *   Q: 日期写错时为什么没崩？
     *   A: SearchBar.parseDate 会抛 IllegalArgumentException，这里 catch 住并弹 JOptionPane 警告框，
     *      让用户改格式，而不是让 EDT 上的异常冒出去。
     */
    private void runSearch() {
        try {
            ReportIndex.Filter filter = search.filter(); // 【查找链①】从控件读条件，封装成不可变 Filter
            results = index.search(filter);              // 【查找链②】查内存索引，得到按时间倒序的结果列表
            CampusArea area = search.selectedArea();
            map.setSelection(area);                      // 地图上高亮当前查询区域
            status.setText(area == null ? "Browse found items across campus" : "Area " + area.id() + "  ·  " + area.name());
            showResults();                               // 【查找链③】把结果交给渲染方法
        } catch (IllegalArgumentException error) {
            JOptionPane.showMessageDialog(this, error.getMessage(), "Search dates", JOptionPane.WARNING_MESSAGE);
        }
    }

    /**
     * 【作用】清空结果并回到地图：不重新查询，只把侧边栏关掉、恢复默认状态文字。
     * 【为什么】SearchBar 的 Clear 按钮已经把控件重置了；如果这里再 runSearch 会用“全选”条件重查，
     *           违背“清空”的语义，所以只收起结果。
     * 【展示讲法】"台上可以这样说：Clear 不是‘查全部’，而是‘收起侧边栏回到地图’，
     *             控件重置由搜索栏自己做，这里只负责收尾。"
     * 【可能提问】
     *   Q: results = List.of() 是什么？
     *   A: Java 9+ 的不可变空列表，表示当前没有任何结果；比 new ArrayList<>() 更省且不会被误改。
     */
    private void clearSearchResults() {
        // SearchBar 已重置控件；这里只回到地图，不再跑查询。
        results = List.of();
        dismissSidebar();
    }

    /**
     * 【作用】把 results 渲染成侧边栏里的卡片列表，并在顶部显示匹配数量或空结果提示。
     * 【为什么】每张卡片是一个 JButton 而不是 JLabel：这样天然支持点击和键盘/无障碍访问，
     *           点卡片就能进入详情（查找链的最后一步渲染）。
     * 【展示讲法】"台上可以这样说：结果是动态生成的——查到几条就 new 几个按钮，
     *             每个按钮挂一个 Lambda 监听器，点它就 showItem 进入详情。"
     * 【可能提问】
     *   Q: 为什么 Card 用 Box.createVerticalStrut(6) 而不是 setBorder？
     *   A: 用不可见的间隔组件控制间距更简单，配合 BoxLayout 纵向排列，间距稳定且不影响卡片自身边框。
     *   Q: 为什么空结果要分两种文案？
     *   A: 一条报告都没有时提示用户去“+”上报；有数据但筛选没命中时提示改筛选条件，体验更明确。
     */
    private void showResults() {
        String count = results.size() == 1 ? "1 matching report" : results.size() + " matching reports";
        JPanel content = Ui.column(); // 【术语】BoxLayout 纵向容器：组件自上而下排列，不换行
        JLabel summary = Ui.label(count, 14, Font.PLAIN, Ui.MUTED);
        summary.setAlignmentX(LEFT_ALIGNMENT); // BoxLayout 下左对齐，避免标题居中
        content.add(summary);
        content.add(Box.createVerticalStrut(10)); // 10 像素空白间隔
        if (results.isEmpty()) {
            JTextArea message = Ui.multiline(reportCount == 0
                    ? "No items have been reported yet. Use + to add a found item."
                    : "No items match these filters. Try another type, date range, or area.", 3);
            message.setOpaque(false);      // 透明背景，融入白色侧边栏
            message.setEditable(false);    // 只读提示文字
            message.setFocusable(false);   // 不抢焦点
            message.setBorder(null);
            message.setAlignmentX(LEFT_ALIGNMENT);
            content.add(message);
        }
        for (FoundItem item : results) {
            JButton card = itemCard(item);
            // 每张卡片一个回调：点击 → 进入该报告的详情页。
            card.addActionListener(ignored -> showItem(item));
            content.add(card);
            content.add(Box.createVerticalStrut(6));
        }
        // 内容可能超高，ReportForm.scroll 用 JScrollPane 包一层（见【术语】）。
        showSidebar(resultHeading, ReportForm.scroll(content));
    }

    /**
     * 【作用】把一条 FoundItem 做成一张可点击的卡片按钮，显示名称、类型、日期和地点。
     * 【为什么】用“匿名 JButton + 自定义 Layout”把文字信息塞进按钮，既好看又能接收点击事件。
     * 【展示讲法】"台上可以这样说：卡片本质是个按钮，里面套了 BorderLayout——上面放名称，中间放元信息。"
     * 【可能提问】
     *   Q: setMaximumSize 那行在干什么？
     *   A: 让卡片宽度撑满侧边栏但不超过容器，高度保持自身首选高度；否则 BoxLayout 里按钮会被压成一小块。
     */
    private JButton itemCard(FoundItem item) {
        JButton card = Ui.button("", false);
        card.setLayout(new BorderLayout(0, 4)); // 卡片内部：上=名称，中=元信息
        card.setAlignmentX(LEFT_ALIGNMENT);
        card.getAccessibleContext().setAccessibleName("View report for " + item.name()); // 读屏器朗读用
        JPanel meta = Ui.column();
        JLabel name = Ui.label(item.name(), 16, Font.BOLD, Ui.INK);
        name.setToolTipText(item.name().replace("<", "‹")); // 防止用户名字里的 < 被当成 HTML 标签
        meta.add(Ui.label(item.type() + "  ·  " + ReportForm.WHEN.format(item.foundAt()), 13, Font.PLAIN, Ui.MUTED));
        meta.add(Ui.label(CampusArea.byId(item.areaId()).toString(), 13, Font.PLAIN, Ui.MUTED));
        card.add(name, BorderLayout.NORTH);
        card.add(meta, BorderLayout.CENTER);
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, card.getPreferredSize().height));
        return card;
    }

    /**
     * 【作用】展示单条报告详情，并用 SwingWorker 在后台读取照片，读好后填进“View photo”按钮。
     * 【为什么】读 JPEG 可能很慢（磁盘 + 解码），放在 EDT 会让界面卡死；因此 doInBackground 做 IO，
     *           done() 回到 EDT 更新组件。这是全项目 SwingWorker 用法的标准范例。
     * 【展示讲法】"台上可以这样说：这是查找链终点。先立刻把文字详情画出来，照片位先放一个
     *             ‘Loading photo…’ 占位按钮；同时开一个 SwingWorker 去后台读原图，读完再回来把图贴上去。
     *             注意 done() 一定在 EDT 执行，所以可以直接改 Swing 组件。"
     * 【可能提问】
     *   Q: SwingWorker 的两个泛型参数 <BufferedImage, Void> 是什么意思？
     *   A: 第一个是 doInBackground() 的返回类型（这里是一张图）；第二个是中间进度类型，Void 表示不需要发布进度。
     *   Q: done() 里为什么要 get()？
     *   A: get() 取回 doInBackground 的结果；如果后台抛异常，这里会以 ExecutionException 形式拿到，
     *      从而把按钮文字改成“Photo could not be loaded”而不是静默失败。
     *   Q: 为什么缩略图用 fit() 而大图传原图？
     *   A: 侧边栏只放得下 240×185 的缩略图；点开后 PhotoViewer 展示的是完整分辨率原图。
     */
    private void showItem(FoundItem item) {
        JPanel detail = Ui.column();
        JButton photo = Ui.button("Loading photo…", false); // 占位按钮：后台读图期间的反馈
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
        back.addActionListener(ignored -> { // 返回按钮：恢复地图高亮并重画结果列表
            map.setSelection(search.selectedArea());
            showResults();
        });
        map.setSelection(CampusArea.byId(item.areaId())); // 先在地图上高亮这条报告的地点
        showSidebar(back, ReportForm.scroll(detail));

        // 【术语】SwingWorker<T,V>：T=最终返回类型，V=进度类型。doInBackground 在后台线程，done 在 EDT。
        new SwingWorker<BufferedImage, Void>() {
            @Override protected BufferedImage doInBackground() throws Exception {
                return store.readPhoto(item); // 后台线程：从 .report 文件里读出完整 JPEG
            }

            @Override protected void done() {
                try {
                    // 缩略图裁到 240×185，但 PhotoViewer 用的是未缩放的原图。
                    BufferedImage image = get(); // 取回后台结果；异常会在这里抛出
                    photo.setIcon(new ImageIcon(PhotoFiles.fit(image, 240, 185)));
                    photo.setText("View photo");
                    // 读图成功后才挂上打开大图的监听器，避免加载失败时按钮还能点。
                    photo.addActionListener(ignored -> new PhotoViewer(LostAndFoundWindow.this, item.name(), image)
                            .setVisible(true));
                    photo.setEnabled(true);
                } catch (ExecutionException error) {
                    photo.setText("Photo could not be loaded"); // 后台异常：给用户明确提示
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt(); // 恢复中断标志，是多线程最佳实践
                    photo.setText("Photo loading interrupted");
                }
            }
        }.execute(); // 不调用 execute() 后台任务永远不会启动
    }

    /**
     * 【作用】向纵向面板添加一对“标题 + 多行正文”，用于详情里的每个字段。
     * 【为什么】JTextArea 能自动换行；设 preferred/maximum 尺寸让它按侧边栏宽度折行而不是撑破布局。
     * 【展示讲法】"台上可以这样说：这个私有小工具把‘字段名—字段值’重复劳动收拢成一次调用，
     *             详情页七行都是它生成的。"
     * 【可能提问】
     *   Q: setSize(277, Short.MAX_VALUE) 有什么用？
     *   A: 让 JTextArea 按真实侧边栏宽度（约 277px）来测量换行，再据此算最大高度，避免文字被截断。
     */
    private static void addDetail(JPanel panel, String title, String value) {
        JLabel label = Ui.label(title, 13, Font.BOLD, Ui.MUTED);
        JTextArea body = Ui.multiline(value, 0);
        body.setOpaque(false);
        body.setEditable(false);
        body.setBorder(BorderFactory.createEmptyBorder(2, 0, 10, 2));
        label.setLabelFor(body); // 无障碍：把标题和正文关联
        label.setAlignmentX(LEFT_ALIGNMENT);
        body.setAlignmentX(LEFT_ALIGNMENT);
        // 先让文本按真实侧边栏宽度测量换行，再据此限定最大高度。
        body.setSize(277, Short.MAX_VALUE);
        body.setMaximumSize(new Dimension(Integer.MAX_VALUE, body.getPreferredSize().height));
        panel.add(label);
        panel.add(body);
    }

    /**
     * 【作用】开始一次上报：以上一次查询的区域为默认地点，打开 ReportForm 并让地图进入“点选地点”模式。
     * 【为什么】复用当前区域省去用户重复选择；form 字段同时充当模式开关（非 null 即在填表）。
     * 【展示讲法】"台上可以这样说：上报链从这里启动——‘+’按钮的回调进到 startReport，
     *             建好表单后把 save 方法再当回调交给它，形成‘填完 → 回到这里存盘’的闭环。"
     * 【可能提问】
     *   Q: SwingUtilities.invokeLater 是干什么的？
     *   A: 把“聚焦名称输入框”排到 EDT 队列末尾，等当前这轮组件布局/绘制结束后再执行，
     *      否则组件还没显示出来，requestFocus 可能无效。
     */
    private void startReport() {
        // 复用当前查询区域作为草稿起点，用户仍可在地图上改。
        CampusArea area = search.selectedArea();
        form = new ReportForm(area, map::setSelection, this::save); // 第二个回调：地图高亮；第三个：保存
        map.setSelection(area);
        map.setReportMode(true);   // 地图把搜索栏换成“点区域设置地点”的提示条
        status.setText("Report an item you found");
        showSidebar(Ui.label("Report a found item", 22, Font.BOLD, Ui.INK), form);
        SwingUtilities.invokeLater(form::focusItemName); // 延迟到 EDT 空闲时聚焦输入框
    }

    /**
     * 【作用】接收表单校验后的草稿，用 SwingWorker 在后台写盘；成功后更新索引、计数并自动重搜。
     * 【为什么】写文件可能失败也可能很慢：先冻结草稿表单防止重复提交，失败则恢复表单让用户重试，
     *           只有 store.save 成功返回后才把报告加入内存索引——保证“磁盘有、内存才有”。
     * 【展示讲法】"台上可以这样说：这是上报链的核心。doInBackground 里做真正的磁盘写入，
     *             done() 回到 EDT 才 index.add，然后跑一次 runSearch——所以用户一保存完，
     *             新报告就会立刻出现在结果列表里，这就是两条链在‘保存后’的交汇点。"
     * 【可能提问】
     *   Q: 为什么 index.add 放在 done() 而不是 doInBackground()？
     *   A: 索引是共享状态，且 done() 在 EDT 执行，不会和搜索并发；同时只有在磁盘写成功后才加，
     *      避免出现“列表里看得到但文件其实没存上”的假象。
     *   Q: saving 标志在这里起什么作用？
     *   A: 存盘期间禁用 Close、忽略地图点击和表单修改，防止用户操作和后台写盘互相打架。
     *   Q: get() 为什么要 catch 两个异常？
     *   A: ExecutionException 表示后台 save 抛错（比如邮箱不合法/磁盘满），反馈给用户；
     *      InterruptedException 表示线程被中断，恢复中断标志并提示“保存被中断”。
     */
    private void save(ReportForm.Draft draft) {
        // 存盘期间冻结草稿：失败的保存会恢复表单，允许用户重试。
        saving = true;
        close.setEnabled(false);
        form.setSaving(true);
        // 【术语】SwingWorker<Void, Void>：不需要返回结果，只用 done() 做收尾。
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                store.save(draft.item(), draft.photo()); // 后台线程：校验邮箱 + 原子写 .report 文件
                return null;
            }

            @Override protected void done() {
                saving = false;
                close.setEnabled(true);
                try {
                    get(); // 阻塞等待后台结果；失败则抛异常进入 catch
                    // 只有报告已经落盘，才发布到内存搜索索引。
                    index.add(draft.item());      // 【上报链】加入索引，之后的搜索能查到它
                    reportCount++;
                    updateCount();                // 右上角计数 +1
                    leaveForm();                  // 退出上报模式
                    search.showArea(CampusArea.byId(draft.item().areaId()));
                    runSearch();                  // 【上报链收尾】自动重搜，新报告立刻出现在结果里
                    status.setText("Report saved  ·  " + CampusArea.byId(draft.item().areaId()).name());
                } catch (ExecutionException error) {
                    form.setSaving(false); // 失败：恢复表单，保留用户填的内容
                    form.feedback("Could not save the report. " + error.getCause().getMessage());
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    form.setSaving(false);
                    form.feedback("The save was interrupted.");
                }
            }
        }.execute();
    }

    /**
     * 【作用】关闭侧边栏、退出残留的表单模式，把地图高亮恢复到当前搜索区域。
     * 【为什么】统一收口“关闭”逻辑：Close 按钮、Clear 按钮、保存成功后都走这里，避免状态遗漏。
     * 【展示讲法】"台上可以这样说：所有‘关掉右边栏’的操作都汇到这个方法，它顺手把表单状态和地图高亮复位。"
     * 【可能提问】
     *   Q: sidebar.setSize(0, 0) 有必要吗？
     *   A: 有必要：隐藏后把尺寸归零，配合下面的 refreshWorkspace 让地图立刻收回被侧边栏占的空间。
     */
    private void dismissSidebar() {
        if (saving) return; // 存盘中不允许关闭
        leaveForm();
        sidebar.setVisible(false);
        sidebar.setSize(0, 0);
        map.setSelection(search.selectedArea());
        status.setText("Select a numbered area to browse reports");
        refreshWorkspace();
    }

    /**
     * 【作用】退出上报模式：清空表单引用并关掉地图的“点选地点”提示。
     * 【为什么】form 字段兼作模式标志，必须集中清理，否则之后点地图还会被误判成在填表。
     * 【展示讲法】"台上可以这样说：这是模式复位，两行代码保证地图回到浏览模式。"
     * 【可能提问】
     *   Q: 为什么表单不保留以便下次复用？
     *   A: 每次上报都是一份全新草稿，复用旧表单会带着上一条的脏数据，所以直接置 null。
     */
    private void leaveForm() {
        form = null;
        map.setReportMode(false);
    }

    /**
     * 【作用】切换侧边栏内容：移除旧的标题/内容，放入新的，显示并重新布局。
     * 【为什么】这是手写的“视图切换器”——效果类似 CardLayout，但只针对侧边栏两个槽位，
     *           比维护一整张卡片面板更轻，也方便在切换时统一 refreshWorkspace。
     * 【展示讲法】"台上可以这样说：搜索结果、报告详情、上报表单都通过这同一个方法塞进右侧栏，
     *             它先拆旧件再装新件，所以永远只显示一种内容。"
     * 【可能提问】
     *   Q: 为什么要先 remove 旧组件？
     *   A: Swing 容器同一位置重复 add 不会自动清掉旧的；不 remove 会内存泄漏且旧内容可能继续绘制。
     */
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

    /**
     * 【作用】在当前事件周期内完成布局校验并重绘工作区。
     * 【为什么】侧边栏和地图共享空间，显示/隐藏后必须用 validate() 让 BorderLayout 重新计算边界；
     *           如果不在这里一次性算完，后续重绘或聚焦会用到上一轮的旧尺寸，出现闪烁或错位。
     * 【展示讲法】"台上可以这样说：这两行是布局收尾——先让 Swing 重算位置，再请求重画，
     *             属于 Swing 手动改组件树后的标准动作。"
     * 【可能提问】
     *   Q: validate() 和 repaint() 区别？
     *   A: validate() 重新布局（算每个组件的大小位置），repaint() 只请求重新绘制；改了组件结构两者都要调。
     */
    private void refreshWorkspace() {
        // 侧边栏与地图共享空间：必须在当前事件内完成布局，
        // 否则后续重绘/聚焦会沿用上一视图留下的旧边界。
        validate();
        workspace.repaint();
    }

    /**
     * 【作用】刷新右上角“已保存报告数”，若启动时读到坏文件则追加坏文件数并给出提示。
     * 【为什么】这两个数字在启动后基本不变（只在成功保存时 +1），单独抽成方法避免两处更新不一致。
     * 【展示讲法】"台上可以这样说：状态栏最右边这组数字就是这里的产物——
     *             保存总数来自 reportCount，坏文件数来自启动时的 unreadableCount。"
     * 【可能提问】
     *   Q: 坏文件为什么不直接删掉？
     *   A: 程序只读不写用户数据；坏文件仍留在磁盘上，这里只计数并通过 tooltip 告知用户，避免误删资料。
     */
    private void updateCount() {
        String text = reportCount == 1 ? "1 saved report" : reportCount + " saved reports";
        savedCount.setText(unreadableCount == 0 ? text : text + "  ·  " + unreadableCount + " unreadable");
        if (unreadableCount > 0) {
            savedCount.setToolTipText("Some report files could not be read. The files are still on disk.");
        }
    }
}
