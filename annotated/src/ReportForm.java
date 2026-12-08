/**
 * 【文件职责】左侧表单面板：收集失物信息、校验输入、选照片、生成可保存的 Draft；
 *            同时处理 Windows 拼音输入法（IME）组字、点地图改地点、后台解码照片等细节。
 * 【对应 PPT】表单与校验、文件选择、中文输入支持、点地图可改地点这几页/段落；
 *            与第 5 页的 ReportStore 通过 Draft 衔接（表单产出草稿，存储层写盘）。
 * 【核心概念】record 草稿、EDT 事件监听、SwingWorker 后台线程、
 *            try-with-resources 关闭文件对话框、JViewport.SIMPLE_SCROLL_MODE 与 IME 组字重绘、
 *            DateTimeFormatter 严格时间解析、FileDialog 调用系统文件选择器。
 */
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * 表单面板：把可编辑的字段一直保存在组件里，提交时一次性转成通过校验的草稿。
 * 【角色】UI 与存储层之间的“边界”：UI 只管收集，FoundItem 构造函数和这里一起做校验，
 *        校验通过后才交给外部回调保存。
 * 【设计决策】字段是 JPanel 的成员而不是局部变量，这样用户可以反复改；
 *            保存期间整批禁用控件（setSaving），避免草稿和磁盘内容不一致。
 */
final class ReportForm extends JPanel {
    /**
     * 提交时把“校验通过的元数据 + 已解码的照片”打包成一个不可变草稿。
     * 【术语】record：一行声明自动生成字段、构造方法和访问器（item()、photo()），
     *        适合这种只装数据、不装逻辑的载体；字段 final，天然线程安全。
     * 【设计决策】元数据和照片要同时就绪才算一个可保存的报告，放同一个 record 里就不会漏带。
     */
    record Draft(FoundItem item, BufferedImage photo) {}

    // 【术语】DateTimeFormatter：把字符串和 LocalDateTime 互相转换的格式器。
    // "uuuu" 是带正负号的年份（配合 STRICT 严格校验，不会把 2026-02-30 悄悄算成 03-02）；
    // STRICT 模式要求日期真实存在，比默认的 SMART 更适合用户输入校验。
    static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
            .withResolverStyle(ResolverStyle.STRICT);
    // 【术语】ZoneId.of("Asia/Shanghai")：校园所在时区（北京时间）。
    // 用固定校区时区而不是机器本地时区，保证“拾取时间”在不同电脑上含义一致；
    // 注意 FoundItem 内部存的是 LocalDateTime（无时区），这里只用它取“现在”和做未来时间比较。
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    private final JTextField name = Ui.field(18);
    private final JComboBox<ItemType> type = new JComboBox<>(ItemType.values());
    private final JTextField time = Ui.field(18);
    private final JComboBox<CampusArea> area = new JComboBox<>(CampusArea.ALL.toArray(CampusArea[]::new));
    private final JTextArea description = Ui.multiline("", 3);
    private final JTextField phone = Ui.field(18);
    private final JTextField email = Ui.field(18);
    private final JLabel preview = Ui.label("JPEG or PNG", 13, Font.PLAIN, Ui.MUTED);
    private final JTextArea feedback = Ui.multiline("", 2);
    private final JButton submit = Ui.button("Save report", true);
    private final JButton choose = Ui.button("Choose photo", false);
    private BufferedImage photo;

