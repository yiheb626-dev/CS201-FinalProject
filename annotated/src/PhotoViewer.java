import javax.swing.*;
import java.awt.*;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;

/**
 * 文件职责：独立的照片查看窗口——点开失物照片后弹出，支持「适应窗口 / 100% / 缩放（最大 8×）/ 滚动」，
 *           与报告里的缩略图互不干扰。
 * 展示对应：PPT 第 6 页 V2 修复的收尾——照片被导入、旋正、缩小保存后，这里负责把它看得清楚；
 *           「100% 指保存后图片的尺寸」这一点在工具栏按钮上体现。
 * 核心概念：
 *   -【术语】JDialog：Swing 的对话框窗口；DOCUMENT_MODAL 表示打开它时父窗口暂时不可操作。
 *   -【术语】JScrollPane / JViewport：Swing 的滚动容器与「视口」（可见窗口区域）；内容比视口大时出现滚动条。
 *   -【术语】Scrollable 接口：让组件告诉 JScrollPane「滚动一步走多远、内容要不要跟着视口拉伸」。
 *   -【术语】BufferedImage：这里持有的是已经保存好的内存图片，不再动原文件。
 *   -【术语】Graphics2D 双线性插值（BILINEAR）：绘制时平滑放大像素，避免马赛克。
 *   - 关键设计：缩放只改一个 double 变量，绘制时才按它把原图「画」到目标尺寸，不重复生成大位图。
 */
/** 独立照片窗口：一个模态对话框，内含工具栏 + 可滚动画布。 */
final class PhotoViewer extends JDialog {
    /** 最大放大倍数 8×，防止过度放大导致模糊与内存假象。 */
    private static final double MAX_ZOOM = 8;
    private final PhotoCanvas canvas;
    private final JScrollPane scroll;
    private final JLabel percentage = Ui.label("", 13, Font.PLAIN, Ui.MUTED);
    /** fitting=true 表示当前处于「适应窗口」模式：窗口尺寸变化时自动重算缩放比。 */
    private boolean fitting = true;

