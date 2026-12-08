import java.awt.Graphics2D;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadataNode;

/**
 * 文件职责：从 JPEG 的 EXIF 元数据里读出照片的「朝向」，并用图像变换把像素旋正；这是 V2 的 bug1 修复。
 * 展示对应：PPT 第 6 页「V2 修复」——bug1：手机拍的照片方向错乱（EXIF Orientation 标签 0x0112
 *           标了旋转，但直接显示没应用，必须按 8 种方向旋正）。
 * 核心概念：
 *   -【术语】EXIF：JPEG 文件里夹带的拍摄元数据；其中 Orientation 标签 0x0112 用 1~8 记录相机朝向。
 *   -【术语】APP1 / 0xE1：JPEG 的元数据段，EXIF 就藏在这里；Java 把它暴露为 "unknown" 标记。
 *   -【术语】大端 / 小端字节序：多字节整数在文件里「高位在前还是低位在前」；EXIF 用 II(0x4949)=小端、MM(0x4d4d)=大端。
 *   -【术语】AffineTransform / AffineTransformOp：用矩阵描述平移、旋转、翻转等 2D 几何变换。
 *   -【术语】BufferedImage / Graphics2D：内存位图与它的绘图画笔，旋正结果是一张新的 RGB 位图。
 *   -【数据结构】手工解析的二进制布局：TIFF 头 → IFD（条目目录）→ 每个条目 12 字节。
 */
/** 工具类：EXIF 的读取与旋转都是静态无状态操作，私有构造禁止实例化。 */
final class JpegOrientation {
    /** Java ImageIO 原生 JPEG 元数据的格式名，用于确认 reader 返回的树结构可解析。 */
    private static final String JPEG_METADATA = "javax_imageio_jpeg_image_1.0";
    /** EXIF 段开头的 6 字节签名："Exif\0\0"，确认这确实是 EXIF 而不是别的 APP1 内容（如 XMP）。 */
    private static final byte[] EXIF_PREFIX = {'E', 'x', 'i', 'f', 0, 0};
    /** Orientation 标签号 0x0112——EXIF 标准里专门记录朝向的那个字段。 */
    private static final int ORIENTATION_TAG = 0x0112;
    /** TIFF 数据类型 SHORT（2 字节无符号短整型），Orientation 值的类型。 */
    private static final int TIFF_SHORT = 3;
    /** IFD 中每个条目固定 12 字节：标签(2)+类型(2)+数量(4)+值/偏移(4)。 */
    private static final int IFD_ENTRY_BYTES = 12;

    /** 私有空构造：工具类不对外实例化。 */
    private JpegOrientation() {}

