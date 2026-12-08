/**
 * 【文件职责】程序入口：在 EDT 上启动 Swing 界面，决定数据目录（源码运行 / JAR 运行不同），
 *            首次启动时植入内置示例报告。
 * 【对应 PPT】启动页 / 架构总览页——讲清“双击 JAR 直接跑、零依赖、数据存在哪”这三件事；
 *            与第 5 页 ReportStore 衔接：Main 决定 folder，ReportStore 负责真正存文件。
 * 【核心概念】EDT（事件派发线程）、SwingUtilities.invokeLater、
 *            try-with-resources 读取 classpath 资源、System.getProperty 系统属性、
 *            user.home 数据目录、零依赖 java -jar 运行。
 */
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.io.InputStream;
import java.nio.file.Path;

/**
 * 启动类：只负责“把应用跑起来”和“数据放哪”两个决定，具体业务都在别的类里。
 * 【角色】唯一的 public 类 + main 方法入口，java -jar 运行时的起点。
 * 【设计决策】构造函数私有（private Main() {}），因为这是纯工具类，不应该被实例化。
 */
public final class Main {
    private Main() {}

    /**
     * 【作用】程序入口：把界面初始化放到 EDT 线程执行，选择数据目录，创建 ReportStore，
     *       首次运行时植入示例报告，最后显示主窗口；任何启动异常用错误对话框提示。
     * 【为什么】Swing 不是线程安全的——所有组件创建/操作必须在事件派发线程（EDT）上，
     *          否则会出现偶发的显示错乱；invokeLater 把任务排队给 EDT，而不是直接在新线程跑。
     *          数据目录区分源码运行（普通目录）和 JAR 运行（Demo 目录），保证演示机总能看到示例。
     * 【展示讲法】"台上可以这样说：main 里只做一件事——把启动交给 EDT；
     *              在 EDT 上我们先判断是 JAR 还是源码运行，决定数据目录，
     *              然后建存储、必要时放示例报告、显示窗口。
     *              为什么不用数据库？课程要求零依赖、java -jar 直接跑，
     *              真正产品化会换成 SQLite。"
     * 【可能提问】Q: 什么是 EDT？A: Swing 的事件派发线程，所有 UI 操作和事件处理都在它上面串行执行，
     *              避免多线程同时改组件；Q: invokeLater 和 invokeAndWait 区别？A: 前者异步排队立即返回，
     *              后者阻塞等待执行完，main 里通常用前者。
     *              Q: 为什么 JAR 用单独的 Demo 目录？A: 演示机可能已经装过普通版、有真实数据；
     *              单独的目录保证打开 JAR 一定能看到示例报告，不会被旧数据“淹没”。
     */
    public static void main(String[] args) {
        // 【术语】EDT（Event Dispatch Thread）：Swing 的事件派发线程，UI 的“唯一操作者”。
        // SwingUtilities.invokeLater 把后面的 lambda 排队交给 EDT 异步执行，保证组件在正确的线程创建。
        SwingUtilities.invokeLater(() -> {
            // 安装统一 UI 外观/字体/主题（详见 Ui.java）。
            Ui.installDefaults();
            // 【术语】classpath 资源：getResourceAsStream("/demo/la-tiao.report") 从打包后的 JAR 里
            // 读取内置示例文件，返回 InputStream；不是从磁盘绝对路径读。
            // try-with-resources：离开 try 块自动关闭这个流，哪怕中途出错。
            // 源码运行时若 classpath 里没有 demo 资源，demo 为 null——以此区分源码运行和 JAR 运行。
            try (InputStream demo = Main.class.getResourceAsStream("/demo/la-tiao.report")) {
                // 打包了 demo 资源 = JAR 演示版，用带 Demo 的目录；否则 = 源码运行，用普通目录。
                // 这样演示机即使已有普通版数据，JAR 也会在全新目录里启动并植入示例。
                String folderName = demo == null ? "DKU Lost and Found" : "DKU Lost and Found Demo";
                // 【术语】System.getProperty("user.home")：JVM 提供的系统属性，这里是当前用户主目录
                // （Windows 上通常 %USERPROFILE%），保证数据写到用户可写的位置而不碰程序安装目录。
                Path defaultFolder = Path.of(System.getProperty("user.home"), folderName);
                // 允许通过 JVM 参数 -Ddku.data.dir=... 覆盖默认目录（第二参数是默认值）；
                // 便于测试/换数据位置，正常双击运行走默认路径。
                Path dataFolder = Path.of(System.getProperty("dku.data.dir", defaultFolder.toString()));
                // 建存储层：ReportStore 构造函数会确保 dataFolder 存在。
                ReportStore store = new ReportStore(dataFolder);
                // 只在有 demo 资源且目录为空时植入示例（细节见 ReportStore.installDemo）。
                if (demo != null) store.installDemo(demo);
                // 创建并显示主窗口；setVisible(true) 后用户就能看到界面。
                new LostAndFoundWindow(store).setVisible(true);
            } catch (Exception error) {
                // 启动阶段任何异常都弹错误框，而不是静默失败；error.getMessage() 给用户看原因。
                JOptionPane.showMessageDialog(null, error.getMessage(), "Could not start Lost & Found",
                        JOptionPane.ERROR_MESSAGE);
            }
        });
    }
}
