package io.nnnhook.core;

/**
 * 全部锚点定义。换 Nnngram 版本时，主要改这个文件。
 *
 * 功能开关不在这里 —— 它们在 {@link Prefs}，运行期可改；这里只放"落点怎么找"。
 *
 * 设计铁律：
 *   1. 优先用"混淆动不了"的东西：TL 类的类名、字段名、TL 生成方法名
 *   2. 字符串锚点只作为补充：泛词能活，带下划线的具体词实测多半是死的
 *   3. 宁可 DISABLED，也不装一个猜出来的落点
 *
 * 实测基线（目标 APK v13.2.1-fb1b130，code 1794670784，三 dex 共 30.8 MB）：
 *
 *   usingStrings 实测命中（方法体内真引用该字符串的）：
 *     is_premium            0      ← 死
 *     premium_subscription  0      ← 死
 *     premiumPromo          0      ← 死（字符串在表里，但没有方法引用）
 *     pinned_messages       0      ← 死
 *     pin_limit             0      ← 死
 *     folder_limit          0      ← 死
 *     messages.readHistory  0      ← 死
 *     readMentions          0      ← 死
 *     updateRead            0      ← 死
 *     premium              10 个方法，其中 (boolean,0参) 只有 onFragmentCreate（生命周期方法，钉 true 会崩）
 *     pinned               45 个，全是 void
 *
 *   类/字段层实测：
 *     TLRPC$User 存在，34 个 boolean 字段名全部保留，含 premium
 *     TLRPC$User#TLdeserialize(InputSerializedData,int,boolean) 存在（全包 680 个 TLdeserialize）
 *     TLRPC$User#fromConstructor(int) 存在
 *     (TLRPC$User)->boolean 全包 15 个，名字全被替换成中文长句，无法区分哪个是会员判定
 *     UserConfig / MessagesController 类名被完全混淆（匹配 0）
 */
public final class Anchor {

    /**
     * 锚点版本。**改任何锚点都必须 +1**，否则目标端的适配缓存不会失效，
     * 用户会继续用旧落点。缓存指纹里带了这一项。
     *
     * rev11：防撤回从 1 个类扩到 2 个（补 updateDeleteChannelMessages），
     *        落点集合变了，必须让旧缓存失效。
     * rev12：上限新增 v13.4.6 配置项 getter 路径（旧 loadConfig 路径保留）。
     */
    public static final int ANCHOR_REV = 12;

    /**
     * 作用域。只列要适配的分支，官方 org.telegram.messenger 不在此列。
     */
    private static final String[] SCOPE = {
            "xyz.nextalone.nnngram",
            "xyz.nextalone.nagram",
            "tw.nekomimi.nekogram",
    };

    public static boolean supports(String pkg) {
        if (pkg == null) return false;
        for (String s : SCOPE) {
            if (s.equals(pkg)) return true;
        }
        return false;
    }

    /** 作用域包名，设置页用来找运行中的目标进程。 */
    public static String[] scope() {
        return SCOPE.clone();
    }

    // ══════════════════════════════════════════════════════════════
    // 会员：字段级落点（当前唯一可信路径）
    // ══════════════════════════════════════════════════════════════

    /** TL 用户模型。类名实测保留原名。 */
    public static final String TLRPC_USER = "org.telegram.tgnet.TLRPC$User";

    /** TL 用户详情模型。会员相关的 UI 分支大量走它。 */
    public static final String TLRPC_USER_FULL = "org.telegram.tgnet.TLRPC$UserFull";

    /**
     * 反序列化入口方法名。这两个名字是 TL 生成器产出的，实测保留。
     *
     * 注意：它们不是字符串常量，所以**不能**用 usingStrings 找，
     * 必须用 declaredClass + name 精确匹配（早期版本这里是错的）。
     */
    public static final String[] USER_DESERIALIZERS = {
            "TLdeserialize",
            "fromConstructor",
    };

    /**
     * 会员字段名。实测 TLRPC$User 的 34 个 boolean 字段名全部保留原名，
     * premium 就在其中，可以直接反射置位。
     */
    public static final String[] PREMIUM_FIELDS = {
            "premium",
    };

