package io.nnnhook.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import android.content.SharedPreferences;

/**
 * 运行期功能开关。
 *
 * 存储用 LSPosed 的 remote preferences：
 *   - 模块 App 侧写：`XposedService#getRemotePreferences("nnnhook")`
 *   - 目标进程侧读：`XposedModule#getRemotePreferences("nnnhook")`
 * 同一份数据，两进程看到的内容一致。
 *
 * 目标进程只在安装 hook 时 load 一次，成为一份不可变快照 —— 所以开关改动必须
 * 走一次 hot reload（或重启目标 App）才会生效。这是刻意的：hook 安装期判断比
 * 每次调用都查 prefs 更省，也不会出现"装了一半"的中间态。
 *
 * 键名直接对齐 {@link HookPoint#code}，日志、适配报告、设置界面引用同一批字符串。
 */
public final class Prefs {

    /** remote preferences 的分组名，两进程必须一致。 */
    public static final String GROUP = "nnnhook";

    // ── 键 ────────────────────────────────────────────────────────
    // 前 10 个直接引用 HookPoint#code，避免"两处字符串各写一遍、改一处忘另一处"
    public static final String K_PREMIUM = HookPoint.PREMIUM_FIELD.code;
    public static final String K_PREMIUM_CONTENT = HookPoint.PREMIUM_CONTENT.code;
    public static final String K_SPONSORED = HookPoint.SPONSORED.code;
    public static final String K_ANTI_DELETE = HookPoint.ANTI_DELETE.code;
    public static final String K_PIN_LIMIT = HookPoint.PIN_LIMIT.code;
    public static final String K_FOLDER_LIMIT = HookPoint.FOLDER_LIMIT.code;
    public static final String K_READ_RECEIPT = HookPoint.READ_RECEIPT.code;
    public static final String K_ONLINE_STATUS = HookPoint.ONLINE_STATUS.code;
    public static final String K_SCREENSHOT = HookPoint.SCREENSHOT.code;
    public static final String K_TYPING = HookPoint.TYPING.code;

    /** 不是 hook 落点，只是一条 UI 行为，单独命名。 */
    public static final String K_ADAPT_DIALOG = "adapt_dialog";

    /**
     * 分组名，只用于设置界面分区。
     */
    public static final class Group {
        public static final String MEMBER = "会员与内容";
        public static final String PRIVACY = "隐私上报";
        public static final String LIMIT = "上限";
        public static final String OTHER = "其他";

        private Group() {}
    }

    /** 设置界面的一项。summary 直接写"打开后会发生什么 / 代价是什么"。 */
    public static final class Item {
        public final String key;
        public final String title;
        public final String summary;
        public final String group;
        public final boolean def;

        Item(String key, String title, String summary, String group, boolean def) {
            this.key = key;
            this.title = title;
            this.summary = summary;
            this.group = group;
            this.def = def;
        }
    }

    /**
     * 全部开关，顺序即界面顺序。
     *
     * 默认值取"不会把用户坑到"的那一侧：
     *   - read_receipt 默认关：开着就断多设备已读同步，这是服务端权威数据
     *   - online_status 默认关：拦了之后服务器认为设备常在线，影响 push 与最后在线
     *   - typing 默认关：与上面同理，属于可观测行为，按需开
     */
    public static final List<Item> ITEMS;

    static {
        List<Item> list = new ArrayList<>();
        list.add(new Item(K_PREMIUM, "会员解锁",
                "把 TLRPC$User.premium 置 true，UI 的会员分支跟着开。仅客户端，不改协议。",
                Group.MEMBER, true));
        list.add(new Item(K_PREMIUM_CONTENT, "受限内容解锁",
                "清掉频道/群组的 restricted 与 restriction_reason 标记。内容是否下发仍由服务端决定。",
                Group.MEMBER, true));
        list.add(new Item(K_SPONSORED, "隐藏赞助消息",
                "清空 messages.sponsoredMessages 的结果列表，频道里不再插入赞助位。",
                Group.MEMBER, true));
        list.add(new Item(K_ANTI_DELETE, "防撤回",
                "入站 updateDeleteMessages / updateDeleteChannelMessages 清空 id 列表，消息留在界面。",
                Group.MEMBER, true));

        list.add(new Item(K_READ_RECEIPT, "已读回执拦截",
                "开着：对方看不到你已读，但你的多设备已读同步会断（本机置读、服务器记未读）。"
                        + "要隐藏已读又想同步，用 Telegram 自带的隐私设置。",
                Group.PRIVACY, false));
        list.add(new Item(K_ONLINE_STATUS, "在线状态拦截",
                "开着：不发送 account.updateStatus，对方看不到你的在线/最后在线。"
                        + "代价是服务器认为你长期在线，可能影响 push 投递。",
                Group.PRIVACY, false));
        list.add(new Item(K_SCREENSHOT, "截图提示拦截",
                "不走 messages.sendScreenshotNotification，对方收不到截图提示。",
                Group.PRIVACY, true));
        list.add(new Item(K_TYPING, "输入中拦截",
                "不发送 messages.setTyping，对方看不到\"正在输入\"。",
                Group.PRIVACY, false));

        list.add(new Item(K_PIN_LIMIT, "置顶上限",
                "把置顶上限（premium 100 / 默认 5，文件夹内置顶 10/5）抬到 1000。"
                        + "旧版改 loadConfig 后的字段，v13.4.6+ 改配置项读取。服务端仍有真实上限。",
                Group.LIMIT, true));
        list.add(new Item(K_FOLDER_LIMIT, "文件夹上限",
                "把文件夹数量上限（premium 30 / 默认 10）与文件夹内会话上限抬到 1000。",
                Group.LIMIT, true));

        list.add(new Item(K_ADAPT_DIALOG, "适配报告弹窗",
                "首次适配或目标换版时，在目标 App 里弹一张落点清单。关掉只写日志。",
                Group.OTHER, true));

        ITEMS = Collections.unmodifiableList(list);
    }

    private static final Map<String, Boolean> DEFAULTS;

    static {
        Map<String, Boolean> m = new LinkedHashMap<>();
        for (Item it : ITEMS) m.put(it.key, it.def);
        DEFAULTS = Collections.unmodifiableMap(m);
    }

    /** 目标进程内的快照。未 load 时一律返回默认值。 */
    private static volatile Map<String, Boolean> snapshot = Collections.emptyMap();

    private Prefs() {}

    /** 目标进程启动时调一次。sp 为 null 表示框架没给，保持默认值。 */
    public static void load(SharedPreferences sp) {
        Map<String, Boolean> m = new LinkedHashMap<>(DEFAULTS);
        if (sp != null) {
            try {
                // getAll() 会拷贝整份配置，循环里别反复调
                Map<String, ?> all = sp.getAll();
                for (String key : DEFAULTS.keySet()) {
                    Object v = all.get(key);
                    if (v instanceof Boolean) m.put(key, (Boolean) v);
                }
            } catch (Throwable ignore) {
                // 读不到就保持默认值
            }
        }
        snapshot = Collections.unmodifiableMap(m);
    }

    public static boolean on(String key) {
        Boolean v = snapshot.get(key);
        return v != null ? v : Boolean.TRUE.equals(DEFAULTS.get(key));
    }

    /** 当前快照的可读形式，写日志用。 */
    public static String dump() {
        StringBuilder sb = new StringBuilder(snapshot.isEmpty() ? "defaults: " : "");
        for (String key : DEFAULTS.keySet()) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(key).append('=').append(on(key) ? 'Y' : 'N');
        }
        return sb.toString();
    }
}