    /**
     * 【作用】构建整个表单面板：摆放字段、预设默认值（当前校区时间、初始地点）、
     *        注册“选地点 / 选照片 / 提交”三类事件监听。
     * 【为什么】把布局与初始化集中在构造函数里，外部 new 出来就能直接用；
     *          onArea / onSave 两个回调（Consumer）让表单不依赖具体窗口，解耦 UI。
     *          【术语】Consumer<T>：Java 的函数式接口，接收一个 T 去做事；这里 onSave.accept(draft)
     *          就是“把草稿交给窗口去保存”。
     * 【展示讲法】"台上可以这样说：构造表单时先把字段摆好、把时间和地点填上默认值，
     *              再挂上三个监听——改地点、选照片、点保存，表单本身不知道数据怎么落盘。"
     * 【可能提问】Q: 为什么用回调而不是直接调用 ReportStore？A: 表单只负责收集数据，
     *              保存是窗口的事（要在后台线程做、要更新索引），职责分开更好维护。
     */
    ReportForm(CampusArea initialArea, Consumer<CampusArea> onArea, Consumer<Draft> onSave) {
        super(new BorderLayout()); // 【数据结构】BorderLayout：上北下南、居中主体，适合“字段区 + 底部按钮”。
        setOpaque(false); // 透明背景，让底层的地图/主题色透出来。
        JPanel fields = Ui.column(); // 纵向盒式布局的主字段容器。
        fields.setBorder(BorderFactory.createEmptyBorder(0, 2, 8, 7));
        type.setSelectedIndex(-1); // 类型默认不选中，强制学生明确选一个类别。
        area.setSelectedItem(initialArea); // 地点默认用当前搜索区域，用户仍可改。
        // 【术语】.addActionListener：给下拉框注册监听器，用户一选地点就回调窗口，同步高亮地图。
        area.addActionListener(ignored -> onArea.accept(selectedArea()));
        time.setText(WHEN.format(LocalDateTime.now(CAMPUS_ZONE))); // 默认填校园当前时间。
        time.setToolTipText("Campus time, YYYY-MM-DD HH:MM (24-hour clock)");
        email.setToolTipText("Enter a phone number, email address, or both.");

        field(fields, "Item name", name, name);
        field(fields, "Item type", type, type);
        field(fields, "Found at  /  YYYY-MM-DD HH:MM", time, time);
        field(fields, "Location  /  choose here or click the map", area, area);
        JScrollPane notes = new JScrollPane(description);
        // 【IME 中文输入支持】SIMPLE_SCROLL_MODE：让视口直接重绘整个组件，而不是用已有的像素“滚动搬移”。
        // 拼音输入法组字时会出现候选词条/光标位置变化，如果只做像素搬移，组字中的临时文字会残留鬼影；
        // 用简单滚动模式保证组字过程中每次都真正重绘，中文输入才不会显示错乱。
        // 【术语】IME（Input Method Editor）：输入法编辑器，如微软拼音，把键盘输入组合成汉字。
        notes.getViewport().setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
        notes.setBorder(BorderFactory.createLineBorder(Ui.LINE));
        notes.setPreferredSize(new Dimension(220, 59));
        field(fields, "Description (optional)", notes, description);
        JPanel contacts = new JPanel(new GridLayout(1, 2, 7, 0));
        contacts.setOpaque(false);
        JPanel phoneColumn = Ui.column();
        JPanel emailColumn = Ui.column();
        field(phoneColumn, "Phone", phone, phone);
        field(emailColumn, "Email", email, email);
        contacts.add(phoneColumn);
        contacts.add(emailColumn);
        field(fields, "Finder contact  /  at least one", contacts, phone);

        JPanel photos = new JPanel(new BorderLayout(6, 6));
        photos.setOpaque(false);
        photos.setPreferredSize(new Dimension(220, 63));
        photos.add(choose, BorderLayout.WEST);
        photos.add(preview, BorderLayout.CENTER);
        preview.getAccessibleContext().setAccessibleName("Selected photo preview");
        field(fields, "Item photo", photos, choose);
        choose.addActionListener(ignored -> choosePhoto());

        feedback.setOpaque(false);
        feedback.setEditable(false);
        feedback.setFocusable(false);
        feedback.setForeground(Ui.ERROR);
        feedback.setBorder(null);
        feedback.setVisible(false);

        JPanel footer = new JPanel(new BorderLayout(0, 4));
        footer.setOpaque(false);
        footer.add(feedback, BorderLayout.NORTH);
        footer.add(submit, BorderLayout.SOUTH);
        JScrollPane fieldScroll = scroll(fields);
        // 下拉菜单是“锚定在字段的屏幕坐标”上的：滚动后原坐标已失效，菜单会飘在错误位置。
        // 所以一滚动就先收起两个弹出菜单，避免出现错位菜单。
        fieldScroll.getViewport().addChangeListener(ignored -> {
            type.hidePopup();
            area.hidePopup();
        });
        add(fieldScroll, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);

        // 提交按钮：先清空旧提示，再读草稿；校验失败（IllegalArgumentException）把原因显示在表单里，
        // 而不是弹对话框打断操作。读草稿成功的唯一通路就是 onSave.accept(draft)。
        submit.addActionListener(ignored -> {
            feedback("");
            try {
                onSave.accept(readDraft());
            } catch (IllegalArgumentException error) {
                feedback(error.getMessage());
            }
        });
    }

