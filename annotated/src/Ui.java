/**
 * 【文件职责】统一配色、字体与 Swing 控件工厂：全项目共享的蓝色主题、圆角按钮、输入框和多行文本。
 * 【展示对应 PPT】UI/视觉规范页（可一笔带过）——属于“看起来啰嗦但每个属性都有用”的基础设施，展示时不必逐行讲。
 * 【核心概念】UIManager 全局外观默认值、JLabel/JButton/JTextField/JTextArea、匿名子类重写 paintComponent、
 *             Graphics2D 抗锯齿、FlowLayout / BoxLayout、Border 复合边框、字体回退（CJK）。
 */
import javax.swing.*;
import javax.swing.border.Border;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;

/**
 * 【角色】纯静态工具/工厂类，不保存任何状态，只提供一组造控件的 static 方法。
 * 【关键设计决策】
 *   1. 私有空构造器：禁止 new Ui()，因为它是命名空间式工具，不是对象。
 *   2. 颜色/字体集中定义：改主题只动一处，所有窗口自动一致。
 *   3. 按钮、圆角面板用匿名子类重写 paintComponent 自绘，而不是图片资源——缩放不失真。
 *   4. 用户输入的文字一律按纯文本处理（label 里关掉 html），防止名字里含 <html> 时渲染异常。
 */
final class Ui {
    // 从项目官方 DKU 校园地图 logo 取的颜色样本。
    static final Color BLUE = new Color(0x073976);
    static final Color GREEN = new Color(0x0E693E);
    static final Color INK = new Color(0x102D52);
    static final Color MUTED = new Color(0x405A76);
    static final Color HEADER_TEXT = new Color(0xE5EFFA);
    static final Color PALE = new Color(0xE8F1F9);
    static final Color SURFACE = new Color(0xF4F7FC);
    static final Color LINE = new Color(0xCAD9E8);
    static final Color ERROR = new Color(0xA33D28);

    private Ui() {}

