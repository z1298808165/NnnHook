package io.nnnhook.hook;

import io.nnnhook.core.AdaptProgress;
import io.nnnhook.core.Anchor;
import io.nnnhook.core.HookPoint;
import io.nnnhook.core.Prefs;
import io.nnnhook.core.Resolved;
import io.nnnhook.util.L;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedModule;

/**
 * hook 安装总控。
 *
 * 纪律：
 *   1. 每条 hook 独立 try，单点失败不扩散，更不把异常抛回宿主
 *   2. 全组共用一份 Method 去重表，同一方法只挂一次
 *   3. 每装完一组就把结果写进 AdaptProgress（后写覆盖 Engine 的初判）
 *   4. 开关在 {@link Prefs} 里，关掉的项**不安装**，报告里标 DISABLED
 *   5. 开关是启动时的快照 —— 改完设置要 hot reload 或重启目标 App 才生效
 */
public final class Hooks {

    private static final String TAG = "NnnHook.Hooks";

    private Hooks() {}

    public static void install(XposedModule module, Resolved r, AdaptProgress pg) {
        int total = 0;
        int fail = 0;
        Set<Method> seen = new HashSet<>();

        // ── 会员：反序列化出口改字段 + 判定方法钉 true ──────────
        pg.begin(HookPoint.PREMIUM_FIELD);
        if (!Prefs.on(Prefs.K_PREMIUM)) {
            pg.disabled(HookPoint.PREMIUM_FIELD, "设置里已关闭");
        } else if (!r.premiumFieldPresent && !r.fromCache) {
            pg.fail(HookPoint.PREMIUM_FIELD, "TLRPC$User 上没有 premium 字段");
        } else {
            AtomicInteger hits = new AtomicInteger();
            try {
                List<Method> exits = r.premiumMethods();
                List<Method> flags = r.premiumFlagMethods();
                int n = PremiumHook.install(module, exits, flags, seen, hits);
                total += n;
                if (n > 0) {
                    pg.ok(HookPoint.PREMIUM_FIELD,
                            exits.size() + " 个出口 + " + flags.size() + " 个判定"
                                    + (r.fromCache ? "（缓存）" : ""));
                } else {
                    pg.miss(HookPoint.PREMIUM_FIELD, "没有可挂的落点");
                }
            } catch (Throwable t) {
                fail++;
                pg.fail(HookPoint.PREMIUM_FIELD, String.valueOf(t));
                L.e(TAG, "PremiumHook 安装失败", t);
            }
        }

        // ── 广告 / 赞助 ────────────────────────────────────────
        pg.begin(HookPoint.SPONSORED);
        if (!Prefs.on(Prefs.K_SPONSORED)) {
            pg.disabled(HookPoint.SPONSORED, "设置里已关闭");
        } else {
            try {
                AtomicInteger cleared = new AtomicInteger();
                int n = SponsoredHook.install(module, r.sponsoredMethods(), seen, cleared);
                total += n;
                if (n > 0) {
                    pg.ok(HookPoint.SPONSORED, n + " 个落点" + (r.fromCache ? "（缓存）" : ""));
                } else {
                    pg.miss(HookPoint.SPONSORED, "没有可挂的落点");
                }
            } catch (Throwable t) {
                fail++;
                pg.fail(HookPoint.SPONSORED, String.valueOf(t));
                L.e(TAG, "SponsoredHook 安装失败", t);
            }
        }

        // ── 发送层：已读 / 在线 / 截图 / 输入中 共用 sendRequest ──
        // 四项共用一组落点，任一开着就要装；具体拦哪类由 Anchor.blockRequest 现场判断。
        List<Method> senders = r.sendRequestList();
        boolean anySend = Prefs.on(Prefs.K_READ_RECEIPT) || Prefs.on(Prefs.K_ONLINE_STATUS)
                || Prefs.on(Prefs.K_SCREENSHOT) || Prefs.on(Prefs.K_TYPING);
        pg.begin(HookPoint.READ_RECEIPT);
        pg.begin(HookPoint.ONLINE_STATUS);
        pg.begin(HookPoint.SCREENSHOT);
        pg.begin(HookPoint.TYPING);

        if (senders.isEmpty()) {
            pg.miss(HookPoint.READ_RECEIPT, "sendRequest 未命中");
            pg.miss(HookPoint.ONLINE_STATUS, "同上");
            pg.miss(HookPoint.SCREENSHOT, "同上");
            pg.miss(HookPoint.TYPING, "同上");
        } else if (!anySend) {
            String reason = "设置里四项都已关闭";
            pg.disabled(HookPoint.READ_RECEIPT, reason);
            pg.disabled(HookPoint.ONLINE_STATUS, reason);
            pg.disabled(HookPoint.SCREENSHOT, reason);
            pg.disabled(HookPoint.TYPING, reason);
        } else {
            try {
                AtomicInteger blocked = new AtomicInteger();
                int n = RequestHook.install(module, senders, seen, blocked);
                total += n;
                if (n > 0) {
                    String detail = n + " 个重载 · 拦截：" + Anchor.blockSummary()
                            + (r.fromCache ? "（缓存）" : "");
                    markSend(pg, HookPoint.READ_RECEIPT, Prefs.K_READ_RECEIPT, detail);
                    markSend(pg, HookPoint.ONLINE_STATUS, Prefs.K_ONLINE_STATUS, detail);
                    markSend(pg, HookPoint.SCREENSHOT, Prefs.K_SCREENSHOT, detail);
                    markSend(pg, HookPoint.TYPING, Prefs.K_TYPING, detail);
                } else {
                    pg.fail(HookPoint.READ_RECEIPT, "sendRequest 安装失败");
                    pg.fail(HookPoint.ONLINE_STATUS, "sendRequest 安装失败");
                    pg.fail(HookPoint.SCREENSHOT, "sendRequest 安装失败");
                    pg.fail(HookPoint.TYPING, "sendRequest 安装失败");
                }
            } catch (Throwable t) {
                fail++;
                pg.fail(HookPoint.READ_RECEIPT, String.valueOf(t));
                L.e(TAG, "RequestHook 安装失败", t);
            }
        }

        // ── 防撤回 ─────────────────────────────────────────────
        pg.begin(HookPoint.ANTI_DELETE);
        if (!Prefs.on(Prefs.K_ANTI_DELETE)) {
            pg.disabled(HookPoint.ANTI_DELETE, "设置里已关闭");
        } else {
            List<Method> antiDel = r.antiDeleteList();
            if (antiDel.isEmpty()) {
                pg.miss(HookPoint.ANTI_DELETE, "readParams 未命中");
            } else {
                try {
                    AtomicInteger blocked = new AtomicInteger();
                    int n = AntiDeleteHook.install(module, antiDel, seen, blocked);
                    total += n;
                    if (n > 0) {
                        pg.ok(HookPoint.ANTI_DELETE,
                                n + " 个 readParams" + (r.fromCache ? "（缓存）" : ""));
                    } else {
                        pg.miss(HookPoint.ANTI_DELETE, "安装失败");
                    }
                } catch (Throwable t) {
                    fail++;
                    pg.fail(HookPoint.ANTI_DELETE, String.valueOf(t));
                    L.e(TAG, "AntiDeleteHook 安装失败", t);
                }
            }
        }

        // ── 频道/群组受限标记 ──────────────────────────────────
        pg.begin(HookPoint.PREMIUM_CONTENT);
        if (!Prefs.on(Prefs.K_PREMIUM_CONTENT)) {
            pg.disabled(HookPoint.PREMIUM_CONTENT, "设置里已关闭");
        } else {
            List<Method> rs = r.restrictedList();
            if (rs.isEmpty()) {
                pg.miss(HookPoint.PREMIUM_CONTENT, "受限模型未命中");
            } else {
                try {
                    AtomicInteger cleaned = new AtomicInteger();
                    int n = RestrictionHook.install(module, rs, seen, cleaned);
                    total += n;
                    if (n > 0) {
                        pg.ok(HookPoint.PREMIUM_CONTENT,
                                n + " 个 TL 模型 · 清受限标记" + (r.fromCache ? "（缓存）" : ""));
                    } else {
                        pg.miss(HookPoint.PREMIUM_CONTENT, "安装失败");
                    }
                } catch (Throwable t) {
                    fail++;
                    pg.fail(HookPoint.PREMIUM_CONTENT, String.valueOf(t));
                    L.e(TAG, "RestrictionHook 安装失败", t);
                }
            }
        }

        // ── 上限：文件夹 + 置顶（新版走配置项 getter，旧版走 loadConfig）──
        boolean pin = Prefs.on(Prefs.K_PIN_LIMIT);
        boolean folder = Prefs.on(Prefs.K_FOLDER_LIMIT);
        pg.begin(HookPoint.FOLDER_LIMIT);
        pg.begin(HookPoint.PIN_LIMIT);
        if (!pin && !folder) {
            pg.disabled(HookPoint.PIN_LIMIT, "设置里已关闭");
            pg.disabled(HookPoint.FOLDER_LIMIT, "设置里已关闭");
        } else {
            List<Method> entries = r.limitEntries();   // v13.4.6+：ql2#()I
            List<Method> loaders = r.limitLoaders();   // ≤ v13.2.1：loadConfig
            if (entries.isEmpty() && loaders.isEmpty()) {
                pg.miss(HookPoint.FOLDER_LIMIT, "上限落点未命中");
                pg.miss(HookPoint.PIN_LIMIT, "上限落点未命中");
            } else {
                try {
                    boolean entryMode = !entries.isEmpty();
                    int n = entryMode
                            ? LimitHook.installEntry(module, entries, seen)
                            : LimitHook.install(module, loaders, seen, new AtomicInteger());
                    total += n;
                    if (n > 0) {
                        String detail = entryMode
                                ? "配置项 getter 按 key 抬到 " + Anchor.LIMIT_LARGE
                                : "loadConfig 后抬升 · "
                                        + (pin && folder ? "30/100" : pin ? "100" : "30")
                                        + " → " + Anchor.LIMIT_LARGE;
                        if (folder) pg.ok(HookPoint.FOLDER_LIMIT, detail);
                        else pg.disabled(HookPoint.FOLDER_LIMIT, "设置里已关闭");
                        if (pin) pg.ok(HookPoint.PIN_LIMIT, detail);
                        else pg.disabled(HookPoint.PIN_LIMIT, "设置里已关闭");
                    } else {
                        if (folder) pg.miss(HookPoint.FOLDER_LIMIT, "安装失败");
                        if (pin) pg.miss(HookPoint.PIN_LIMIT, "安装失败");
                    }
                } catch (Throwable t) {
                    fail++;
                    pg.fail(HookPoint.FOLDER_LIMIT, String.valueOf(t));
                    pg.fail(HookPoint.PIN_LIMIT, String.valueOf(t));
                    L.e(TAG, "LimitHook 安装失败", t);
                }
            }
        }

        L.i(TAG, "install done: total=" + total + " fail=" + fail + " prefs={" + Prefs.dump() + "}");
    }

    private static void markSend(AdaptProgress pg, HookPoint p, String key, String okDetail) {
        if (Prefs.on(key)) pg.ok(p, okDetail);
        else pg.disabled(p, "设置里已关闭");
    }
}