    /**
     * 【作用】由外部（点地图）设置表单里的地点。
     * 【为什么】地图点击和表单下拉框是同一份数据的两个入口，点地图即时改选框，用户不用手填。
     * 【展示讲法】"台上可以这样说：点地图上的区域，表单里的地点下拉框会跟着变，
     *              这两个入口始终同步。"
     * 【可能提问】Q: 设置后会不会触发 onArea 回调造成循环？A: setSelectedItem 不改用户交互状态，
     *              窗口那边本来就已经知道这个地点，同步一次没有副作用。
     */
    void setArea(CampusArea selection) { area.setSelectedItem(selection); }

    /**
     * 【作用】返回当前选中的校区区域；未选时返回 null。
     * 【为什么】返回 null 是一种“还没选”的信号，readDraft() 会据此提示用户，而不是抛空指针。
     * 【展示讲法】"台上可以这样说：地点没选好时这里是 null，校验环节会拦下来要求选地点。"
     * 【可能提问】Q: 为什么要 downcast 成 CampusArea？A: JComboBox 存的是 Object，
     *              我们只往里放 CampusArea 枚举，所以强转安全。
     */
    CampusArea selectedArea() { return (CampusArea) area.getSelectedItem(); }

    /**
     * 【作用】把键盘焦点挪到名称输入框（窗口 new 出表单后用 SwingUtilities.invokeLater 调用）。
     * 【为什么】用户一打开表单就能直接打字，不用先点一下。
     * 【展示讲法】"台上可以这样说：表单出现时焦点已经在物品名称上，可以直接输入。"
     * 【可能提问】Q: 为什么要 invokeLater？A: 要等组件真正显示出来再 requestFocusInWindow 才有效。
     */
    void focusItemName() { name.requestFocusInWindow(); }

    /**
     * 【作用】保存进行中整批禁用所有输入控件，并把按钮文字切成 "Saving…"；保存结束后恢复。
     * 【为什么】后台线程正在把草稿写盘，此时若还允许改字段，界面上的内容和真正保存的内容会不一致；
     *          禁用是最直接的“冻结草稿”手段。
     * 【展示讲法】"台上可以这样说：一点保存，所有输入框变灰、按钮显示 Saving…，
     *              防止保存途中又改数据；失败或成功后由窗口恢复。"
     * 【可能提问】Q: 为什么手动列数组而不是遍历容器？A: 字段分散在不同面板里，
     *              显式列出最清楚，也不会误禁用反馈区、滚动条等不该动的组件。
     */
    void setSaving(boolean saving) {
        for (JComponent component : new JComponent[]{name, type, time, area, description, phone, email, choose, submit}) {
            component.setEnabled(!saving);
        }
        submit.setText(saving ? "Saving…" : "Save report");
    }

