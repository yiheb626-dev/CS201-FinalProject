/**
 * 【文件职责】把「数据库」换成文件系统：每条失物报告连同照片存成一个 <UUID>.report 二进制文件，
 *            并负责保存、启动时读取元数据、按需读取照片。
 * 【对应 PPT】第 5 页「没有数据库，每个报告一个 <UUID>.report 文件」——
 *            文件格式、pending 临时文件 + ATOMIC_MOVE 原子保存、写盘成功后才更新索引都由本类支撑。
 * 【核心概念】UUID 文件名、自定义二进制格式（魔数 + writeUTF + JPEG 追加）、
 *            try-with-resources、原子移动 ATOMIC_MOVE、mark/reset 预读 JPEG 头、坏文件只计数不删除。
 */
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;

/**
 * 每条报告的元数据与照片写进同一个以 UUID 命名的文件：
 * 头部依次是格式标记和元数据，尾部直接追加 JPEG 字节。
 */
final class ReportStore {
    // 【术语】魔数（magic number）：文件开头的固定标记，读文件时先核对它，
    // 0x444B5501 的 ASCII 是 D K U + 版本号 01；不匹配就说明不是本程序写的格式。
    private static final int FORMAT = 0x444B5501; // 含义：DKU 三个字母 + 格式版本号 01。
    // 【术语】UUID（通用唯一标识符）：128 位、几乎不会重复的 ID，用字符串表示形如
    // 81456755-30e2-4efa-bcb9-55537500ee82；这里用它当内置演示报告的文件名，避免和用户新增报告撞名。
    private static final UUID DEMO_ID = UUID.fromString("81456755-30e2-4efa-bcb9-55537500ee82");
    private final Path folder;

    // 【术语】record（记录类）：Java 16+ 的“数据载体”，一行声明就自动生成私有 final 字段、
    // 构造方法、getter（如 reports()、unreadableCount()）、equals/hashCode/toString。
    // 【数据结构】Loaded 把一次扫描的结果打包返回：reports 是读成功的报告列表，
    // unreadableCount 是损坏文件计数——一次读取同时带回“有效数据”和“诊断信息”。
    /**
     * 一次加载的结果：读到的报告 + 损坏文件数量。
     * 【角色】相当于 load() 的返回值包装，调用方可以据此显示“有几条记录读不出来”。
     * 【设计决策】不把坏文件混进有效列表，也不抛异常中断整个加载过程。
     */
    record Loaded(List<FoundItem> reports, int unreadableCount) {}

    /**
     * 【作用】确定数据目录并确保它存在，目录不存在时用 Files.createDirectories 递归创建。
     * 【为什么】构造成功后，后续 save/load/readPhoto 都可以假定 folder 一定可用。
     * 【展示讲法】"台上可以这样说：构造函数只做一件事——保证数据文件夹存在，
     *              这是后面所有文件操作的前提。"
     * 【可能提问】Q: 为什么不在每个方法里各自创建目录？A: 集中一次创建，避免重复检查，
     *              也防止某个方法忘记创建而报 NoSuchFileException。
     */
    ReportStore(Path folder) throws IOException {
        this.folder = Files.createDirectories(folder);
    }