    /**
     * 【作用】从 ImageReader 的 JPEG 元数据中找出 EXIF APP1 段，交给 readExif 解析出 1~8 的朝向值；
     *         找不到、格式不对或读取失败时一律返回 1（正常朝向）。
     * 【为什么】元数据是「可选」的：不是每张 JPEG 都有 EXIF，有的 APP1 装的是 XMP 而非 EXIF。
     *           所以对任何异常情况都降级为 1，绝不因为读元数据失败而让图片无法导入（健壮性优先）。
     * 【展示讲法】"台上可以这样说：第一步我们问 ImageIO 要 JPEG 的元数据树，从里面找 APP1 标记。
     *             Java 把 APP1 这种段叫 unknown marker，编号 225。APP1 里也可能是 XMP，不是 EXIF，
     *             所以我们检查它是否以 'Exif\0\0' 开头。只有确认是 EXIF 才去解析朝向，其他情况默认朝上。"
     * 【可能提问】Q: 元数据读不出来怎么办？A: 捕获 IOException 后返回 1，让解码器正常读像素——
     *             图片能显示比方向完美更重要。Q: 为什么判断 225？A: 225 十进制就是 0xE1，即 JPEG 的 APP1 段标记。
     */
    static int read(ImageReader reader) {
        try {
            var metadata = reader.getImageMetadata(0);
            // 元数据为空或不是原生 JPEG 格式，直接认为「正常朝向」。
            if (metadata == null || !JPEG_METADATA.equals(metadata.getNativeMetadataFormatName())) return 1;
            // getAsTree 把元数据变成可遍历的节点树。
            var root = (IIOMetadataNode) metadata.getAsTree(JPEG_METADATA);
            var markers = root.getElementsByTagName("unknown");
            for (int i = 0; i < markers.getLength(); i++) {
                var marker = (IIOMetadataNode) markers.item(i);
                // Java 把 JPEG APP1 (0xE1) 段暴露为 unknown 标记；APP1 也可能装 XMP，需再验 EXIF 签名。
                if ("225".equals(marker.getAttribute("MarkerTag")) && marker.getUserObject() instanceof byte[] data
                        && data.length >= EXIF_PREFIX.length + 8
                        // 只比较前 6 字节 "Exif\0\0"，后面还有 TIFF 头，所以长度至少要 6+8。
                        && Arrays.equals(data, 0, EXIF_PREFIX.length, EXIF_PREFIX, 0, EXIF_PREFIX.length)) {
                    return readExif(data);
                }
            }
        } catch (IOException ignored) {
            // 元数据是可选的：读失败就当没有方向信息，让解码器决定像素是否可读。
        }
        return 1;
    }