    /**
     * 【作用】在提交按钮上方显示/隐藏一行红色错误提示。
     * 【为什么】就地提示比弹模态框更轻，用户可以看着错误直接改字段。
     * 【展示讲法】"台上可以这样说：校验不通过时，错误出现在保存按钮上面，不会打断你输入。"
     * 【可能提问】Q: isBlank() 为什么不用 isEmpty()？A: 空白字符串也算“没有消息”，
     *              避免显示一个空的红色标签占位。
     */
    void feedback(String message) {
        feedback.setText(message);
        feedback.setVisible(!message.isBlank());
    }

    /**
     * 【作用】把当前表单字段逐项校验后打包成 Draft（FoundItem + 照片）：
     *       检查类型、地点、联系方式、邮箱、照片、时间的合法性，并拒绝未来时间；
     *       最后用 UUID.randomUUID() 生成报告 ID。
     * 【为什么】这是“最后一道防线”：FoundItem 构造函数会再做一遍基础校验（见 FoundItem.java），
     *       这里补上 UI 特有的检查（是否选了类型/地点/照片、时间格式、是否未来）；
     *       全部通过才生成草稿，保证存储层拿到的永远是合法数据。
     * 【展示讲法】"台上可以这样说：点保存时先校验——类型、地点、联系方式、照片、时间都要对，
     *              时间还不能在将来；全过了才生成一个带随机 UUID 的报告对象。"
     * 【可能提问】Q: 为什么校验放两处（表单 + FoundItem）？A: FoundItem 保证任何来源的对象都合法，
     *              表单只补 UI 语境特有的问题；Q: 为什么时间用 STRICT 格式？A: 防止 2 月 30 日这种
     *              看似合法、实际会被悄悄换算的日期混进来；Q: UUID 为什么在表单里生成？
     *              A: 一旦生成草稿，ID 就固定了，后面保存、命名文件都用它。
     */
    private Draft readDraft() {
        // 类型未选：下拉框初始是 -1（没有选中项），必须让用户明确选一个类别。
        if (type.getSelectedItem() == null) throw new IllegalArgumentException("Choose an item type.");
        CampusArea location = selectedArea();
        if (location == null) throw new IllegalArgumentException("Click a map area or choose a location.");
        // strip() 去掉首尾空白，避免用户误输入空格导致校验失败。
        String address = email.getText().strip();
        // 邮箱语法校验失败时，焦点自动跳回邮箱框，方便直接修改。
        try {
            FoundItem.validateEmailForNewReport(address);
        } catch (IllegalArgumentException error) {
            email.requestFocusInWindow();
            throw error;
        }
        // 照片是必填项：SwingWorker 导入完成后才会给 photo 赋值，null 说明还没选或导入失败。
        if (photo == null) throw new IllegalArgumentException("Attach a photo of the item.");
        // 用前面定义的严格格式器解析时间；格式不对给出明确提示，而不是抛底层异常。
        LocalDateTime foundAt;
        try {
            foundAt = LocalDateTime.parse(time.getText().strip(), WHEN);
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("Enter the found time as YYYY-MM-DD HH:MM.");
        }
        // 【术语】record 里存的是校园墙上时间（LocalDateTime，无时区），与每台机器的时区无关；
        // 这里用统一的北京时间“现在”比较，拒绝把拾取时间填到未来。
        if (foundAt.isAfter(LocalDateTime.now(CAMPUS_ZONE))) {
            throw new IllegalArgumentException("The found time cannot be in the future.");
        }
        // 所有校验通过，组装不可变草稿：UUID.randomUUID() 生成全局唯一 ID，
        // 它同时会成为存储层的文件名（见 ReportStore.pathFor）。其他字段原样交给 FoundItem 构造函数做最终校验。
        return new Draft(new FoundItem(UUID.randomUUID(), (ItemType) type.getSelectedItem(), foundAt,
                location.id(), name.getText(), description.getText(), phone.getText(), address), photo);
    }