    /**
     * 判定方法：**读取 premium 字段的无参 boolean 方法**。
     *
     * 实测这一版全包共 46 个方法读 premium 字段，其中无参 boolean 只有 2 个
     * （`org.telegram.messenger.bj#.../0` 与 UI 层一个同名形态）——
     * 前者就是 isPremium() 这类封装，UI 的会员分支走它，而不是直接读字段。
     * 只挂字段不改判定，界面上不会出现会员标识（已在真机验证过）。
     *
     * 这条路径精确到"读这个字段的无参 boolean"，误伤面极小。
     */
    public static final boolean ENABLE_SHAPE_PREMIUM = true;

    /** 判定方法读的那个字段名。Engine 用它筛"读 premium 的无参 boolean"。 */
    public static final String PREMIUM_FIELD_READ = "premium";

    /**
     * 结构特征常量（判定方法用）。
     */
    public static final int PREMIUM_ARG_COUNT = 0;
    public static final String PREMIUM_RET_TYPE = "boolean";

    // 上限 / 已读上报没有可用的字符串锚点：这几组字符串在 dex 里全部 0 命中
    // （见类注释），所以不存在"用字符串找落点"这条路。上限改走 loadConfig 返回后
    // 抬字段，已读改走出站拦截，两者都不需要字符串匹配。

    // ══════════════════════════════════════════════════════════════
    // 广告 / 赞助
    // ══════════════════════════════════════════════════════════════

    /**
     * 赞助消息响应模型。
     *
     * 实测结构：TL_messages_sponsoredMessages 只是 constructor 子类（只有
     * &lt;init&gt; / readParams / serializeToStream），真正的字段（ArrayList messages、
     * chats、users、between_delay）和 TLdeserialize 都在**父类** messages_SponsoredMessages 上。
     * 所以锚点必须用父类名，用子类名会 0 命中。
     */
    public static final String SPONSORED_MSGS =
            "org.telegram.tgnet.TLRPC$messages_SponsoredMessages";

    // ══════════════════════════════════════════════════════════════
    // 发送层拦截（已读回执 / 在线状态 / 截图提示）
    // ══════════════════════════════════════════════════════════════
    //
    // 三个功能共用一个落点：ConnectionsManager#sendRequest(TLObject, RequestDelegate)。
    // 实测该类名保留、sendRequest 有 8 个重载、第一个参数都是 TLObject，
    // 所以按"第一个参数的类名"过滤就能精确丢掉目标请求，不用碰上层业务逻辑。

    public static final String CONNECTIONS_MANAGER = "org.telegram.tgnet.ConnectionsManager";
    public static final String SEND_REQUEST = "sendRequest";

    // 会被拦的请求类就是下面这 4 个 REQ_*；判断走 {@link #blockRequest(String)}，
    // 逐项受 {@link Prefs} 的开关控制，不再单独维护一张表（那样容易和开关脱节）。

    public static final String REQ_READ = "org.telegram.tgnet.TLRPC$TL_messages_readHistory";
    public static final String REQ_READ_CHANNEL = "org.telegram.tgnet.TLRPC$TL_channels_readHistory";
    public static final String REQ_ONLINE = "org.telegram.tgnet.tl.TL_account$updateStatus";
    public static final String REQ_SCREENSHOT =
            "org.telegram.tgnet.TLRPC$TL_messages_sendScreenshotNotification";
    public static final String REQ_TYPING = "org.telegram.tgnet.TLRPC$TL_messages_setTyping";

    // ══════════════════════════════════════════════════════════════
    // 防撤回
    // ══════════════════════════════════════════════════════════════

    /**
     * 入站删除更新。实测在 `org.telegram.tgnet.tl` 命名空间下（不是 TLRPC$），
     * 把它的 messages(id 列表) 清空，后续处理就找不到要删的 id，消息留在界面上。
     *
     * 两个都要拦：`updateDeleteMessages` 管普通会话，`updateDeleteChannelMessages`
     * 管频道/超级群 —— 只拦前者的话，频道里的撤回照样生效。
     */
    public static final String ANTI_DELETE_UPDATE =
            "org.telegram.tgnet.tl.TL_update$TL_updateDeleteMessages";

