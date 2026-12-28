package io.nnnhook.hook;

import io.nnnhook.core.Anchor;
import io.nnnhook.core.Prefs;
import io.nnnhook.util.L;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedModule;

/**
 * 置顶 / 文件夹上限。两条路径，按目标版本结构自动选：
 *
 * <b>旧版（≤ v13.2.1）—— loadConfig 返回后抬 int 字段</b>
 *
 * 走过的弯路与最终结论（全部真机实测）：
 *   1. `dialog_filters_limit_default` 这类名字在 dex 里 fieldDef=0、fieldRef=0，
 *      只作为字符串 key 出现 → 它们不是字段，是配置键
 *   2. 上限持久化在目标 app 自己的 `shared_prefs/mainconfig.xml`，
 *      键名明文：`dialogFiltersLimitPremium`（实测 30）
 *   3. 直接改 XML 无效：app 每次启动都从服务端 config 重写 prefs（改完重启又变 30）
 *   4. 在 loadConfig **之前**改字段也无效：方法内部会重新从 config 赋值（1000 被打回 30）
 *
 * 所以唯一有效时机是 **loadConfig 返回之后**再抬：
 *   UI 读的是内存里的字段，不读 prefs，返回后改就能让界面按新值走。
 *
 * 字段名被替换成中文长句（如 `但是巫师三狂猎每天看四小时书`），不可硬编码，
 * 因此按**值匹配**：只有取值恰好等于上限特征值（这一版是 30）的 int 字段才被抬。
 * 该值在原包内只对应 2 个字段，误伤面极小，日志会打印具体改了哪个。
 *
 * <b>新版（v13.4.6+）—— 配置项 getter 按 key 覆写返回值</b>
 *
 * v13.4.6 把配置系统重写了：上限不再落到 MessagesController 的 int 字段，而是 `a8`
 * 持有的一组 `ql2` 配置项（key 字符串 + IntSupplier + 上下界），业务代码统一调
 * `ql2#()I` 读值。旧路径整体失效（而且 a8 在默认包，带包过滤的查询直接 0 命中）。
 * 新路径改为 hook 这个 `()I` getter：实例上的 String 字段（配置键 / prefs 键）命中
 * 目标 key 集合就抬到 {@link Anchor#LIMIT_LARGE}（只抬不降），其余配置项原样放行。
 */
public final class LimitHook {

    private static final String TAG = "NnnHook.Limit";

    private LimitHook() {}

    // ══════════════════════════════════════════════════════════════
    // 新版（v13.4.6+）：配置项 getter
    // ══════════════════════════════════════════════════════════════

    /**
     * hook 配置项 getter `ql2#()I`，按 key 抬升返回值。
     *
     * 为什么是 getter：ql2 的 `()I` 是唯一的读值入口（返回值带上下界 clamp），
     * 业务层所有上限判断都走它；命中目标 key 就返回 max(原值, LIMIT_LARGE)。
     *
     * 怎么区分是哪一项：ql2 实例上有两个实例 String 字段（配置键 / prefs 键），
     * 反射读出来跟目标 key 集合比对；不在集合里的原样返回。
     */
    public static int installEntry(XposedModule module, List<Method> getters,
                                   Set<Method> seen) {
        final Set<String> keys = effectiveEntryKeys();
        if (keys.isEmpty()) {
            L.i(TAG, "置顶/文件夹上限都已关闭，跳过");
            return 0;
        }
        int hooked = 0;
        for (Method m : getters) {
            if (m == null) continue;
            if (!seen.add(m)) continue;

            final String where = m.getDeclaringClass().getName() + "#" + m.getName();
            final Field[] keyFields = stringFieldsOf(m.getDeclaringClass());
            if (keyFields.length == 0) {
                L.w(TAG, where + " 没有实例 String 字段，没法按 key 过滤，跳过");
                continue;
            }
            // 每个 key 只打一次命中日志，避免 getter 高频调用把日志刷爆
            final Set<String> loggedKeys = ConcurrentHashMap.newKeySet();
            try {
                module.hook(m).intercept(chain -> {
                    Object ret = chain.proceed();
                    Object self = chain.getThisObject();
                    if (self != null) {
                        String key = matchKey(self, keyFields, keys);
                        if (key != null) {
                            // 只抬不降：服务端将来把某项上限抬到 1000 以上时保留原值
                            int cur = ret instanceof Integer ? (Integer) ret : 0;
                            int out = Math.max(cur, Anchor.LIMIT_LARGE);
                            if (loggedKeys.add(key)) {
                                L.i(TAG, "[" + key + "] " + cur + " -> " + out);
                            }
                            return out;
                        }
                    }
                    return ret;
                });
                hooked++;
                L.i(TAG, "hooked entry getter " + where + " · 键 " + keys.size() + " 个");
            } catch (Throwable t) {
                L.e(TAG, "hook 失败: " + where, t);
            }
        }
        return hooked;
    }

