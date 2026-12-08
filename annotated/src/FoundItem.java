/**
 * 文件职责：定义一条失物上报记录的数据模型，并在构造时完成校验，是不可变的数据载体。
 * 展示对应：PPT 第 2 页“数据模型”与第 3 页“输入校验”；第 4 页讲三套索引时强调
 *           索引里存的都是本 record 的同一个引用（共享不可变对象，零拷贝）。
 * 核心概念：record（不可变载体）、紧凑构造器（compact constructor）、本地电话/邮箱格式校验、
 *           IDN.toASCII（国际化域名转 punycode）、Pattern 正则预编译。
 * 【说明】源码 record 头实际声明了 8 个字段（id/type/foundAt/areaId/name/description/phone/email），
 *         另有 3 个静态校验常量（两个 Pattern 与 MAX_EMAIL_LENGTH）。
 */
import java.net.IDN;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Immutable report metadata. The photo is stored separately from metadata in memory. */
/**
 * 【角色】一条失物上报记录的不可变数据载体；ReportIndex 的三套索引里存的全是它的引用。
 * 【关键设计决策】
 *   - 用 record 而不是普通 class：编译器自动生成构造器、访问器（id()/type()/...）、equals/hashCode/toString，
 *     8 个字段一行声明完，展示时不用翻屏找样板代码。
 *   - 不可变（字段 final、无 setter）：索引与 UI 可以共享同一个引用，不必担心被别处改脏；
 *     多个容器同时读取也不需要加锁。
 *   - 校验集中在紧凑构造器里：任何创建路径（表单、读档、测试）都逃不过同一套规则。
 * 【术语】record：Java 16 正式引入的“透明载体”语法。`record Point(int x, int y)` 自动生成私有 final 字段、
 *         公开访问器 x()/y() 以及基于所有字段的 equals/hashCode/toString；字段创建后不可重新赋值。
 * 【术语】紧凑构造器：record 里不写参数列表的 `FoundItem { ... }`。编译器隐式接收所有字段并在末尾隐式赋回，
 *         可以在赋回前拦截并规范化参数（本类的 text() 就是这么做的）。
 */