    public static final String ANTI_DELETE_CHANNEL_UPDATE =
            "org.telegram.tgnet.tl.TL_update$TL_updateDeleteChannelMessages";

    // ══════════════════════════════════════════════════════════════
    // 上限（置顶 / 文件夹）
    // ══════════════════════════════════════════════════════════════

    /**
     * 服务端下发的上限字段名。TL_config 系列字段名保留原名，
     * 读这些字段的方法就是客户端做校验的地方，把它们的结果抬高即可。
     */
    /** 抬高后的值。服务端仍有真实上限，这里只影响客户端校验与 UI 提示。 */
    public static final int LIMIT_LARGE = 1000;
    /**
     * 旧版（≤ v13.2.1）文件夹上限链路。
     *
     * 配置键 dialog_filters_limit_* → 持久化到
     * `/data/data/<pkg>/shared_prefs/mainconfig.xml` 的 `dialogFiltersLimitPremium`（实测 30）
     * → MessagesController（混淆名 s6）的 loadConfig 把它赋给某个混淆 int 字段 → UI 读字段。
     *
     * 改 XML 无效（启动被服务端 config 覆盖），改字段也无效（loadConfig 内部重赋值），
     * 唯一有效时机是 loadConfig **返回之后**再抬。
     *
     * 字段名是中文长句无法硬编码，按值匹配：只有值恰好等于 30 / 100 的 int 字段才被抬。
     * v13.4.6 起这条路整体失效（配置系统重写，见下方 LIMIT_CONFIG_KEYS）。
     */

    /**
     * 旧版上限特征值。取的是 `mainconfig.xml` 里这些键的实测值：
     *   dialogFiltersLimitPremium        = 30   → 文件夹上限
     *   savedDialogsPinnedLimitPremium   = 100  → 置顶上限（premium 档）
     *   maxFolderPinnedDialogsCountPremium = 100 → 文件夹内置顶上限
     * 值 100 在 s6 里对应十多个 int 字段，但它们全是服务端下发的上限项
     * （chatlistInvitesLimitPremium / quickRepliesLimit / savedDialogsPinnedLimit* 等），
     * 一起抬到 1000 属于同类增强，不会误伤到非上限逻辑。
     */
    public static final int[] LIMIT_FEATURE_VALUES = {30, 100};

    // ── 上限：v13.4.6+ 新配置系统 ────────────────────────────────
    //
    // 实测 v13.4.6-f08e06c 配置系统重写：上限不再落到 MessagesController（旧版 s6）
    // 的 int 字段上，而是 `a8` 持有的一组 `ql2` 配置项（key 字符串 + IntSupplier +
    // 上下界），业务代码统一调 `ql2#()I` 读值，不再有"loadConfig 返回后抬字段"的时机。
    //
    // 两个关键事实：
    //   1. `a8` 在默认包（类名无包名），带 searchPackages 的 usingStrings 查不到它 ——
    //      这是 v13.4.6 第一次适配时上限掉成 0 命中的直接原因。
    //   2. 键名仍是明文（saved_dialogs_pinned_limit_premium 等），只出现在配置初始化
    //      方法 `a8.<init>(int)` 里；顺着它的 invoke 找到返回 `ql2` 的工厂，
    //      `ql2` 只有一个 `()I` 实例方法（getter），且带 IntSupplier 字段。

    /** 定位配置初始化方法用的配置键（两个分属置顶/文件夹，任一命中即可）。 */
    public static final String[] LIMIT_CONFIG_KEYS = {
            "saved_dialogs_pinned_limit_premium",
            "dialog_filters_limit_premium",
    };