    /**
     * 【作用】手工解析 EXIF 里的 TIFF 结构，找到 Orientation 标签并读出它的值（1~8）。
     * 【为什么】JDK 的元数据树不一定把 Orientation 直接暴露成字段，所以按 EXIF/TIFF 二进制规范手工解析：
     *           先读字节序 → 验证 TIFF 头 → 遍历 IFD 条目。全程做边界检查，损坏的元数据也不会越界崩溃。
     * 【展示讲法】"台上可以这样说：EXIF 数据本质是一段小端或大端编码的二进制。先看开头两个字节是 II 还是 MM，
     *             决定按小端还是大端读整数——这是本题最微妙的点，测试里专门用两种字节序各测一遍 8 个方向。
     *             然后校验魔数 42，跳到 IFD 目录，每条 12 字节，找标签 0x0112、类型是 SHORT、数量为 1，
     *             读出的值在 1~8 之间才采纳。"
     * 【可能提问】Q: 为什么要判断字节序？A: 不同厂商写入的 EXIF 可能用大端或小端，同一个字节序列按错字节序读出的数字完全不同。
     *              Q: 42 是什么？A: TIFF 格式的固定魔数，用于确认这真是 TIFF 头。
     *              Q: count 为什么用 toUnsignedInt？A: 条目数是无符号 short，Java 的 short 有符号，直接读可能是负数。
     */
    private static int readExif(byte[] data) {
        // EXIF 中所有偏移量都相对于紧跟在 "Exif\0\0" 签名之后的 TIFF 头，所以切成子缓冲区再解析。
        ByteBuffer tiff = ByteBuffer.wrap(data, EXIF_PREFIX.length, data.length - EXIF_PREFIX.length).slice();
        //【术语】ByteBuffer.order：设置多字节整数的字节序；0x4949("II") 小端，0x4d4d("MM") 大端。
        switch (tiff.getShort(0)) {
            case 0x4949 -> tiff.order(ByteOrder.LITTLE_ENDIAN);
            case 0x4d4d -> tiff.order(ByteOrder.BIG_ENDIAN);
            default -> { return 1; }
        }
        // TIFF 头布局：0-1 字节序，2-3 魔数 42，4-7 第一个 IFD 相对头部的偏移。
        int offset = tiff.getInt(4);
        // 验证魔数 42 与 IFD 偏移合法性（至少 8，且留得下 2 字节条目计数）。
        if (tiff.getShort(2) != 42 || offset < 8 || offset > tiff.limit() - 2) return 1;
        // IFD 开头 2 字节是条目数量，用无符号读取。
        int count = Short.toUnsignedInt(tiff.getShort(offset));
        int firstEntry = offset + 2;
        // 边界检查：声称的条目数不能超过缓冲区实际能容纳的 12 字节条目数。
        if (count > (tiff.limit() - firstEntry) / IFD_ENTRY_BYTES) return 1;
        //【数据结构】逐个遍历 12 字节的 IFD 条目：标签(2)+类型(2)+数量(4)+值(4)。
        for (int i = 0; i < count; i++) {
            int entry = firstEntry + i * IFD_ENTRY_BYTES;
            // 命中条件：标签是 Orientation、类型是 SHORT、数量为 1。
            if (tiff.getShort(entry) == ORIENTATION_TAG && tiff.getShort(entry + 2) == TIFF_SHORT
                    && tiff.getInt(entry + 4) == 1) {
                int value = tiff.getShort(entry + 8);
                // 只接受合法范围 1~8，其余视为「正常朝向」。
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    /**
     * 【作用】按 EXIF 的 1~8 方向，用 2D 仿射变换生成一张旋正后的新 BufferedImage；方向 1 原样返回。
     * 【为什么】JPEG 里的像素本身是「歪着存的」，Orientation 只是告诉查看器该怎么转；很多查看器/JPEG 库
     *           不自动应用它，所以我们在保存前把变换「烘焙」进像素——这样任何地方看都正。
     * 【展示讲法】"台上可以这样说：8 个方向对应 8 种仿射变换：2/3/4 是镜像和 180 度；
     *             5~8 会交换宽高，所以新建画布时宽高要对调。用 Graphics2D 带 transform 画一次，
     *             就得到一张真正旋正的新图。这里的关键是方向 5~8 宽高互换，测试 8 方向×2 字节序就覆盖了这个。"
     * 【可能提问】Q: AffineTransform 那 6 个数字什么意思？A: 是 2×3 变换矩阵的六个分量 m00,m10,m01,m11,m02,m12，
     *             描述「怎么把原坐标映射成新坐标」；比如 case 6 的 (0,1,-1,0,height,0) 就是顺时针旋转 90 度并平移。
     *              Q: 为什么方向 1 直接返回？A: 它是正常朝向，无需变换，也避免不必要的像素复制。
     */
    static BufferedImage apply(BufferedImage image, int orientation) {
        if (orientation == 1) return image;
        int width = image.getWidth();
        int height = image.getHeight();
        //【术语】AffineTransform：6 个数 (m00,m10,m01,m11,m02,m12) 描述平移/旋转/翻转的坐标变换矩阵；
        // 每种 EXIF 方向对应一个变换，把「歪着存的像素」映射到「正着看的位置」。
        AffineTransform transform = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0); // 水平翻转。
            case 3 -> new AffineTransform(-1, 0, 0, -1, width, height); // 旋转 180 度。
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, height); // 垂直翻转。
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0); // 沿主对角线转置。
            case 6 -> new AffineTransform(0, 1, -1, 0, height, 0); // 顺时针旋转 90 度。
            case 7 -> new AffineTransform(0, -1, -1, 0, height, width); // 沿副对角线镜像。
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, width); // 逆时针旋转 90 度。
            default -> throw new IllegalArgumentException("Invalid EXIF orientation: " + orientation);
        };
        // 方向 5~8 是 90/270 度旋转及其镜像，会交换宽高；1~4 不交换。
        boolean swapsAxes = orientation >= 5;
        // 新建结果画布：若交换了宽高，画布尺寸也要对调。
        BufferedImage upright = new BufferedImage(swapsAxes ? height : width, swapsAxes ? width : height,
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = upright.createGraphics();
        try {
            // 用带变换的画笔把原图绘制到新画布，一次完成旋正。
            graphics.drawImage(image, transform, null);
        } finally {
            graphics.dispose();
        }
        return upright;
    }
}