    /**
     * 【作用】在程序启动时一次性设置全局 Swing 外观默认值：统一字体、下拉框/输入框配色、提示框样式。
     * 【为什么】UIManager 的默认值影响之后创建的所有组件；在这里集中设置，避免每个控件各自写一遍样式。
     * 【展示讲法】"台上可以这样说：这是‘主题初始化’，程序一启动就调一次，之后所有控件自动长成同一个样子。"
     * 【可能提问】
     *   Q: 为什么要改 PopupFactory？
     *   A: 菜单和工具提示默认可能和滚动表单共用绘制缓冲，改成独立原生弹窗后，打开/关闭不会在表单上留下残影。
     *   Q: 那段遍历 endsWith(".font") 是在干什么？
     *   A: UIManager 里每种组件都有独立的字体键；统一替换成 Segoe UI 14，保证跨平台观感一致。
     */
    static void installDefaults() {
        // 菜单和工具提示可能盖住滚动表单：让它们用独立原生窗口，避免绘制到表单缓冲里。
        PopupFactory.setSharedInstance(new PopupFactory() {
            @Override public Popup getPopup(Component owner, Component contents, int x, int y) {
                return getPopup(owner, contents, x, y, contents instanceof JPopupMenu || contents instanceof JToolTip);
            }
        });

        // 让 Swing 控件跨平台保持一致，并使用可靠的 Windows 字体度量。
        Font font = new Font("Segoe UI", Font.PLAIN, 14);
        for (Object key : java.util.Collections.list(UIManager.getDefaults().keys())) {
            if (key.toString().endsWith(".font")) UIManager.put(key, font);
        }
        UIManager.put("ComboBox.background", Color.WHITE);
        UIManager.put("ComboBox.selectionBackground", BLUE);
        UIManager.put("ComboBox.selectionForeground", Color.WHITE);
        UIManager.put("TextField.caretForeground", INK);
        UIManager.put("TextField.selectionBackground", BLUE);
        UIManager.put("TextField.selectionForeground", Color.WHITE);
        UIManager.put("TextArea.selectionBackground", BLUE);
        UIManager.put("TextArea.selectionForeground", Color.WHITE);
        UIManager.put("ToolTip.background", Color.WHITE);
        UIManager.put("ToolTip.foreground", INK);
        UIManager.put("ToolTip.border", BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE), BorderFactory.createEmptyBorder(4, 8, 4, 8)));
    }

    /**
     * 【作用】工厂方法：造一个统一样式（字体、颜色、字体回退）的 JLabel。
     * 【为什么】文字全项目一致；关闭 HTML 解析避免用户填的“<html>”被当成标记。
     * 【展示讲法】"台上可以这样说：所有标签都从这里造，所以改字体只需改这一处。"
     * 【可能提问】
     *   Q: canDisplayUpTo 是干什么的？
     *   A: 检查当前字体能否显示整段文字；不能则退回系统无衬线字体，确保中文不显示成方框。
     */
    static JLabel label(String text, int size, int style, Color color) {
        JLabel label = new JLabel(text);
        // 用户填写的物品名是纯文本，即使以 "<html>" 开头也不当 HTML 解析。
        label.putClientProperty("html.disable", Boolean.TRUE);
        Font font = new Font("Segoe UI", style, size);
        if (text != null && font.canDisplayUpTo(text) >= 0) font = new Font(Font.SANS_SERIF, style, size);
        label.setFont(font);
        label.setForeground(color);
        return label;
    }

    /**
     * 【作用】工厂方法：造一个自绘的圆角按钮，并根据 primary/禁用/按下/悬停/聚焦切换颜色。
     * 【为什么】Swing 默认按钮是方角的；匿名子类重写 paintComponent 画圆角矩形，配合空边框/取消默认填充，
     *           做出统一的现代风格，同时保留按钮的全部交互语义。
     * 【展示讲法】"台上可以这样说：按钮好看的秘密在这里——继承 JButton 但自己画背景，
     *             状态不同颜色不同；这是 Swing 自定义的常见套路。"
     * 【可能提问】
     *   Q: 为什么要 graphics = original.create() 再 dispose()？
     *   A: 复制一份 Graphics2D 改状态（抗锯齿、颜色），画完销毁副本，不污染 Swing 传进来的原对象。
     *   Q: setContentAreaFilled(false) 为什么？
     *   A: 关掉 Swing 默认背景填充，否则会覆盖我们自绘的圆角背景。
     */
    static JButton button(String title, boolean primary) {
        JButton button = new JButton(title) {
            @Override protected void paintComponent(Graphics original) {
                Graphics2D graphics = (Graphics2D) original.create();
                antialias(graphics);
                Color fill = primary ? GREEN : PALE;
                if (!isEnabled()) fill = LINE;
                else if (getModel().isPressed()) fill = fill.darker();
                else if (getModel().isRollover()) fill = primary ? new Color(0x0B5935) : new Color(0xDCE9F5);
                graphics.setColor(fill);
                graphics.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12); // 圆角半径 12
                if (isFocusOwner()) {
                    graphics.setColor(primary ? Color.WHITE : BLUE);
                    graphics.drawRoundRect(3, 3, getWidth() - 7, getHeight() - 7, 8, 8); // 聚焦内描边
                }
                graphics.dispose();
                super.paintComponent(original); // 最后让 Swing 画文字
            }
        };
        button.setBorder(BorderFactory.createEmptyBorder(8, 13, 8, 13));
        button.setContentAreaFilled(false);
        button.setFocusPainted(false);
        button.setForeground(primary ? Color.WHITE : BLUE);
        button.setFont(new Font("Segoe UI", Font.BOLD, 14));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)); // 鼠标变成小手
        return button;
    }

    /**
     * 【作用】造一个横向 FlowLayout 行容器（左对齐、指定间距），背景透明。
     * 【为什么】工具栏、按钮组需要横向排列且融入父容器背景，透明面板最省事。
     * 【展示讲法】"台上可以这样说：row 和 column 是一对，一个横排一个竖排，是搭建小布局的积木。"
     * 【可能提问】
     *   Q: setOpaque(false) 影响什么？
     *   A: 让面板不自己画背景色，从而透出父容器颜色；否则会出现难看的默认灰色方块。
     */
    static JPanel row(int horizontalGap) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, horizontalGap, 0));
        panel.setOpaque(false);
        return panel;
    }

    /**
     * 【作用】造一个纵向 BoxLayout 容器（组件自上而下排列），背景透明。
     * 【为什么】侧边栏里的标题、卡片、详情行都是竖着排的，BoxLayout 支持组件的最大尺寸和 strut 间隔。
     * 【展示讲法】"台上可以这样说：侧边栏内容全是 column() 造的，卡片之间用 strut 撑开间距。"
     * 【可能提问】
     *   Q: BoxLayout 和 FlowLayout 区别？
     *   A: FlowLayout 像文字一样从左到右排、满了换行；BoxLayout 沿一条轴排列，这里沿 Y 轴竖排。
     */
    static JPanel column() {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        return panel;
    }

    /**
     * 【作用】造一个自绘圆角面板（实心填充指定颜色），用于搜索栏底板、地图提示条等。
     * 【为什么】和按钮一样用匿名子类自绘，保证圆角风格一致且不依赖图片资源。
     * 【展示讲法】"台上可以这样说：白底圆角小卡片就是它画的，和圆角按钮是同一套画法。"
     * 【可能提问】
     *   Q: RoundRectangle2D.Double 参数是什么？
     *   A: x、y、宽、高、横向圆角半径、纵向圆角半径；这里两个半径相同，画出来的圆角四角一致。
     */
    static JPanel surface(int radius, Color fill) {
        JPanel panel = new JPanel() {
            @Override protected void paintComponent(Graphics original) {
                Graphics2D graphics = (Graphics2D) original.create();
                antialias(graphics);
                graphics.setColor(fill);
                graphics.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), radius, radius));
                graphics.dispose();
            }
        };
        panel.setOpaque(false);
        return panel;
    }

    /**
     * 【作用】工厂方法：造一个统一样式的单行输入框 JTextField。
     * 【为什么】用逻辑 Font.SANS_SERIF 可在输入法提交中文时回退到已安装的 CJK 字体，不出现方框。
     * 【展示讲法】"台上可以这样说：搜索栏的日期框和表单的输入框都由它创建，字体和边框统一。"
     * 【可能提问】
     *   Q: columns 参数是什么意思？
     *   A: 文本框的“首选列数”，Swing 据此估算首选宽度；不是字符硬上限，用户仍能输入更多字符。
     */
    static JTextField field(int columns) {
        JTextField field = new JTextField(columns);
        // 逻辑字体在输入法提交文字时会回退到已安装的中文/日韩字体。
        field.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        field.setBorder(fieldBorder());
        field.setForeground(INK);
        return field;
    }

    /**
     * 【作用】返回统一风格的输入框边框：外圈细线 + 内边距。
     * 【为什么】单独抽成方法让 field() 和 multiline 之外需要同款边框的地方也能复用。
     * 【展示讲法】"台上可以这样说：这是输入框的‘描边’，细线加一点内边距，看起来更透气。"
     * 【可能提问】
     *   Q: CompoundBorder 是什么？
     *   A: 把一个 LineBorder 和一个 EmptyBorder 叠加：前者画可见细线，后者只占空间不画东西。
     */
    static Border fieldBorder() {
        return BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(LINE),
                BorderFactory.createEmptyBorder(7, 8, 7, 8));
    }

    /**
     * 【作用】工厂方法：造一个自动换行、按单词折行的多行文本区 JTextArea。
     * 【为什么】物品描述、联系电话等字段长度不定，必须换行；wrapStyleWord 避免在单词中间断开。
     * 【展示讲法】"台上可以这样说：详情页的字段值都是这种多行文本框，内容再长也会自动折行。"
     * 【可能提问】
     *   Q: rows=24 和 cols 参数什么意思？
     *   A: 首选显示 24 列、传入的 rows 行；实际高度由 BoxLayout 的最大尺寸控制，rows=0 表示完全按内容算。
     */
    static JTextArea multiline(String value, int rows) {
        JTextArea field = new JTextArea(value, rows, 24);
        field.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        field.setLineWrap(true);      // 到达右边界自动换行
        field.setWrapStyleWord(true); // 按单词边界换行，不切断单词
        field.setForeground(INK);
        field.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        return field;
    }

    /**
     * 【作用】给 Graphics2D 打开图形与文字抗锯齿，让圆角和文字边缘更平滑。
     * 【为什么】绘制圆角矩形和文字时，默认会有锯齿；两行 hint 是 Swing 自绘的标准起手式。
     * 【展示讲法】"台上可以这样说：抗锯齿就是让边缘不那么扎眼，自绘按钮和面板都会先调它。"
     * 【可能提问】
     *   Q: 为什么要单独抽成方法？
     *   A: 按钮和圆角面板都要用，抽出来避免重复两行；也方便以后统一调整渲染质量。
     */
    static void antialias(Graphics2D graphics) {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }
}