    /**
     * 【作用】构造照片窗口：建立画布和滚动条，装配工具栏，注册 Esc 关闭、窗口尺寸变化自适应，
     *         最后按屏幕可用区域设定初始尺寸并居中于父窗口。
     * 【为什么】用 DOCUMENT_MODAL 让查看照片时不会误操作背后的主界面；
     *           窗口尺寸扣掉任务栏/边框（Insets）再留 40 像素余量，避免弹出时被裁切；
     *           只有 fitting 模式才跟随窗口缩放，用户手动缩放后不再被窗口变化覆盖。
     * 【展示讲法】"台上可以这样说：这个类是独立的照片窗口。它把画布放进 JScrollPane，
     *             这样图片比窗口大时可以滚动。窗口一改变大小，如果我们还在'适应窗口'模式，就重新算缩放比。
     *             按 Esc 或点 Close 都能关掉。初始大小按屏幕可用区域算，还扣掉了任务栏。"
     * 【可能提问】Q: 为什么要 ModalityType.DOCUMENT_MODAL？A: 模态让照片窗口成为当前焦点，
     *             关闭前主窗口不可点，避免用户在看图时误改数据。
     */
    PhotoViewer(Window owner, String itemName, BufferedImage image) {
        super(owner, "Photo — " + itemName, ModalityType.DOCUMENT_MODAL);
        canvas = new PhotoCanvas(image);
        // JScrollPane 把可能超出视口的画布包起来，提供滚动能力。
        scroll = new JScrollPane(canvas);
        scroll.setBorder(null);
        // 每格滚动 28 像素，横竖一致。
        scroll.getVerticalScrollBar().setUnitIncrement(28);
        scroll.getHorizontalScrollBar().setUnitIncrement(28);
        scroll.getViewport().setBackground(canvas.getBackground());
        // 监听器：窗口变化时，仅在「适应窗口」模式下重算缩放。
        scroll.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent ignored) {
                if (fitting) fitWindow();
            }
        });
        add(toolbar(), BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        // 注册 Esc 键关闭窗口，WHEN_IN_FOCUSED_WINDOW 表示只要本窗口有焦点就生效。
        getRootPane().registerKeyboardAction(ignored -> dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);

        // 按屏幕可用区域（扣掉任务栏 Insets 再留 40 像素）计算窗口尺寸，防止超出屏幕。
        GraphicsConfiguration screen = owner.getGraphicsConfiguration();
        Rectangle bounds = screen.getBounds();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
        int availableWidth = Math.max(1, bounds.width - insets.left - insets.right - 40);
        int availableHeight = Math.max(1, bounds.height - insets.top - insets.bottom - 40);
        setMinimumSize(new Dimension(Math.min(470, availableWidth), Math.min(280, availableHeight)));
        setSize(Math.min(960, availableWidth), Math.min(780, availableHeight));
        setLocationRelativeTo(owner);
    }

    /**
     * 【作用】装配顶部工具栏：适应窗口、100%、缩小、放大、关闭按钮，以及百分比标签。
     * 【为什么】按钮统一用 Ui.button 生成，保证与应用其他界面风格一致；
     *           缩放按钮按 1.35 倍递进，手感平滑；缩放上限统一在 updateZoom 里卡，避免各处重复。
     * 【展示讲法】"台上可以这样说：工具栏就五个按钮。'100%' 是按保存后图片的真实像素显示，
     *             不是手机原片——我们之前已经把它缩到长边 1400 了。加减按钮按 1.35 倍缩放，
     *             但最高只到 8 倍，上限在 updateZoom 里统一控制。"
     * 【可能提问】Q: 为什么百分比标签要单独留着？A: 让老师一眼看到当前缩放比例；
     *             它随 updateZoom 更新，和用户看到的画面始终一致。
     */
    private JComponent toolbar() {
        JPanel toolbar = new JPanel(new BorderLayout(7, 0));
        toolbar.setBackground(Ui.SURFACE);
        toolbar.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));

        JPanel tools = Ui.row(5);
        JButton fit = Ui.button("Fit window", false);
        JButton actualSize = Ui.button("100%", false);
        JButton zoomOut = Ui.button("−", false);
        JButton zoomIn = Ui.button("+", false);
        JButton close = Ui.button("Close", false);
        actualSize.setToolTipText("Show saved photo at its actual size");
        // 无障碍名称：读屏软件能读出「缩小 / 放大」，这里只显示在符号按钮上。
        zoomOut.getAccessibleContext().setAccessibleName("Zoom out");
        zoomIn.getAccessibleContext().setAccessibleName("Zoom in");
        fit.addActionListener(ignored -> fitWindow());
        actualSize.addActionListener(ignored -> zoomTo(1));
        // 每次乘 / 除 1.35，平滑缩放；真正上限由 updateZoom 统一限制。
        zoomOut.addActionListener(ignored -> zoomTo(canvas.zoom / 1.35));
        zoomIn.addActionListener(ignored -> zoomTo(canvas.zoom * 1.35));
        close.addActionListener(ignored -> dispose());
        // 【数据结构】用数组紧凑地把要排列的组件集中，再逐个加入行面板。
        for (JComponent tool : new JComponent[]{fit, actualSize, zoomOut, zoomIn, percentage}) tools.add(tool);
        toolbar.add(tools, BorderLayout.CENTER);
        toolbar.add(close, BorderLayout.EAST);
        return toolbar;
    }

    /**
     * 【作用】计算「适应窗口」的缩放比：取滚动视口宽/高与图片宽/高中较小的那个比例。
     * 【为什么】用整个 scroll 的尺寸而不是当前视口，是因为图片刚好装下时滚动条会消失，视口会变大——
     *           先量 scroll 可以避免「滚动条消失→重算→又出现」的抖动。
     * 【展示讲法】"台上可以这样说：适应窗口就是取'窗口宽/图宽'和'窗口高/图高'里更小的那个，
     *             保证图完整装下且不变形。这里有个细节：不能用当前视口尺寸，因为图装下时滚动条会消失、
     *             视口会变大，用 scroll 的尺寸才稳定。"
     * 【可能提问】Q: 为什么不限制最小缩放？A: fitZoom 只在图片比窗口大时小于 1，逻辑上不会太小；
     *             结果在 updateZoom 里还有 MAX_ZOOM 上限保护。
     */
    private double fitZoom() {
        // 量整个 scroll 而非当前视口：图片刚好装下时滚动条可能消失，视口尺寸会变化。
        return Math.min((double) scroll.getWidth() / canvas.image.getWidth(),
                (double) scroll.getHeight() / canvas.image.getHeight());
    }

    /**
     * 【作用】把图片设为「适应窗口」：标记 fitting=true，按 fitZoom 计算并应用缩放（不超过 8×）。
     * 【为什么】fitting 标志是区分「自动跟随窗口」与「用户手动缩放」的关键状态。
     * 【展示讲法】"适应窗口按钮和窗口尺寸变化都走这里：先打上 fitting 标记，之后窗口再变化就会自动跟着调。"
     * 【可能提问】Q: zoom<=0 时为什么跳过？A: 窗口还没显示出来时尺寸可能是 0，此时算出的比例无意义，跳过即可。
     */
    private void fitWindow() {
        fitting = true;
        double zoom = fitZoom();
        if (zoom > 0) updateZoom(Math.min(zoom, MAX_ZOOM));
    }

    /**
     * 【作用】按用户请求的倍数缩放：下限是「适应窗口」和 1 中较小者，上限是 8×。
     * 【为什么】min(1, fitZoom()) 作为下限，保证图片不会缩得比「适应窗口」还小——
     *           用户点缩小按钮时，最小就退到刚好装下窗口，再小没意义。
     * 【展示讲法】"手动缩放时先把 fitting 设为 false，这样窗口再变大小就不会覆盖用户的操作。
     *             缩放下限是'适应窗口'的比例，上限是 8 倍，中间按 1.35 倍递进。"
     * 【可能提问】Q: 为什么下限用 min(1, fitZoom())？A: 如果图片本来比窗口小（fitZoom>1），手动模式不该把图强行拉大；
     *             如果图片比窗口大，最小退到刚好装下窗口即可。
     */
    private void zoomTo(double requested) {
        fitting = false;
        updateZoom(Math.max(Math.min(1, fitZoom()), Math.min(requested, MAX_ZOOM)));
    }

    /**
     * 【作用】真正应用缩放：更新画布 zoom 值，触发重新布局与重绘，并刷新百分比标签。
     * 【为什么】revalidate 让画布 preferredSize 变化后布局容器重新计算，repaint 立即重画；
     *           百分比用 Math.round(zoom*100) 显示整数百分比，符合用户直觉。
     * 【展示讲法】"所有缩放路径最后都汇聚到 updateZoom：它只改一个 double 变量，
     *             然后让 Swing 重新布局和重画，最后把百分比显示出来。所以'100%'就是保存后图片的原始像素尺寸。"
     * 【可能提问】Q: revalidate 和 repaint 区别？A: revalidate 重新计算布局（尺寸变了需要它），repaint 只是重新绘制画面。
     */
    private void updateZoom(double zoom) {
        canvas.zoom = zoom;
        canvas.revalidate();
        canvas.repaint();
        percentage.setText(Math.round(zoom * 100) + "%");
    }

    /**
     * 内部画布类：真正绘制图片、并实现 Scrollable 与 JScrollPane 协作。
     * 【术语】Scrollable：Swing 让自定义组件参与滚动的接口，提供「首选视口大小、步进增量、是否跟随视口拉伸」。
     * 关键设计：缩放只存 double，不重新分配位图；getScrollableTracksViewportWidth/Height 让「已经装得下」的轴
     *           跟随视口铺满，这样图片始终居中且不会出现不必要的滚动条——逻辑微妙但正确，勿改。
     */
    private static final class PhotoCanvas extends JPanel implements Scrollable {
        private final BufferedImage image;
        /** 当前缩放倍数，绘制时才用它换算目标像素尺寸。 */
        private double zoom = 1;

        /** 构造画布：持有图片引用，设置深色背景与无障碍名称。 */
        PhotoCanvas(BufferedImage image) {
            this.image = image;
            setBackground(Ui.INK);
            getAccessibleContext().setAccessibleName("Enlarged item photo");
        }

        /**
         * 【作用】告诉布局管理器画布「想要的尺寸」= 图片原始尺寸 × 缩放倍数。
         * 【为什么】滚动条是否出现、居中偏移怎么算，都依赖这个尺寸；Math.max(1,...) 防止 0 像素。
         * 【展示讲法】"PreferredSize 就是图按当前倍率放大后的尺寸，Swing 靠它决定要不要显示滚动条。"
         * 【可能提问】Q: 为什么强转 int？A: 尺寸必须是整数像素，缩放后向下取整。
         */
        @Override public Dimension getPreferredSize() {
            return new Dimension(Math.max(1, (int) (image.getWidth() * zoom)),
                    Math.max(1, (int) (image.getHeight() * zoom)));
        }

        /**
         * 【作用】把图片画到画布中央：按缩放后的尺寸绘制，并用双线性插值让放大更平滑。
         * 【为什么】只在绘制时缩放原图，不为每次缩放新建一张大位图——省内存、响应快；
         *           (getWidth()-size.width)/2 把图居中，即使图比画布小也居中显示。
         * 【展示讲法】"绘制时用 Graphics2D 的 drawImage 把原图直接画到目标尺寸，配合双线性插值，
         *             放大也不容易马赛克。注意我们没有生成新的大图片，只是'画'的时候放大——这是性能关键。"
         * 【可能提问】Q: graphics.create() 为什么不用完直接改原 Graphics？A: 复制一份画笔设置插值等属性，
         *             不污染 Swing 传入的原始 Graphics，最后 dispose 释放。
         */
        @Override protected void paintComponent(Graphics original) {
            super.paintComponent(original);
            Graphics2D graphics = (Graphics2D) original.create();
            Dimension size = getPreferredSize();
            // 绘制时缩放，不为每次 zoom 分配一张更大的位图——这是省内存的关键。
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            // 以 (画布宽-图宽)/2 为起点，把图水平、垂直居中。
            graphics.drawImage(image, (getWidth() - size.width) / 2, (getHeight() - size.height) / 2,
                    size.width, size.height, null);
            graphics.dispose();
        }

        /** 【作用】首选视口尺寸 = 画布首选尺寸，让 JScrollPane 初始就按图片大小安排视口。 */
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        /** 【作用】方向键/滚轮一小步滚动 28 像素。 */
        @Override public int getScrollableUnitIncrement(Rectangle visible, int axis, int direction) { return 28; }
        /** 【作用】翻页一大步：可见区域减去 28 像素，至少 28，符合常见滚动手感。 */
        @Override public int getScrollableBlockIncrement(Rectangle visible, int axis, int direction) {
            return Math.max(28, (axis == SwingConstants.VERTICAL ? visible.height : visible.width) - 28);
        }
        /**
         * 【作用】当图片在水平方向已经「装得下」视口时，让画布宽度跟随视口拉伸（铺满），
         *         否则保持图片自身宽度、允许横向滚动。
         * 【为什么 + 讲法】"台上可以这样说：这两个方法是本题最微妙但正确的逻辑。
         *   如果图片某一边比视口小，就告诉 JScrollPane：这一边你说了算，把画布拉到和视口一样宽/高。
         *   这样图片会居中，而不会出现'明明装得下却还有滚动条'的怪现象。
         *   反过来，图片比视口大时返回 false，滚动条就按图片尺寸正常出现——两边都不会出错。"
         * 【可能提问】Q: 为什么用 instanceof 模式匹配 JViewport？A: 只有画布确实被放进 JViewport 时才有视口宽度可比；
         *             取不到父视口就返回 false（不跟随），是安全降级。
         */
        // 已经装得下的轴向跟随视口铺满，让图片保持居中。
        @Override public boolean getScrollableTracksViewportWidth() {
            return getParent() instanceof JViewport viewport && getPreferredSize().width <= viewport.getWidth();
        }
        /** 【作用】垂直方向同理：装得下就跟随视口高度，装不下就正常滚动。 */
        @Override public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof JViewport viewport && getPreferredSize().height <= viewport.getHeight();
        }
    }
}
