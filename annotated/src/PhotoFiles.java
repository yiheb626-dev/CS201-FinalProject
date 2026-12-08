import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;

/**
 * 文件职责：把用户选择的照片文件安全地解码成一张「大小受限、方向正确」的内存图片，供本地保存与预览使用。
 * 展示对应：PPT 第 6 页「V2 修复」——bug2（按文件内容嗅探格式，拒绝改后缀名的假图片）与
 *           「长边 >1400 等比缩小、原图不动」规则；bug1（EXIF 方向）在本文件只负责读取，真正旋转在 JpegOrientation。
 * 核心概念：
 *   -【术语】ImageIO：Java 标准库的图片读写入口，能根据「文件内容」自动挑选解码器（ImageReader），
 *     而不是相信文件扩展名——这正是防「改后缀骗过程序」的第一道关。
 *   -【术语】BufferedImage：内存中的一张位图（像素矩阵），后续缩放、旋转、显示都以它为载体。
 *   -【术语】降采样（subsampling）：解码时就隔像素取点，先得到一张小图，减少内存占用。
 *   -【术语】Graphics2D 插值：把小图画到目标尺寸时如何「补像素」，BICUBIC（双三次）比最近邻平滑。
 *   - 可滚动/可缩放的展示窗口在 PhotoViewer，本类只产出图片，不碰界面。
 */
/** 工具类：无状态，只提供静态图片处理方法。 */
final class PhotoFiles {
    /** 私有空构造：禁止 new，工具类只通过类名调用静态方法。 */
    private PhotoFiles() {}

    /**
     * 【作用】导入一张照片：先卡 30MB 文件大小，再按「文件内容」确认它真是 JPEG/PNG，
     *         解码时降采样并等比缩放到长边 ≤1400，最后按 EXIF 方向旋正后返回。
     * 【为什么】三道防线按「代价从低到高」排列：看文件大小（不读内容）→ 嗅探格式（少量读取）→
     *           解码（最费内存）。把最便宜的检查放最前面，恶意/超大文件尽早被挡掉；原图文件始终不动。
     * 【展示讲法】"台上可以这样说：这是我们的照片导入流水线。第一步先看文件大小，超过 30MB 直接拒；
     *             第二步不信后缀名，让 ImageIO 根据文件内容挑解码器，是两个真实格式才继续；
     *             第三步解码时就降采样，再缩到长边 1400 以内；最后一步把手机拍歪的照片按 EXIF 方向旋正。
     *             整个流程只读原文件，绝不修改它。"
     * 【可能提问】Q: 为什么只接受 JPEG 和 PNG？A: 手机照片基本都是 JPEG，截图是 PNG；GIF/BMP 测试里应被拒绝，
     *             限制格式能缩小攻击面，也让后续「透明 PNG 铺白底存 JPEG」有确定行为。
     *              Q: 30MB 和 30000 像素两道限制重复吗？A: 不重复：前者管磁盘文件大小，后者管像素尺寸，
     *              防止「压缩率极高的图片」解码后占用巨量内存。
     */
    static BufferedImage importPhoto(Path path) throws IOException {
        // 第一道关：文件大小 > 30MiB 直接拒绝（1024*1024，MiB 不是 MB）。
        if (Files.size(path) > 30L * 1024 * 1024) {
            throw new IOException("Choose an image under 30 MB.");
        }
        //【术语】ImageIO.createImageInputStream：把文件包装成「可随机读的图片输入流」。
        // try-with-resources：无论成功失败，离开代码块都会自动关闭输入流。
        try (var input = ImageIO.createImageInputStream(path.toFile())) {
            if (input == null) throw new IOException("Could not open the image.");
            //【术语】ImageIO.getImageReaders：让 Java 读取文件头「嗅探」真实格式，返回能解码它的 reader。
            // 这是 bug2 的核心——只改后缀名的 GIF/BMP 会被识破，因为内容签名不匹配。
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Choose a JPEG or PNG photo.");
            var reader = readers.next();
            try {
                // 第二道关：再核对解码器自报的格式名，只放行 JPEG 或 PNG。
                String format = reader.getFormatName();
                boolean jpeg = "JPEG".equalsIgnoreCase(format);
                if (!jpeg && !"PNG".equalsIgnoreCase(format)) throw new IOException("Choose a JPEG or PNG photo.");
                // 让 reader 绑定输入流；第三个参数 !jpeg 表示 PNG 时缓存元数据（用于安全读取），JPEG 时不缓存。
                reader.setInput(input, false, !jpeg);
                //【数据结构】reader 把图像当作「第 0 帧」序列访问；这里取长边用于缩放与降采样计算。
                int largest = Math.max(reader.getWidth(0), reader.getHeight(0));
                // 第二道关补充：像素尺寸上限，防止超高分辨率图片解码时爆内存。
                if (largest > 30_000) throw new IOException("Choose a smaller image.");
                // 第三道关取方向：只有 JPEG 可能带 EXIF，PNG 直接给默认值 1（正常朝向）。
                int orientation = jpeg ? JpegOrientation.read(reader) : 1;
                // 降采样：长边 >1400 时解码器隔 largest/1400 个像素取一个，先得到「预览级」小图，省堆内存。
                // 再交给 fit() 做精确等比缩放，两步配合避免一次性解码出超大 BufferedImage。
                int subsampling = Math.max(1, largest / 1400);
                ImageReadParam read = reader.getDefaultReadParam();
                read.setSourceSubsampling(subsampling, subsampling, 0, 0);
                BufferedImage resized = fit(reader.read(0, read), 1400, 1400);
                // 最后旋正：orientation=1 时原样返回；否则按 EXIF 的 8 种方向做仿射变换（bug1 的修复落地）。
                return JpegOrientation.apply(resized, orientation);
            } finally {
                // reader 可能持有本地资源，必须显式释放。
                reader.dispose();
            }
        }
    }