    /**
     * 【作用】点击“Choose photo”后调用系统文件对话框选图，然后在后台线程解码并预览；
     *       用户取消则直接返回，导入失败保留旧照片。
     * 【为什么】照片文件可能很大，解码很慢，绝不能卡住 Swing 的事件派发线程（EDT）；
     *          用 SwingWorker 把耗时解码挪到后台线程，结果回到 EDT 更新界面。
     * 【展示讲法】"台上可以这样说：选照片调的是 Windows 系统文件对话框；
     *              真正解码在 SwingWorker 后台线程做，界面不会卡；
     *              如果新照片坏了，就保留之前选的那张。"
     * 【可能提问】Q: 为什么不用 JFileChooser？A: FileDialog 是 AWT 调用操作系统原生对话框，
     *              外观和系统一致，还能用 getFiles() 一次拿到多选结果。
     *              Q: 为什么要 finally dispose()？A: 原生对话框占系统资源，关掉后必须释放。
     *              Q: 为什么导入期间禁用按钮？A: 防止连续点两次启动多个后台任务互相覆盖。
     */
    private void choosePhoto() {
        // AWT 的 FileDialog = 操作系统原生文件选择器（这里是 Windows 的打开文件对话框）；
        // 选中内容是否真的是图片由 PhotoFiles.importPhoto 校验，这里只拿路径。
        FileDialog dialog = new FileDialog(JOptionPane.getFrameForComponent(this),
                "Choose a photo of the found item", FileDialog.LOAD);
        File[] selection;
        // try-with-resources 不适用于 FileDialog（它不是 AutoCloseable），所以用 try/finally 手动 dispose。
        try {
            dialog.setVisible(true); // 模态显示：用户关掉对话框后代码才继续。
            selection = dialog.getFiles(); // 空数组代表用户点了取消。
        } finally {
            dialog.dispose(); // 【术语】dispose：释放原生窗口资源，避免句柄泄漏。
        }
        if (selection.length == 0) return; // 取消选择，什么都不做。
        Path path = selection[0].toPath();
        feedback(""); // 清掉上一次的错误提示。
        // 导入期间先锁住选择/提交按钮，避免重复点击启动多个后台任务。
        choose.setEnabled(false);
        submit.setEnabled(false);

        // 【术语】SwingWorker<结果类型, 进度类型>：Swing 提供的后台任务类。
        // doInBackground() 在后台线程跑（不卡界面），done() 自动回到 EDT 更新界面；
        // Void 表示不需要中间进度。这里结果类型是解码后的 BufferedImage。
        new SwingWorker<BufferedImage, Void>() {
            // 后台线程：解码（并纠正方向、压缩）大图，耗时但不碰 UI 组件。
            @Override protected BufferedImage doInBackground() throws Exception { return PhotoFiles.importPhoto(path); }

            // EDT 线程：后台任务结束后收尾。get() 取回结果；若后台抛异常，get() 会把它包成 ExecutionException。
            @Override protected void done() {
                try {
                    // 先取结果再赋值：导入失败时 get() 抛异常，photo 保持原值——也就是保留之前选中的照片。
                    photo = get();
                    preview.setText(""); // 清掉“JPEG or PNG”占位文字。
                    // 预览图缩到 110x58，避免大图撑爆侧边栏；真正保存的仍是原尺寸解码图。
                    preview.setIcon(new ImageIcon(PhotoFiles.fit(photo, 110, 58)));
                } catch (ExecutionException error) {
                    // 取出真正的原因（getCause 才是 PhotoFiles 抛出的原异常），显示给用户。
                    feedback(error.getCause().getMessage());
                } catch (InterruptedException error) {
                    // 标准做法：重新置中断标志，让上层也能感知中断。
                    Thread.currentThread().interrupt();
                    feedback("Photo selection was interrupted.");
                } finally {
                    // 无论成功、失败、取消，都恢复按钮可点。
                    choose.setEnabled(true);
                    submit.setEnabled(true);
                }
            }
        }.execute(); // execute() 才真正启动后台任务；不调用它，前面的代码只是定义了任务。
    }

