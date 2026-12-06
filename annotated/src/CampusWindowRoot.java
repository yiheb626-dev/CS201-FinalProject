/**
 * 文件职责：给主窗口装一层「自绘双缓冲」——先把整帧画进 BufferedImage，再一次性贴到屏幕；
 * 专门解决 Windows 中文输入法候选框导致的重绘残影（真实 bug 修复）。
 * 展示对应：Q&A 备用；核心概念：RepaintManager、双缓冲、EDT、AffineTransform 设备坐标、
 *          光标 XOR 绘制、isPaintingOrigin、高 DPI 缩放。
 */

import javax.swing.JRootPane;
import javax.swing.RepaintManager;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.image.BufferedImage;

/**
 * 角色：主窗口的根面板（JRootPane），接管整个窗口的绘制流程。
 * 关键设计决策：
 * 【术语】RepaintManager 是 Swing 收集/合并重绘请求并分配离屏缓冲的全局管理器；双缓冲指先在内存画完整帧再一次性拷到屏幕，避免逐控件绘制的闪烁。
 * 【术语】EDT（Event Dispatch Thread，事件派发线程）是所有 Swing 绘制与事件的单一线程；自定义 RepaintManager 就在这条线程上替换默认缓冲行为。
 *   Swing 默认给每个子面板分配缓冲；这里对属于本根面板的组件返回 null，强制它们画进我们唯一的帧缓冲，消除多层缓冲叠加导致的残影。
 */
final class CampusWindowRoot extends JRootPane {
    private BufferedImage buffer;

    /**
     * 【作用】构造根面板：设为不透明、关掉 Swing 默认双缓冲、安装自定义 RepaintManager。
     * 【为什么】我们自己用 BufferedImage 做整窗双缓冲，所以关掉默认；instanceof 判断避免重复安装（重复 new 会丢失其它窗口的设置）。
     * 【术语】setDoubleBuffered(false) 关的是 JComponent 的「组件级」双缓冲；真正缓冲由 paint() 里的 buffer 提供。
     * 【展示讲法】"台上可以这样说：构造就三件事——不透明、关默认双缓冲、装自己的重绘管理器，为的是所有控件共用一块画布。"
     * 【可能提问】Q: 为什么用 instanceof 判断而不是直接 set？A: RepaintManager 是全局单例，盲目覆盖会破坏同应用其它窗口（如对话框）的默认行为。
     */
    CampusWindowRoot() {
        setOpaque(true);
        setDoubleBuffered(false);
        if (!(RepaintManager.currentManager(this) instanceof WindowRepaintManager)) {
            RepaintManager.setCurrentManager(new WindowRepaintManager());
        }
    }

    @Override protected boolean isPaintingOrigin() {
        // 【术语】isPaintingOrigin() 返回 true 表示「本容器是绘制原点」：连光标的局部重绘也从根容器走我们的缓冲，否则残影会绕开缓冲直接画到屏幕上。
        return true;
    }

