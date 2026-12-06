/**
 * 文件职责：绘制校园地图与浮层控件；用统一变换连接地图像素与屏幕坐标。
 * 展示对应：PPT 第 3 页「点击 → 定位 Area 15」。
 * 核心概念：AffineTransform、Graphics2D、MouseInputAdapter、Lambda、坐标反变换。
 */

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.ToolTipManager;
import javax.swing.event.MouseInputAdapter;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * 角色：承载地图的 Swing 面板（JPanel），既是绘图画布也是鼠标/滚轮事件的接收者。
 * 关键设计决策：
 * 【术语】AffineTransform 是 Java 2D 的「仿射变换」：用 2x3 矩阵统一表示平移、缩放、旋转、斜切；
 *   这里只用「缩放 + 平移」，把 2791x1446 的地图像素映射到任意大小的屏幕上。
 *   整张底图、区域轮廓、编号徽章都共用同一个 transform——这是本类最重要的设计：绘制与命中永远对齐。
 * 状态：zoom（1~4.5 倍）、panX/panY（平移）、hovered/selected、press/lastDrag/dragged。
 */
final class CampusMap extends JPanel {
    private static final int MAP_BOTTOM_MARGIN = 42;
    private static final Color AREA_OUTLINE = translucent(Ui.BLUE, 32);
    private static final Color AREA_HOVERED = translucent(Ui.GREEN, 42);
    private static final Color AREA_SELECTED = translucent(Ui.GREEN, 72);
    private final BufferedImage image;
    private final SearchBar search;
    private final JPanel mapHint = Ui.surface(15, Color.WHITE);
    private final JPanel zoomControls = Ui.row(3);
    private final JLabel source = Ui.label("DKU campus map · 2023", 12, Font.PLAIN, Ui.MUTED);
    private CampusArea hovered;
    private CampusArea selected;
    private double zoom = 1;
    private double panX, panY;
    private Point press;
    private Point lastDrag;
    private boolean dragged;