    /** 按开关拼出要抬的配置键集合。 */
    private static Set<String> effectiveEntryKeys() {
        Set<String> keys = new HashSet<>();
        if (Prefs.on(Prefs.K_PIN_LIMIT)) keys.addAll(Arrays.asList(Anchor.PIN_LIMIT_KEYS));
        if (Prefs.on(Prefs.K_FOLDER_LIMIT)) keys.addAll(Arrays.asList(Anchor.FOLDER_LIMIT_KEYS));
        return keys;
    }

    /** 配置项实例上的实例 String 字段（配置键 / prefs 键），沿继承链收集。 */
    private static Field[] stringFieldsOf(Class<?> c) {
        List<Field> out = new ArrayList<>();
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            Field[] fs;
            try {
                fs = k.getDeclaredFields();
            } catch (Throwable t) {
                break;
            }
            for (Field f : fs) {
                if (f.getType() != String.class) continue;
                if (Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    out.add(f);
                } catch (Throwable ignore) {
                    // 单个字段失败不影响其它
                }
            }
        }
        return out.toArray(new Field[0]);
    }

    /** 读实例上的 String 字段，命中目标键就返回它。 */
    private static String matchKey(Object self, Field[] fields, Set<String> keys) {
        for (Field f : fields) {
            try {
                Object v = f.get(self);
                if (v instanceof String && keys.contains(v)) return (String) v;
            } catch (Throwable ignore) {
                // 读失败按不命中处理
            }
        }
        return null;
    }

    // ══════════════════════════════════════════════════════════════
    // 旧版（≤ v13.2.1）：loadConfig 返回后抬 int 字段
    // ══════════════════════════════════════════════════════════════

    public static int install(XposedModule module, List<Method> loaders,
                              Set<Method> seen, AtomicInteger lifted) {
        final int[] featureValues = effectiveFeatureValues();
        if (featureValues.length == 0) {
            L.i(TAG, "置顶/文件夹上限都已关闭，跳过");
            return 0;
        }
        int hooked = 0;
        for (Method m : loaders) {
            if (m == null) continue;
            if (!seen.add(m)) continue;

            final String where = m.getDeclaringClass().getName() + "#" + m.getName();
            final AtomicInteger entry = new AtomicInteger();
            try {
                module.hook(m).intercept(chain -> {
                    int calls = entry.incrementAndGet();
                    if (calls <= 3) L.i(TAG, "loadConfig called #" + calls);

                    Object ret = chain.proceed();
                    Object self = chain.getThisObject();
                    if (self != null) {
                        int n = raise(self, featureValues, Anchor.LIMIT_LARGE);
                        if (n > 0) {
                            int total = lifted.addAndGet(n);
                            if (total <= 6) {
                                L.i(TAG, "raised " + n + " field(s) to "
                                        + Anchor.LIMIT_LARGE + " after " + where);
                            }
                        } else if (calls <= 3) {
                            L.i(TAG, "loadConfig 返回后没有匹配到特征值，"
                                    + "上限可能不是 30（看 mainconfig.xml 实际值）");
                        }
                    }
                    return ret;
                });
                hooked++;
                L.i(TAG, "hooked " + where);
            } catch (Throwable t) {
                L.e(TAG, "hook 失败: " + where, t);
            }
        }
        return hooked;
    }

    /**
     * 按开关挑特征值：30 → 文件夹上限，100 → 置顶上限（含文件夹内置顶）。
     * 只开一项时只抬对应那一批，另一批保持服务端原值。
     */
    private static int[] effectiveFeatureValues() {
        boolean pin = Prefs.on(Prefs.K_PIN_LIMIT);
        boolean folder = Prefs.on(Prefs.K_FOLDER_LIMIT);
        if (pin && folder) return Anchor.LIMIT_FEATURE_VALUES;
        if (pin) return new int[]{100};
        if (folder) return new int[]{30};
        return new int[0];
    }

    /** 把值恰好等于特征值的 int 字段抬到 to。 */
    private static int raise(Object target, int[] from, int to) {
        int changed = 0;
        Class<?> c = target.getClass();
        while (c != null && c != Object.class) {
            Field[] fields;
            try {
                fields = c.getDeclaredFields();
            } catch (Throwable t) {
                break;
            }
            for (Field f : fields) {
                if (f.getType() != int.class) continue;
                try {
                    f.setAccessible(true);
                    int v = f.getInt(target);
                    if (v >= to) continue;
                    boolean hit = false;
                    for (int want : from) {
                        if (v == want) {
                            hit = true;
                            break;
                        }
                    }
                    if (!hit) continue;
                    f.setInt(target, to);
                    changed++;
                    L.i(TAG, "[" + f.getName() + "] " + v + " -> " + to);
                } catch (Throwable ignore) {
                    // 单个字段失败不影响其它
                }
            }
            c = c.getSuperclass();
        }
        return changed;
    }
}