    /**
     * 【作用】把图片等比缩放到长、宽都不超过给定上限；不放大（scale 最大 1）；用白色背景铺底，
     *         使带透明通道的 PNG 扁平化成适合保存为 JPEG 的不透明图。
     * 【为什么】等比（宽高同乘一个 scale）保证不变形；min(1.0, ...) 保证小图不被硬拉大；
     *           JPEG 不支持透明，若不铺白底透明区域会变成黑色或花屏，白色符合证件照直觉。
     * 【展示讲法】"台上可以这样说：fit 做的是等比缩放：先算宽高两个方向缩放比例，取小的那个，
     *             并且不超过 1 倍，这样图片不会变形也不会被放大。我们新建一张 RGB 图片，
     *             先刷白底，再把原画上去——这样透明 PNG 存成 JPEG 就不会发黑。
     *             这里的双三次插值让缩小后的图更平滑，也是老师常问的点。"
     * 【可能提问】Q: TYPE_INT_RGB 是什么？A: 每个像素用 int 存 RGB 三通道、没有 alpha 透明通道，
     *             正好是 JPEG 需要的「不透明」格式。Q: 为什么不放大到刚好 1400？A: 需求是「超过才缩小」，
     *             小图放大只会模糊，没有意义。
     */
    /** 【术语】BufferedImage.TYPE_INT_RGB：每像素 32 位 int，低 24 位存 RGB，无透明度——JPEG 的标准载体。 */
    static BufferedImage fit(BufferedImage image, int maxWidth, int maxHeight) {
        // 等比缩放比例：宽、高两个候选比例取较小者，且上限为 1（不放大）。
        double scale = Math.min(1.0, Math.min((double) maxWidth / image.getWidth(),
                (double) maxHeight / image.getHeight()));
        // 四舍五入算目标尺寸，Math.max(1, ...) 防止极端情况下出现 0 像素。
        int width = Math.max(1, (int) Math.round(scale * image.getWidth()));
        int height = Math.max(1, (int) Math.round(scale * image.getHeight()));
        BufferedImage fitted = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        //【术语】Graphics2D：Java 2D 的绘图「画笔」，createGraphics() 拿到它才能在 BufferedImage 上画。
        Graphics2D graphics = fitted.createGraphics();
        graphics.setColor(Color.WHITE);
        // 整张画布刷白：这一步把透明区域变成白色，解决 PNG 透明像素在 JPEG 里发黑的问题。
        graphics.fillRect(0, 0, width, height);
        //【术语】插值（interpolation）：缩放时如何在目标像素间「猜色」；BICUBIC 双三次插值更平滑。
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        // 把原图绘制到目标尺寸，完成缩放；null 表示不需要 ImageObserver 回调。
        graphics.drawImage(image, 0, 0, width, height, null);
        // 画笔是系统资源，用完必须 dispose 释放。
        graphics.dispose();
        return fitted;
    }
}