    /**
     * 【作用】小工具方法：给一个字段生成“标题标签 + 间距 + 控件”，依次塞进纵向字段容器。
     * 【为什么】七个字段的排版完全一样，抽出来避免复制粘贴；label.setLabelFor 还把标签和控件关联，
     *          方便无障碍工具和点击标签时聚焦。
     * 【展示讲法】"台上可以这样说：每个字段的排版都一样——一行加粗标题、一点留白、一个输入框，
     *              这段小工具把重复劳动省掉了。"
     * 【可能提问】Q: 为什么要 Box.createVerticalStrut？A: 插入固定像素的垂直空隙，
     *              比 setAlignmentY 更直观地控制表单行距。
     */
    private static void field(JPanel fields, String title, JComponent holder, JComponent control) {
        JLabel label = Ui.label(title, 13, Font.BOLD, Ui.INK);
        label.setLabelFor(control);
        label.setAlignmentX(LEFT_ALIGNMENT);
        holder.setAlignmentX(LEFT_ALIGNMENT);
        holder.setMaximumSize(new Dimension(Integer.MAX_VALUE, holder.getPreferredSize().height));
        fields.add(label);
        fields.add(Box.createVerticalStrut(4));
        fields.add(holder);
        fields.add(Box.createVerticalStrut(7));
    }

    /**
     * 【作用】把表单内容包进一个“只出现纵向滚动条、绝不出现横向滚动条”的滚动面板。
     * 【为什么】侧边栏宽度固定；即使两个并排字段合起来的首选宽度超了，也要让内容跟着侧边栏换行/截断，
     *          而不是冒出横向滚动条破坏布局。
     * 【展示讲法】"台上可以这样说：侧栏只上下滚，不左右滚——内容永远跟着侧栏宽度走。"
     * 【可能提问】Q: SidebarViewport 是什么？A: 下面定义的自定义视口，通过 implements Scrollable
     *              告诉 JScrollPane：宽度跟着视口走（不横向扩展），高度用内容自己的高度。
     */
    static JScrollPane scroll(JComponent content) {
        // 用 SidebarViewport 包一层，让表单宽度始终跟着侧边栏走，哪怕内容更宽也不横向滚动。
        JScrollPane scroll = new JScrollPane(new SidebarViewport(content), ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);
        scroll.setBackground(Color.WHITE);
        JViewport viewport = scroll.getViewport();
        viewport.setBackground(Color.WHITE);
        // 【IME 中文输入支持】同样是简单滚动模式：滚动时整体重绘侧栏内容，
        // 保证拼音组字过程中的临时文字被正确擦除，不会留下重影，也不会透出下层背景。
        viewport.setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
        // 鼠标滚轮每滚一格移动 16 像素，滚动手感更顺畅（默认太小）。
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    /**
     * 【作用】自定义滚动视口：通过实现 Scrollable 接口告诉 JScrollPane 如何计算滚动行为。
     * 【为什么】默认的 JViewport 会以“内容首选宽度”为准，可能把侧栏撑宽；
     *          这里用 getScrollableTracksViewportWidth() 返回 true 强制内容宽度 = 视口宽度，
     *          高度返回 false 表示内容按自己的高度纵向滚动。
     * 【展示讲法】"台上可以这样说：这个内部类只回答滚动容器的几个问题——
     *              宽度跟着侧栏、高度按内容、每次滚 16 像素。"
     * 【可能提问】Q: 为什么要 implements Scrollable？A: 这是 JScrollPane 识别“可滚动组件”的接口，
     *              实现它才能自定义单位/块滚动增量和是否跟随视口尺寸。
     */
    private static final class SidebarViewport extends JPanel implements Scrollable {
        SidebarViewport(JComponent content) {
            super(new BorderLayout());
            setOpaque(false);
            add(content, BorderLayout.NORTH);
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int axis, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int axis, int direction) {
            return Math.max(16, visible.height - 16);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
}