record FoundItem(UUID id, ItemType type, LocalDateTime foundAt, int areaId,
                 String name, String description, String phone, String email) {
    // 【术语】Pattern 预编译：正则在类加载时编译一次，后续匹配直接复用，避免每次调用都重新解析。
    private static final Pattern LOCAL_PART = Pattern.compile("[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+"
            + "(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*");
    // 顶级后缀只接受 2-63 位字母，或 IDN 转换后的 xn-- 形式（punycode）。
    private static final Pattern DOMAIN_SUFFIX = Pattern.compile("(?i:[a-z]{2,63}|xn--[a-z0-9-]{1,59})");
    // 254 是通行的邮箱地址最大长度，两个校验入口共用同一个常量。
    private static final int MAX_EMAIL_LENGTH = 254;

    // 【术语】紧凑构造器里给参数重新赋值（如 name = text(name, ...)）是合法的：
    //        改的是即将写入 final 字段的那个值，而不是修改一个已经存在的对象。
    FoundItem {
        // 这三个字段是索引/排序的键来源（type 进 EnumMap、foundAt 进 TreeMap、id 作排序 tie-breaker），不允许为 null。
        Objects.requireNonNull(id);
        Objects.requireNonNull(type);
        Objects.requireNonNull(foundAt);
        // 区域 ID 限定 1..24，对应 CampusArea 的校区位置，进 HashMap<Integer,List> 做精确查找。
        if (areaId < 1 || areaId > 24) throw new IllegalArgumentException("Choose a campus area.");

        // text() 会 strip() 去首尾空白并做长度检查，返回规范化后的字符串再赋回字段。
        name = text(name, 100, "Name");
        description = text(description, 1500, "Description");
        phone = text(phone, 30, "Phone number");
        email = text(email, MAX_EMAIL_LENGTH, "Email address");
        // 名称必填：失物没有名字就没法在列表里辨认。
        if (name.isEmpty()) throw new IllegalArgumentException("Enter an item name.");
        // 联系方式至少填一种——这是“捡到后能否联系上失主”的底线校验。
        if (phone.isEmpty() && email.isEmpty()) {
            throw new IllegalArgumentException("Enter a phone number or email address.");
        }
        // 电话只允许数字、空格、+() .- 等符号，且去掉非数字后至少 5 位，挡住 abc 之类的输入。
        if (!phone.isEmpty() && (!phone.matches("[+0-9() .-]+") || phone.replaceAll("\\D", "").length() < 5)) {
            throw new IllegalArgumentException("Check your phone number.");
        }
        // 这一层是快速语法筛（无空白、恰好一个 @、域名至少两段）；更严格的域名检查在 validateEmailForNewReport。
        if (!email.isEmpty() && !email.matches("[^\\s@]+@[^\\s@.]+(?:\\.[^\\s@.]+)+")) {
            throw new IllegalArgumentException("Check your email address.");
        }
    }

    /**
     * 【作用】表单与存储边界上的邮箱格式校验：拒绝不合规的本地部分、域名标签和顶级后缀，
     *         合法时直接返回，不合法时抛 IllegalArgumentException。
     * 【为什么】构造器里的正则只是“粗筛”；这里用 java.net.IDN 把国际化域名转成 ASCII/punycode
     *         并启用 STD3 规则，才能正确接受中文域名、拒绝连字符位置错误的域名。
     *         它是纯本地字符串处理，不连邮件服务器、不发邮件（老师常问这一点）。
     * 【展示讲法】台上可以这样说：“邮箱校验分两层：构造器先挡明显乱写的，这个静态方法再做域名级检查。
     *             它只验证格式，不会真的发验证邮件；IDN.toASCII 让 xn-- 形式的国际化域名也能正确通过。”
     * 【可能提问】
     *   Q: 为什么不用一条正则搞定？A: 域名标签长度、连字符位置、IDN 转码规则用正则写不全且易错，
     *      交给 JDK 的 IDN 更可靠；正则只负责本地部分和顶层后缀。
     *   Q: 校验通过是不是说明邮箱真实存在？A: 不是，只说明格式合法；本项目不做真实邮件发送。
     *   Q: 为什么加载旧记录不走这里？A: 旧记录只经过构造器的粗筛，避免历史数据因规则升级而无法读入。
     * 【术语】IDN（Internationalized Domain Name，国际化域名）：IDN.toASCII("例子.中国", IDN.USE_STD3_ASCII_RULES)
     *         会转成 xn--fsqu00a.xn--fiqs8s，下游只需处理 ASCII。
     * 【术语】punycode：把 Unicode 域名编码成带 xn-- 前缀的 ASCII 形式，DNS 可直接识别。
     */
    /**
     * Checks an optional address at the form and storage boundaries. This is syntax validation
     * and never contacts a mail server. Loading older records still uses the constructor checks.
     */
    static void validateEmailForNewReport(String email) {
        if (email.isEmpty()) return;
        int at = email.indexOf('@');
        // at 是 @ 的位置：必须 > 0（本地部分非空）、<= 64（本地部分上限），且全串只能有一个 @。
        if (at <= 0 || at > 64 || at != email.lastIndexOf('@')
                || !LOCAL_PART.matcher(email.substring(0, at)).matches()) {
            throw invalidEmail();
        }

        String domain;
        try {
            // 【关键】IDN 转换放在 try 里：非法域名会抛 IllegalArgumentException，这里统一转成友好提示。
            // Also validates domain labels, including their length and where a hyphen is permitted.
            // USE_STD3_ASCII_RULES：按 DNS 规则检查允许字符与连字符位置，同时校验域名标签长度。
            domain = IDN.toASCII(email.substring(at + 1), IDN.USE_STD3_ASCII_RULES);
        } catch (IllegalArgumentException error) {
            throw invalidEmail();
        }
        // 域名必须有点（不能是 user@localhost），且点后要有后缀；总长仍受 254 限制。
        int lastDot = domain.lastIndexOf('.');
        // DOMAIN_SUFFIX 同时接受普通后缀（com/cn）和 punycode 后缀（xn--...）。
        if (lastDot <= 0 || at + 1 + domain.length() > MAX_EMAIL_LENGTH
                || !DOMAIN_SUFFIX.matcher(domain.substring(lastDot + 1)).matches()) {
            throw invalidEmail();
        }
    }

    /**
     * 【作用】统一构造邮箱校验失败的异常消息，避免三处错误分支写出不一致的文案。
     * 【为什么】示例 name@example.com 给用户具体参考，比笼统的 invalid email 更有指导性。
     * 【展示讲法】台上可以这样说：“所有邮箱错误都走这个小方法，保证三个分支的提示一模一样。”
     * 【可能提问】Q: 为什么不直接抛 String？A: Java 异常必须是 Throwable 子类，
     *              IllegalArgumentException 正好表示“参数不合法”。
     */
    private static IllegalArgumentException invalidEmail() {
        return new IllegalArgumentException("Enter a valid email address, such as name@example.com.");
    }

    /**
     * 【作用】校验单个字符串字段：null 直接失败，去首尾空白，长度不超过 limit，返回规范化结果。
     * 【为什么】多个文本字段共用同一规则，减少重复代码；strip() 比 trim() 更正确（支持 Unicode 空白）。
     * 【展示讲法】台上可以这样说：“text() 是字段校验的小工具，name、description、phone、email 都先过它一遍。”
     * 【可能提问】Q: 为什么返回新字符串而不是就地修改？A: String 本身不可变，strip() 必然产生新对象；
     *              这里把新值赋回 record 参数，紧凑构造器末尾会把它写进 final 字段。
     */
    private static String text(String value, int limit, String field) {
        String stripped = Objects.requireNonNull(value).strip();
        if (stripped.length() > limit) {
            throw new IllegalArgumentException(field + " must be at most " + limit + " characters.");
        }
        return stripped;
    }
}