    /**
     * 【作用】构造地图面板：从 classpath 读取 campus-map.jpg，搭建浮层控件，注册鼠标/滚轮监听。
     * 【为什么】try-with-resources 保证图片流关闭；getResourceAsStream 让图片随程序打包，换机器也能找到。
     * 【术语】Consumer<CampusArea> 是函数式接口：接收一个 Area 去做后续处理，把「选中后怎么办」作为回调交给外部，使地图组件与业务解耦。
     * 【术语】MouseInputAdapter 是监听器适配器，只重写需要的方法，不必实现 MouseListener/MouseMotionListener 的全部方法。
     * 【展示讲法】"台上可以这样说：构造函数做三件事——加载图片、加控件、装监听；选中区域通过回调交给主窗口，地图本身不知道报告长什么样。"
     * 【可能提问】Q: 为什么图片放 classpath 而不是绝对路径？A: 绝对路径换机器就失效，classpath 资源随 jar 一起部署。
     */
    CampusMap(SearchBar search, Consumer<CampusArea> onSelect) throws IOException {
        this.search = search;
        try (var asset = CampusMap.class.getResourceAsStream("/campus-map.jpg")) {
            if (asset == null) throw new IOException("campus-map.jpg must be on the application classpath.");
            image = ImageIO.read(asset);
            if (image == null) throw new IOException("Could not read the campus map.");
        }
        setLayout(null);
        setOpaque(true);
        setBackground(Ui.SURFACE);
        addControls();
        ToolTipManager.sharedInstance().registerComponent(this);

        MouseInputAdapter mouse = new MouseInputAdapter() {
            @Override public void mouseMoved(MouseEvent event) { hover(event.getPoint()); }
            @Override public void mouseExited(MouseEvent event) { hover(null); }

            @Override public void mousePressed(MouseEvent event) {
                if (event.getButton() != MouseEvent.BUTTON1) return;
                press = event.getPoint();
                lastDrag = press;
                dragged = false;
            }

            @Override public void mouseDragged(MouseEvent event) {
                // 【术语】5 像素「死区」：手点击时有轻微抖动，小于 5 像素仍算点击；
                // 超过后才切换成拖动。仅 zoom>1（放大后）拖动才有平移意义。
                if (press == null || (!dragged && press.distance(event.getPoint()) < 5)) return;
                dragged = true;
                if (zoom > 1) {
                    panX += event.getX() - lastDrag.x;
                    panY += event.getY() - lastDrag.y;
                    limitPan();
                    setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                    repaint();
                }
                lastDrag = event.getPoint();
            }

            @Override public void mouseReleased(MouseEvent event) {
                if (press == null || event.getButton() != MouseEvent.BUTTON1) return;
                press = null;
                hover(event.getPoint());
                if (!dragged && hovered != null) onSelect.accept(hovered);
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(event -> {
            zoomAt(Math.pow(1.18, -event.getPreciseWheelRotation()), event.getPoint());
            hover(event.getPoint());
        });
    }

    /**
     * 【作用】创建并挂接浮层控件：搜索栏、提示条、缩放按钮组、来源标签。
     * 【为什么】面板是 null（绝对）布局，位置由 doLayout 统一计算，这里只负责创建。
     * 【术语】Lambda 表达式 ignored -> zoomBy(...) 是匿名内部类的简写，ignored 是未使用的事件参数。
     * 【展示讲法】"台上可以这样说：+ / − / Fit map 都是普通 JButton，点击后调用同一个缩放核心，只是倍率不同。"
     * 【可能提问】Q: 为什么搜索栏和提示条要叠在地图上？A: 节省空间，报告模式下两者互斥显示（见 setReportMode）。
     */
    private void addControls() {
        mapHint.setBorder(BorderFactory.createEmptyBorder(12, 15, 12, 15));
        mapHint.add(Ui.label("Click a numbered area to set the found location", 14, Font.BOLD, Ui.GREEN));
        mapHint.setVisible(false);

        JButton zoomOut = Ui.button("−", false);
        JButton zoomIn = Ui.button("+", false);
        JButton reset = Ui.button("Fit map", false);
        zoomOut.getAccessibleContext().setAccessibleName("Zoom out");
        zoomIn.getAccessibleContext().setAccessibleName("Zoom in");
        zoomOut.addActionListener(ignored -> zoomBy(1 / 1.25));
        zoomIn.addActionListener(ignored -> zoomBy(1.25));
        reset.addActionListener(ignored -> resetView());
        zoomControls.add(zoomOut);
        zoomControls.add(zoomIn);
        zoomControls.add(reset);

        // 【术语】Swing 绘制顺序：先画父面板背景（这里是地图），再把子控件画在上面。
        // 控件必须 add 到面板里才能接收事件并正确重绘；半透明控件的重绘也用同一坐标系。
        add(search);
        add(mapHint);
        add(zoomControls);
        add(source);
    }

    /**
     * 【作用】窗口尺寸变化时重新计算每个浮层控件的位置与宽度。
     * 【为什么】面板用 setLayout(null) 手动布局，Swing 在组件缩放时回调 doLayout；集中计算可保证控件不跑出屏幕。
     * 【术语】doLayout 是 Container 的布局钩子；place() 用 setBounds 给出 x/y/宽/高。
     * 【展示讲法】"台上可以这样说：窗口变大，Swing 调 doLayout，我们把搜索栏贴底、缩放按钮贴右上、来源标签贴右下，并检查平移越界。"
     * 【可能提问】Q: 为什么不用 BorderLayout？A: 控件是半透明浮层、需精确像素定位，绝对布局最直接；代价是要自己处理各种尺寸。
     */
    @Override public void doLayout() {
        int width = getWidth();
        int height = getHeight();
        search.fitToWidth(width - 26);
        place(search, 13, height - search.getPreferredSize().height - 17, width - 26);
        place(mapHint, 13, height - mapHint.getPreferredSize().height - 23, width - 26);
        place(zoomControls, width - zoomControls.getPreferredSize().width - 14, 12, width);
        place(source, width - source.getPreferredSize().width - 15, height - 16, width);
        limitPan();
        if (hovered != null) hover(null);
    }

    /**
     * 【作用】把控件放到 (x,y)，宽度不超过 maxWidth，坐标和宽度都不为负。
     * 【为什么】Math.max(0,...) 防止窗口太小时算出负数导致 GUI 异常，集中一处避免每个控件都写边界保护。
     * 【展示讲法】"台上可以这样说：place 就是带边界保护的 setBounds。"
     * 【可能提问】Q: 为什么不直接 setBounds？A: 窄窗口下 x 可能为负，这里统一夹到 0。
     */
    private static void place(JComponent control, int x, int y, int maxWidth) {
        Dimension size = control.getPreferredSize();
        control.setBounds(Math.max(0, x), Math.max(0, y), Math.max(0, Math.min(size.width, maxWidth)), size.height);
    }

    /**
     * 【作用】切换地图下方浮层：报告模式显示提示条，普通模式显示搜索栏。
     * 【为什么】同一块屏幕空间两种用途，互斥显示更清爽；切换时清掉悬停避免残留高亮。
     * 【展示讲法】"台上可以这样说：进报告模式，搜索栏让位给操作提示；回到主界面再换回来。"
     * 【可能提问】Q: 为什么要 hover(null)？A: 清掉旧高亮和手型光标，防止提示条上留下上一次的残影。
     */
    void setReportMode(boolean reporting) {
        JComponent outgoing = reporting ? search : mapHint;
        JComponent incoming = reporting ? mapHint : search;
        outgoing.setVisible(false);
        incoming.setVisible(true);
        hover(null);
    }

    /**
     * 【作用】由外部（如结果列表）设置当前选中区域并触发重绘。
     * 【为什么】把「改状态」和「刷新界面」封装在一起，调用方不必记得 repaint。
     * 【展示讲法】"台上可以这样说：从列表点一条记录，地图调 setSelection，对应多边形就变绿高亮。"
     * 【可能提问】Q: repaint 会立刻画吗？A: 不会，它向 Swing 事件队列投稿，稍后由 EDT 统一绘制（见 CampusWindowRoot 批注）。
     */
    void setSelection(CampusArea area) {
        selected = area;
        repaint();
    }

    /**
     * 【作用】按倍率缩放，以视口中心为不动点（用于 + / − 按钮）。
     * 【为什么】按钮缩放没有鼠标位置，取面板中心作参考点最自然。
     * 【展示讲法】"台上可以这样说：点 + 就是 zoom*1.25，缩放中心固定在屏幕正中。"
     * 【可能提问】Q: 滚轮为什么不用这个方法？A: 滚轮要以鼠标位置为中心，所以直接调 zoomAt 并传入鼠标点。
     */
    private void zoomBy(double factor) {
        zoomAt(factor, new Point(getWidth() / 2, getHeight() / 2));
    }

    /**
     * 【作用】复位视图：缩放回 1 倍、平移归零，整张地图重新铺满面板。
     * 【为什么】把三个状态量恢复初值，对应 Fit map 按钮。
     * 【展示讲法】"台上可以这样说：迷路了就点 Fit map，缩放和平移全部归位。"
     * 【可能提问】Q: 复位会清掉选中区域吗？A: 不会，selected 是独立状态，复位只动 zoom/panX/panY。
     */
    private void resetView() {
        zoom = 1;
        panX = panY = 0;
        repaint();
    }

    // 【术语】基础缩放比 = min(面板宽/图宽, 可用高/图高)，类似 CSS 的 contain：
    // 1 倍时整张图刚好装进视口；再乘 zoom 才是实际绘制比例。
    // 放大后通过平移把图边缘重新带回视口，所以 limitPan 要按当前 scale 计算边界。
    /**
     * 【作用】计算「图像像素 → 屏幕像素」的总缩放系数 = 基础适配比 x zoom。
     * 【为什么】Math.max(.001,...) 防止窗口极小或高度为 0 时出现 0/无穷大，保证后续 AffineTransform 可逆。
     * 【术语】AffineTransform 的 getScaleX/getTranslateX 就是这里算出的 scale 与平移量。
     * 【展示讲法】"台上可以这样说：缩放系数 = 先把整张图装进窗口的比例 × 用户缩放倍数；下限 0.001 只是防除零。"
     * 【可能提问】Q: 为什么用 min 而不是 max？A: min 保证整图可见（contain），max 会裁掉一部分（cover），这里要的是全图概览。
     */
    private double scale() {
        return Math.max(.001, Math.min((double) getWidth() / image.getWidth(),
                (double) viewportHeight() / image.getHeight())) * zoom;
    }

    /**
     * 【作用】算地图可用高度：面板高度减去底部留白和搜索栏占的高度。
     * 【为什么】搜索栏浮在底部会挡住地图；报告模式显示提示条则不减。Math.max(1,...) 防极端窗口下高度为 0。
     * 【展示讲法】"台上可以这样说：可用高度要扣掉底部工具栏，否则地图会被搜索栏盖住一截。"
     * 【可能提问】Q: 报告模式为什么不扣？A: 那时显示的是提示条不是搜索栏，两者高度不同，用 extraHeight() 区分。
     */
    private int viewportHeight() {
        int extra = search.isVisible() ? search.extraHeight() : 0;
        return Math.max(1, getHeight() - MAP_BOTTOM_MARGIN - extra);
    }

    /**
     * 【作用】构造「地图像素 → 屏幕像素」仿射变换：按 scale 缩放，再平移到视口居中 + pan。
     * 【为什么】把缩放和平移集中在一个 AffineTransform 里，绘制与命中共用同一份，永远不会画出与点中不一致的错位。
     * 【术语】AffineTransform(scale,0,0,scale,tx,ty) 参数依次是 m00,m10,m01,m11,tx,ty；m01=m10=0 表示没有旋转/斜切，tx/ty 让图像在剩余空间里居中。
     * 【展示讲法】"台上可以这样说：这一行就是整个地图的坐标系统——乘 scale 缩放，加偏移居中，再加 pan 平移。"
     * 【可能提问】Q: 为什么平移量除以 2？A: (视口−缩放后图像)/2 是居中公式，两侧各留一半空白；pan 是用户在居中基础上的额外拖动。
     */
    private AffineTransform mapToScreen() {
        double scale = scale();
        return new AffineTransform(scale, 0, 0, scale,
                (getWidth() - image.getWidth() * scale) / 2 + panX,
                (viewportHeight() - image.getHeight() * scale) / 2 + panY);
    }

    /**
     * 【作用】坐标反变换：把屏幕点击点换算回源图像素坐标。
     * 【为什么】区域多边形顶点是图像像素坐标，命中测试必须在同一坐标系进行。
     * 【术语】这是 mapToScreen 的逆操作；因变换只有均匀缩放+平移，直接用 (屏幕坐标−平移量)/缩放系数 即可，无需通用矩阵求逆。
     * 【展示讲法】"台上可以这样说：点击发生在屏幕上，但区域数据写在地图像素上，所以先减平移、再除缩放，把点送回地图里。"
     * 【可能提问】Q: 若变换含旋转还能这么算吗？A: 不能，那要 createInverse() 通用求逆；这里刻意只用缩放+平移，所以可手算逆变换。
     */
    private Point2D mapPoint(Point screenPoint) {
        // 【为什么】区域多边形存的是图像像素坐标，命中测试必须在同一坐标系进行，所以先把屏幕点反变换回地图。
        AffineTransform transform = mapToScreen();
        return new Point2D.Double((screenPoint.x - transform.getTranslateX()) / transform.getScaleX(),
                (screenPoint.y - transform.getTranslateY()) / transform.getScaleY());
    }

    /**
     * 【作用】以 reference（鼠标位置）为锚点缩放：缩放前后该点下方的地图内容保持不变。
     * 【为什么】若只改 zoom 不补偿平移，缩放中心会漂移，手感很怪；先记锚点对应的地图点，缩放后算它跑哪，再把差值补给 pan。
     * 【术语】Math.max(1, Math.min(4.5, ...)) 把 zoom 夹在 [1,4.5]：最小 1 倍（不允许缩小到比全图还小），最大 4.5 倍（防放大过度模糊）。
     * 【展示讲法】"台上可以这样说：滚轮缩放的关键技巧——鼠标指着的点缩放后还得在鼠标底下；记录 before/after 两个位置，差值补给 pan。"
     * 【可能提问】Q: 为什么滚轮用 Math.pow(1.18,-rotation)？A: 每格乘 1.18 倍，指数放大让连续滚动呈指数曲线更自然；负号让向下滚是缩小。
     */
    private void zoomAt(double factor, Point reference) {
        // 【为什么】若只改 zoom 不补偿平移，缩放中心会漂移；先记下锚点对应的地图点，缩放后算出它跑到哪，再把差值补给 pan。
        Point2D before = mapPoint(reference);
        zoom = Math.max(1, Math.min(4.5, zoom * factor));
        Point2D after = mapToScreen().transform(before, null);
        panX += reference.x - after.getX();
        panY += reference.y - after.getY();
        limitPan();
        repaint();
    }

    /**
     * 【作用】限制平移：图像边缘不能被拖进视口内部留下空白。
     * 【为什么】maxX/maxY 是「图像比视口大的那一半」，pan 只能在其正负之间；若某轴图像比视口小则 max=0，pan 固定 0（居中）。
     * 【展示讲法】"台上可以这样说：放大后拖动有边界——拖到图边就停，不会把地图拖飞露出背景色。"
     * 【可能提问】Q: 为什么要除以 2？A: 居中时两侧各留 (视口−图像)/2 空白，平移超过这个量就露白，所以最大允许平移量正是一侧空白宽度。
     */
    private void limitPan() {
        // 【为什么】每个轴都夹在 ±maxX/±maxY 之间，图像边缘不会被拖进视口留下空白；
        // 若某轴图像比视口小，则 max=0，pan 固定为 0（保持居中）。
        double maxX = Math.max(0, (image.getWidth() * scale() - getWidth()) / 2);
        double maxY = Math.max(0, (image.getHeight() * scale() - viewportHeight()) / 2);
        panX = Math.max(-maxX, Math.min(panX, maxX));
        panY = Math.max(-maxY, Math.min(panY, maxY));
    }

    /**
     * 【作用】屏幕点 → 地图像素 → CampusArea.at 命中测试的桥接方法。
     * 【为什么】把「反变换 + 查询」两步封装，鼠标事件和工具提示都复用，避免坐标处理散落各处。
     * 【展示讲法】"台上可以这样说：点击命中就两步——先反算坐标，再问 CampusArea.at；这正是第 3 页 PPT 的核心链路。"
     * 【可能提问】Q: 它和 hover 什么关系？A: hover 调用 areaAt 得到新区域，再更新高亮和光标；二者职责分离。
     */
    private CampusArea areaAt(Point point) {
        Point2D map = mapPoint(point);
        return CampusArea.at(map.getX(), map.getY());
    }

    /**
     * 【作用】处理鼠标悬停：更新高亮区域和光标形状（手型/默认）。
     * 【为什么】只有区域真的变化时才 repaint（next != hovered），避免鼠标在同一区域内微动就反复重绘整张地图。
     * 【术语】Cursor.HAND_CURSOR 提示用户「这里可以点」，是重要的可用性反馈。
     * 【展示讲法】"台上可以这样说：鼠标移到区域上，光标变手型、区域淡绿高亮；只在区域变化时重绘，开销很小。"
     * 【可能提问】Q: mouseMoved 每次都调 hover 不怕卡吗？A: 内部有 next != hovered 短路，同一区域内移动不会触发 repaint。
     */
    private void hover(Point point) {
        CampusArea next = point == null ? null : areaAt(point);
        setCursor(Cursor.getPredefinedCursor(next == null ? Cursor.DEFAULT_CURSOR : Cursor.HAND_CURSOR));
        if (next != hovered) {
            hovered = next;
            repaint();
        }
    }

    /**
     * 【作用】返回悬浮提示文本：鼠标下的区域显示「编号 + 名称」，空白处返回 null 不显示。
     * 【为什么】覆盖 JComponent 钩子即可接入 Swing 工具提示系统；构造器里已用 ToolTipManager.registerComponent 注册本组件。
     * 【展示讲法】"台上可以这样说：鼠标停一会儿会弹出气泡，文字来自 CampusArea 覆盖后的 toString。"
     * 【可能提问】Q: 返回 null 会怎样？A: Swing 认为此处无提示，不显示气泡，这是取消提示的标准做法。
     */
    @Override public String getToolTipText(MouseEvent event) {
        CampusArea area = areaAt(event.getPoint());
        return area == null ? null : area.toString();
    }

    /**
     * 【作用】核心绘制：底图 + 24 个区域轮廓（选中/悬停时高亮）+ 编号徽章。
     * 【为什么】先 super.paintComponent 清空背景，再 create() 副本画笔；clipRect 把绘制限制在组件内；dispose() 释放副本。
     * 【术语】Graphics2D 是 Java 2D 绘图上下文；RenderingHints 控制渲染质量：抗锯齿让斜线平滑，双线性插值让放大后的图片不出马赛克。
     * 【术语】createTransformedShape(area.outline()) 把多边形从图像像素变换到屏幕像素——绘制和命中共用 transform，轮廓永远对齐。
     * 【数据结构】遍历 List<CampusArea> ALL 逐个绘制，O(24)。
     * 【展示讲法】"台上可以这样说：paintComponent 是 Swing 绘图入口；同一份仿射变换既用于画图也用于命中，所以缩放/拖动后轮廓与点击严丝合缝。"
     * 【可能提问】Q: 为什么 create() 副本画笔？A: 副本的描边/颜色/裁剪不会污染原画笔，画完 dispose 释放，是 Swing 绘图规范。
     */
    @Override protected void paintComponent(Graphics original) {
        super.paintComponent(original);
        Graphics2D graphics = (Graphics2D) original.create();
        graphics.clipRect(0, 0, getWidth(), getHeight());
        Ui.antialias(graphics);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        AffineTransform transform = mapToScreen();
        graphics.drawImage(image, transform, null);

        // 【为什么】绘制与命中共用同一批 Polygon 对象和同一个 transform，所以窗口缩放后轮廓与点击位置始终对齐。
        for (CampusArea area : CampusArea.ALL) {
            Shape path = transform.createTransformedShape(area.outline());
            graphics.setColor(AREA_OUTLINE);
            graphics.setStroke(new BasicStroke(1.05f));
            graphics.draw(path);
            if (area == selected || area == hovered) {
                graphics.setColor(area == selected ? AREA_SELECTED : AREA_HOVERED);
                graphics.fill(path);
                graphics.setColor(Ui.GREEN);
                graphics.setStroke(new BasicStroke(area == selected ? 2.8f : 1.8f));
                graphics.draw(path);
            }
        }
        for (CampusArea area : CampusArea.ALL) drawBadge(graphics, transform, area);
        graphics.dispose();
    }

    /**
     * 【作用】画编号徽章：把标签锚点变换到屏幕，画圆并在正中写 ID 数字。
     * 【为什么】徽章随地图一起缩放/平移；直径按窗口宽度切换（21/25），避免小窗口下徽章过大。
     * 【术语】FontMetrics 提供 ascent/descent/stringWidth，用来精确居中文字；直接 drawString 到左上角会明显偏位。
     * 【展示讲法】"台上可以这样说：每个区域画一个蓝底白字圆点写编号，用字体度量把数字摆正；选中或悬停时变绿。"
     * 【可能提问】Q: 为什么坐标要 Math.round？A: 变换后是 double 像素，取整到整数像素画圆更清晰，避免半像素模糊。
     */
    private void drawBadge(Graphics2D graphics, AffineTransform transform, CampusArea area) {
        Point2D label = transform.transform(new Point2D.Double(area.labelX(), area.labelY()), null);
        int diameter = getWidth() < 820 ? 21 : 25;
        int x = (int) Math.round(label.getX()) - diameter / 2;
        int y = (int) Math.round(label.getY()) - diameter / 2;
        graphics.setColor(area == selected || area == hovered ? Ui.GREEN : Ui.BLUE);
        graphics.fillOval(x, y, diameter, diameter);
        graphics.setColor(Color.WHITE);
        graphics.setStroke(new BasicStroke(1));
        graphics.drawOval(x, y, diameter, diameter);
        graphics.setFont(new Font("Segoe UI", Font.BOLD, diameter - 11));
        String number = Integer.toString(area.id());
        FontMetrics metrics = graphics.getFontMetrics();
        graphics.drawString(number, x + (diameter - metrics.stringWidth(number)) / 2,
                y + (diameter + metrics.getAscent() - metrics.getDescent()) / 2);
    }

    /**
     * 【作用】复制基础颜色并设置 alpha 透明度（0~255）。
     * 【为什么】区域轮廓/高亮需半透明叠加才能透出底图；集中创建三个常量色（OUTLINE/HOVERED/SELECTED）。
     * 【术语】alpha=32/42/72 分别是很淡/淡/较浓的填充；ARGB 中的 A 就是透明度。
     * 【展示讲法】"台上可以这样说：三种绿色深浅不同——未选中只描边、悬停浅填充、选中深填充，靠的就是 alpha 数值。"
     * 【可能提问】Q: 为什么不各处直接 new Color(r,g,b,a)？A: 集中成常量避免重复计算和颜色不一致，改样式只需一处。
     */
    private static Color translucent(Color color, int alpha) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), alpha);
    }
}