    /**
     * 【作用】只在一个全新的、空的发布版数据目录里放入内置的 demo/la-tiao.report 示例报告。
     * 【为什么】演示用的 JAR 用独立目录（名字带 Demo），首次运行目录为空就能看到示例；
     *          一旦目录里已经有 *.report（哪怕只有一条用户数据），就不再覆盖、不再插入示例，
     *          避免demo 和用户真实报告混在一起。
     * 【展示讲法】"台上可以这样说：第一次打开演示版，目录是空的，我们就把打包好的示例
     *              报告原子地放进去；之后用户自己保存了报告，就不会再塞示例了。"
     * 【可能提问】Q: 为什么不直接复制到目标文件名？A: 和保存逻辑一样先写 .tmp 再 ATOMIC_MOVE，
     *              保证要么看到完整的示例文件，要么没有，不会出现半截文件。
     */
    void installDemo(InputStream demo) throws IOException {
        // 【术语】try-with-resources：try 括号里声明的资源（这里是可关闭的目录流 files）
        // 离开 try 块时会自动调用 close()，哪怕中途 return 或抛异常也不会泄漏文件句柄。
        // 【术语】DirectoryStream：Java NIO 的目录枚举器，glob 参数 "*.report" 表示只看报告文件；
        // 只要迭代器里有任意一个元素，就说明目录不空，直接返回，不种示例。
        try (var files = Files.newDirectoryStream(folder, "*.report")) {
            if (files.iterator().hasNext()) return;
        }
        // 先写到 demo-*.tmp 临时文件，准备好后再原子移动为 81456755-...report。
        Path temporary = Files.createTempFile(folder, "demo-", ".tmp");
        try {
            // 【术语】REPLACE_EXISTING：允许覆盖已存在的临时文件；【术语】ATOMIC_MOVE（原子移动）：
            // 由文件系统保证“移动”这一步不可拆分——其他程序只会看到旧的完整文件或新的完整文件，
            // 绝不会看到写了一半的报告。这里要求临时文件和目标在同一目录（同一文件系统）才能生效。
            Files.copy(demo, temporary, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temporary, pathFor(DEMO_ID), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            // 无论成功还是异常，都清理可能残留的 .tmp；移动成功后临时文件已不存在，deleteIfExists 不会报错。
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * 【作用】启动时扫描数据目录里所有 *.report 文件，只读出元数据用于建立内存索引；
     *       照片不在这里解码，等用户打开详情时再读。读坏的文件只计数，不删除、不中断。
     * 【为什么】索引要快，所以跳过可能很大的图片；单个文件损坏不应让整个程序启动失败，
     *          把坏文件留在磁盘上还保留了人工恢复的可能。
     * 【展示讲法】"台上可以这样说：打开软件时我们把每个报告的‘表头’读进内存建索引，
     *              照片先不碰；遇到读不懂的文件就跳过并计数，而不是删掉它。"
     * 【可能提问】Q: 为什么不把坏文件删掉？A: 可能是用户手动改过或磁盘出错，程序没有权限
     *              替用户决定删除；只计数并提示，数据仍留在磁盘上可恢复。
     *              Q: 为什么不顺便读照片？A: 照片可能很大，一次性全解码会拖慢启动、占用内存。
     */
    Loaded load() throws IOException {
        // 【数据结构】reports 是内存索引的“原料清单”，unreadable 是坏文件计数器。
        List<FoundItem> reports = new ArrayList<>();
        int unreadable = 0;
        // try-with-resources：目录扫描完自动关闭 DirectoryStream。
        try (var files = Files.newDirectoryStream(folder, "*.report")) {
            for (Path file : files) {
                // 每个文件单独 try-with-resources + catch：一个文件坏了不影响下一个文件。
                try (DataInputStream stream = open(file)) {
                    reports.add(readMetadata(stream, file));
                    // 三类失败都算“读不懂”：IO 错误（魔数/格式不符）、
                    // IllegalArgumentException（枚举名或 UUID 不合法）、DateTimeException（时间字符串不合法）。
                } catch (IOException | IllegalArgumentException | java.time.DateTimeException error) {
                    unreadable++; // 坏文件不删，只计数。
                }
            }
        }
        return new Loaded(reports, unreadable);
    }

    /**
     * 【作用】把一条报告和它的照片写成一个 <UUID>.report 文件：
     *       先写临时文件，全部写完并关闭后，再原子移动为正式文件名。
     * 【为什么】这是“数据安全”的核心：写入过程可能中途失败（磁盘满、程序被关掉），
     *          直接写正式文件名会留下半截文件，启动时被当成坏文件；
     *          用 .tmp 后缀让半成品被 load() 的 "*.report" 过滤掉，
     *          再用 ATOMIC_MOVE 让“完成”这个动作一步到位。
     * 【展示讲法】"台上可以这样说：保存分两步——先把完整内容写进 pending 临时文件，
     *              关流确认写完后，用原子移动把它改名为 UUID.report。
     *              所以磁盘上要么没有这条报告，要么一定是一条完整的报告。
     *              注意：本类只保证“磁盘上有完整文件”，内存索引的更新由调用方（LostAndFoundWindow.save
     *              的 SwingWorker.done）在 get() 确认写盘成功后才做——磁盘与内存永远一致。"
     * 【可能提问】Q: 为什么用临时文件？A: .tmp 不会被启动扫描当报告读；写失败留下的也是垃圾临时文件，
     *              不会污染索引。Q: 什么叫原子移动？A: 文件系统保证改名要么全做要么不做，
     *              别的程序不会看到写了一半的目标文件。Q: 为什么临时文件建在同一目录？
     *              A: ATOMIC_MOVE 通常要求同一文件系统，跨盘会失败。
     */
    void save(FoundItem item, BufferedImage photo) throws IOException {
        // 保存前再做一次邮箱校验（第一道在表单里）——防止绕过 UI 直接调用存储层时也写入非法数据。
        FoundItem.validateEmailForNewReport(item.email());
        // 已完成的文件在同一文件系统上移动就位；未写完的文件用别的扩展名，重载索引时会被忽略。
        Path temporary = Files.createTempFile(folder, "pending-", ".tmp");
        try {
            // 【术语】DataOutputStream：把基本类型按固定字节序写进流的包装类；
            // 【术语】BufferedOutputStream：先把字节攒在缓冲区再落盘，减少磁盘 IO 次数；
            // try-with-resources 会在写完（或出错）时自动 flush 并关闭底层文件。
            try (var stream = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                // 【.report 二进制格式——按顺序逐项写，读的时候必须完全对称】
                stream.writeInt(FORMAT);                    // 1) 4 字节魔数 0x444B5501（DKU+版本）。
                stream.writeUTF(item.type().name());        // 2) 类型枚举名，如 ELECTRONICS。
                stream.writeUTF(item.foundAt().toString()); // 3) 拾取时间字符串，如 2026-04-01T10:30。
                stream.writeInt(item.areaId());             // 4) 区域编号（整数，固定 4 字节）。
                stream.writeUTF(item.name());               // 5) 物品名称。
                stream.writeUTF(item.description());        // 6) 描述。
                stream.writeUTF(item.phone());              // 7) 电话（可空字符串）。
                stream.writeUTF(item.email());              // 8) 邮箱（可空字符串）。
                // 9) 照片：ImageIO.write 把 BufferedImage 编码成 JPEG 字节追加到同一个流。
                // 返回 false 表示系统没装 JPEG 编码器，主动抛异常，避免写出“没有照片”的坏文件。
                if (!ImageIO.write(photo, "jpg", stream)) throw new IOException("JPEG writer unavailable.");
            } // try-with-resources 在这里 flush + close：只有流关闭，字节才算真正写完。
            // 全部写完后才原子改名为正式的 <UUID>.report；中途任何一步失败都不会走到这里。
            Files.move(temporary, pathFor(item.id()), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            // 成功时临时文件已被移动走，deleteIfExists 什么都不做；失败时清掉残留半成品。
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * 【作用】按需读取已保存照片：用户打开报告详情时，由后台 SwingWorker 调用（见 LostAndFoundWindow.save/readPhoto 周边），
     *       跳过元数据后把后面的 JPEG 字节解码成 BufferedImage。
     * 【为什么】照片可能很大，启动时全部解码会拖慢速度、占用内存；用到时才读是最省的做法。
     * 【展示讲法】"台上可以这样说：列表里只存文字元数据，点开详情才去文件里把照片读出来，
     *              先跳过表头，剩下的字节交给 ImageIO 解码。"
     * 【可能提问】Q: 为什么要先 readMetadata 一遍？A: 文件的读写顺序必须一致，
     *              要把流的位置移到元数据之后，ImageIO.read 才会从 JPEG 头开始读；
     *              顺带校验魔数，保证文件没坏。
     */
    BufferedImage readPhoto(FoundItem item) throws IOException {
        // 【数据结构】文件名就是 UUID（见 pathFor），不需要额外的“ID→文件”映射表。
        Path file = pathFor(item.id());
        // try-with-resources：读完（或出错）自动关流，避免文件句柄泄漏。
        try (DataInputStream stream = open(file)) {
            readMetadata(stream, file); // 跳过并校验元数据，流指针停在 JPEG 字节起点。
            BufferedImage photo = ImageIO.read(stream);
            if (photo == null) throw new IOException("The item photo could not be read."); // JPEG 损坏则报错。
            return photo;
        }
    }

    /**
     * 【作用】把 UUID 映射为数据目录下的 <UUID>.report 文件名。
     * 【为什么】命名规则集中在一处，save/load/readPhoto 都用同一个约定，避免各处拼写不一致。
     * 【展示讲法】"台上可以这样说：文件名就是报告的 UUID 加 .report 后缀，
     *              所以不需要数据库，也能凭 ID 找到对应文件。"
     * 【可能提问】Q: 为什么不存一个 ID 到文件名的表？A: UUID 本身就是文件名的一部分，规则固定，直接算出来即可。
     */
    private Path pathFor(UUID id) { return folder.resolve(id + ".report"); }

    /**
     * 【作用】打开一个报告文件，包上缓冲流和 DataInputStream 后返回。
     * 【为什么】BufferedInputStream 减少磁盘读取次数；DataInputStream 提供 readInt/readUTF，
     *          与 save() 里的 DataOutputStream.writeInt/writeUTF 一一对应。
     * 【展示讲法】"台上可以这样说：读文件和写用的流是配对的——DataOutputStream 写，DataInputStream 读。"
     * 【可能提问】Q: try-with-resources 在哪里？A: 在调用方 load()/readPhoto() 的 try 括号里，
     *              它们负责关闭这里返回的流。
     */
    private static DataInputStream open(Path file) throws IOException {
        InputStream input = Files.newInputStream(file);
        return new DataInputStream(new BufferedInputStream(input));
    }

    /**
     * 【作用】按 save() 写入的相反顺序，从流里读出一个 FoundItem 元数据对象；
     *       并预读 2 个字节确认后面确实跟着 JPEG 照片，然后把流退回去。
     * 【为什么】读取顺序必须和保存顺序严格一一对应，这是自定义二进制格式的铁律；
     *          mark/read/reset 是“只看不消费”的技巧，既检查了照片存在，又不影响后面 ImageIO.read。
     * 【展示讲法】"台上可以这样说：读文件就是写文件的逆过程——先校验魔数，
     *              按同样的顺序把字段读回来；再用 mark/reset 偷看 JPEG 头 0xFF 0xD8，
     *              确认有照片后把指针退回原处。"
     * 【可能提问】Q: 为什么读出的时间用 LocalDateTime.parse？A: save() 用 toString() 写，
     *              parse() 是它的逆操作；日期不含时区，保持校园墙上时间的语义。
     *              Q: 为什么不用 DataInputStream.readUTF 读照片？A: 照片是原始字节，
     *              前面 8 项才是 writeUTF 写的带长度字符串，两者不能混用。
     */
    private static FoundItem readMetadata(DataInputStream stream, Path file) throws IOException {
        // 第一关：核对 4 字节魔数，不匹配说明不是本程序写的格式（或已损坏）。
        if (stream.readInt() != FORMAT) throw new IOException("Unknown report file format.");
        // ID 不从文件内容读，而是从文件名 "<UUID>.report" 里截取——文件名本身就是主键。
        String fileName = file.getFileName().toString();
        UUID id = UUID.fromString(fileName.substring(0, fileName.length() - ".report".length()));
        // 读的顺序必须和 save() 里写的顺序同步；改格式时两处要一起改。
        FoundItem item = new FoundItem(id, ItemType.valueOf(stream.readUTF()), LocalDateTime.parse(stream.readUTF()),
                stream.readInt(), stream.readUTF(), stream.readUTF(), stream.readUTF(), stream.readUTF());
        // 启动时检测“报告缺照片”，但不去解码每张图片：JPEG 文件头固定是 0xFF 0xD8。
        // 【术语】mark(readlimit)/reset()：在流上打一个书签，偷看若干字节后 reset 回到书签处，
        // 这样 ImageIO.read 仍能从 JPEG 头开始读；这里只需要看 2 个字节。
        stream.mark(2);
        // 0xFF 0xD8 是 JPEG 的起始标志（SOI）；缺了它说明照片字段为空或文件损坏。
        if (stream.read() != 0xFF || stream.read() != 0xD8) throw new EOFException("Missing JPEG photo.");
        stream.reset(); // 退回到 mark 处，照片字节原封不动留给后续读取。
        return item;
    }
}