    /**
     * 【作用】自定义整窗绘制：算出需重绘的设备像素区域 → 在内存缓冲画完整帧 → 一次性把脏矩形贴到屏幕。
     * 【为什么】这是修复输入法残影的关键：【术语】IME 光标用 XOR 绘制，若直接画在原生窗口上，候选框出现/消失时的局部重绘会留下擦不干净的像素；画在 BufferedImage 上再整体提交，原生表面始终干净。
     * 【术语】高 DPI：target.getTransform() 含设备像素缩放与小数原点；先按设备像素建缓冲再缩放回来，地图和文字在高清屏上才清晰。
     * 【展示讲法】"台上可以这样说：这是真实 bug 修复——中文输入法候选框曾导致残影，原因是 XOR 光标直接画在屏幕上；改成先画进内存图片再整块贴过去，问题就消失了。"
     * 【可能提问】Q: 为什么不用 Swing 默认双缓冲？A: 默认按组件分别缓冲，输入法光标与各面板的局部重绘会叠加残影；整窗单一缓冲才不会层间不一致。
     */
    @Override public void paint(Graphics graphics) {
        if (!(graphics instanceof Graphics2D target) || isPaintingForPrint()) {
            super.paint(graphics);
            return;
        }
        Rectangle region = new Rectangle(0, 0, getWidth(), getHeight());
        Rectangle clip = target.getClipBounds();
        if (clip != null) region = region.intersection(clip);
        if (region.isEmpty()) return;

        // 【术语】toDevice 是「逻辑坐标 → 设备像素」变换；createTransformedShape(region).getBounds() 得到本次重绘真正覆盖的像素矩形。
        // 若先按逻辑尺寸建位图再缩放，高分屏上地图和文字会模糊；所以直接按设备像素建缓冲，再求逆变换贴回。
        AffineTransform toDevice = target.getTransform();
        Rectangle pixels = toDevice.createTransformedShape(region).getBounds();
        // 【术语】createInverse() 求逆变换：把缓冲图片坐标映回窗口坐标，等下 drawImage 靠它把图片摆回正确位置；不可逆（如缩放为 0）就跳过本次绘制。
        if (pixels.isEmpty()) return;
        AffineTransform imageToWindow;
        try {
            imageToWindow = toDevice.createInverse();
        } catch (NoninvertibleTransformException ignored) {
            return;
        }
        imageToWindow.translate(pixels.x, pixels.y);
        // 【为什么】缓冲按需增长、只增不减：窗口变大或 DPI 变化时重建，平时复用同一块图片，避免每次重绘都分配大内存。
        if (buffer == null || buffer.getWidth() < pixels.width || buffer.getHeight() < pixels.height) {
            buffer = new BufferedImage(pixels.width, pixels.height, BufferedImage.TYPE_INT_RGB);
        }
        // 【术语】getSubimage 取缓冲中「脏矩形大小」的一块视图（不拷贝像素）；XOR 光标只在内存翻转颜色，不会擦不干净。
        BufferedImage frame = buffer.getSubimage(0, 0, pixels.width, pixels.height);

        // 【术语】IME 光标用 XOR 模式绘制（画两次即恢复原色）；把它画在内存图片上，原生窗口表面始终干净。
        // 【为什么】只提交刚重画的矩形（而非整张缓冲），避免把别处尚未更新的旧像素盖到当前面板上。
        // 【术语】staging 是内存缓冲画笔：先填背景、继承屏幕画笔的渲染提示，再经 translate + transform 把窗口坐标映进缓冲，clip 限制在脏矩形，最后 super.paint 画子树。
        Graphics2D staging = frame.createGraphics();
        try {
            staging.setColor(getContentPane().getBackground());
            staging.fillRect(0, 0, pixels.width, pixels.height);
            staging.setRenderingHints(target.getRenderingHints());
            staging.translate(-pixels.x, -pixels.y);
            staging.transform(toDevice);
            staging.clip(region);
            super.paint(staging);
        } finally {
            staging.dispose();
        }
        // 【为什么】最后一步：用 imageToWindow 逆变换把内存帧贴回屏幕，clip 限制在脏矩形；create()/dispose() 成对，不污染原画笔。
        Graphics2D screen = (Graphics2D) target.create();
        try {
            screen.clip(region);
            screen.drawImage(frame, imageToWindow, null);
        } finally {
            screen.dispose();
        }
    }

/**
     * 角色：自定义重绘管理器，只做一件事——对属于 CampusWindowRoot 的组件拒绝提供Swing 离屏缓冲，让它们直接画进我们的整窗缓冲；其它窗口仍用默认行为。
     * 【术语】getOffscreenBuffer / getVolatileOffscreenBuffer 是 RepaintManager 分配离屏图片的钩子；返回 null 表示「不给缓冲，直接画到传入的 Graphics 上」。
     * 【展示讲法】"台上可以这样说：这个内部类是 bug 修复的另一半——它让所有子面板放弃各自缓冲，统一画进我们的画布，从根上消除多层缓冲残影。"
     * 【可能提问】Q: 为什么对话框不受影响？A: SwingUtilities.getRootPane(component)判断归属，不属于 CampusWindowRoot 的走 super 默认实现，保证其它窗口正常。
     */
    private static final class WindowRepaintManager extends RepaintManager {
        // 【为什么】子面板在顶层绘制时仍可能向 Swing 要共享缓冲；
        // 本根面板已经提供缓冲，所以拒绝；对话框等其它窗口保留 Swing 默认行为。
        /**
         * 【作用】主窗口内的组件不分配普通离屏缓冲（返回 null），其它组件照旧。
         * 【为什么】多一层缓冲就多一处可能与整窗帧不同步的地方，返回 null 强制统一绘制。
         * 【展示讲法】"台上可以这样说：第一行判断是关键——属于主窗口就不给缓冲。"
         * 【可能提问】Q: 返回 null 会不会闪烁？A: 不会，整窗缓冲仍在，由 paint() 一次性提交。
         */
        @Override public Image getOffscreenBuffer(Component component, int width, int height) {
            if (SwingUtilities.getRootPane(component) instanceof CampusWindowRoot) return null;
            return super.getOffscreenBuffer(component, width, height);
        }

        /**
         * 【作用】同上，针对 volatile（可被系统随时丢弃的）离屏缓冲。
         * 【为什么】Swing 在动画等场景会请求 volatile 缓冲，也要拦住，否则仍会出现第二条绘制路径。
         * 【展示讲法】"台上可以这样说：普通和 volatile 缓冲都要挡，否则光标仍可能走另一条路径。"
         * 【可能提问】Q: volatile 缓冲是什么？A: 存在显存、可能被系统回收的图片，适合频繁刷新的动画；这里统一不用。
         */
        @Override public Image getVolatileOffscreenBuffer(Component component, int width, int height) {
            if (SwingUtilities.getRootPane(component) instanceof CampusWindowRoot) return null;
            return super.getVolatileOffscreenBuffer(component, width, height);
        }
    }
}