    /**
     * 置顶上限相关配置键。同时列了配置键（snake）与旧 prefs 键名（camel）：
     * ql2 实例上两个 String 字段（f24007 配置键 / f24006 prefs 键）都会拿来比对，
     * 命中任一即算。
     */
    public static final String[] PIN_LIMIT_KEYS = {
            "saved_dialogs_pinned_limit_premium",
            "saved_dialogs_pinned_limit_default",
            "dialog_filters_pinned_limit_premium",
            "dialog_filters_pinned_limit_default",
            "pinned_dialogs_count_max_premium",
            "pinned_dialogs_count_max_default",
            "savedDialogsPinnedLimitPremium",
            "savedDialogsPinnedLimitDefault",
            "dialogFiltersPinnedLimitPremium",
            "dialogFiltersPinnedLimitDefault",
            "maxPinnedDialogsCountPremium",
            "maxPinnedDialogsCountDefault",
    };

    /** 文件夹 / 分组上限相关配置键（文件夹数量 + 文件夹内会话数）。 */
    public static final String[] FOLDER_LIMIT_KEYS = {
            "dialog_filters_limit_premium",
            "dialog_filters_limit_default",
            "dialog_filters_chats_limit_premium",
            "dialog_filters_chats_limit_default",
            "dialogFiltersLimitPremium",
            "dialogFiltersLimitDefault",
            "dialogFiltersChatsLimitPremium",
            "dialogFiltersChatsLimitDefault",
    };

    /** 诊断开关：定位混淆字段用，定位完关掉。 */
    public static final boolean DIAG_LIMIT_FIELDS = false;

    // ══════════════════════════════════════════════════════════════
    // 其余功能
    // ══════════════════════════════════════════════════════════════
    //
    // 开关统一在 Prefs；这里只留落点与实测事实。

    /**
     * 频道/群组"会员专属"标记的落点说明。
     * 客户端这一半可做：清掉 restricted 标记与 restriction_reason，界面不再提示受限；
     * 内容本身是否下发由服务端账号策略决定，客户端拿不到就是拿不到。
     */

    /**
     * 受限标记所在的 TL 模型。
     * TLdeserialize 声明在**父类** TLRPC$Chat 上、返回类型也是 TLRPC$Chat，
     * 反序列化出来才是 TL_channel / TL_chat 实例（restricted 在子类字段里）。
     * 所以这里必须用父类名，用子类名会 0 命中（已实测）。
     */
    public static final String[] RESTRICTED_MODELS = {
            "org.telegram.tgnet.TLRPC$Chat",
    };

    // 语音转文字 / 翻译 / 聊天气泡没有独立开关：它们的会员限制读的就是 premium 判定，
    // 会员一解开就跟着开，单独 hook 没有额外收益。

    // ══════════════════════════════════════════════════════════════
    // 适配反馈
    // ══════════════════════════════════════════════════════════════

    // ══════════════════════════════════════════════════════════════
    // 判定工具
    // ══════════════════════════════════════════════════════════════

    /**
     * 出站拦截的唯一判定入口。每一项都受 {@link Prefs} 的开关控制，
     * 关掉的项原样放行（不再出现「常量改了但 BLOCKED_REQUESTS 还在拦」的死角）。
     */
    public static boolean blockRequest(String cls) {
        if (cls == null) return false;
        if (Prefs.on(Prefs.K_READ_RECEIPT)
                && (REQ_READ.equals(cls) || REQ_READ_CHANNEL.equals(cls))) return true;
        if (Prefs.on(Prefs.K_ONLINE_STATUS) && REQ_ONLINE.equals(cls)) return true;
        if (Prefs.on(Prefs.K_SCREENSHOT) && REQ_SCREENSHOT.equals(cls)) return true;
        if (Prefs.on(Prefs.K_TYPING) && REQ_TYPING.equals(cls)) return true;
        return false;
    }

    /** 当前生效的拦截项，供适配报告展示。 */
    public static String blockSummary() {
        StringBuilder sb = new StringBuilder();
        if (Prefs.on(Prefs.K_READ_RECEIPT)) sb.append("已读 ");
        if (Prefs.on(Prefs.K_ONLINE_STATUS)) sb.append("在线 ");
        if (Prefs.on(Prefs.K_SCREENSHOT)) sb.append("截图 ");
        if (Prefs.on(Prefs.K_TYPING)) sb.append("输入中 ");
        return sb.length() == 0 ? "无（全部放行）" : sb.toString().trim();
    }

    private Anchor() {}
}
