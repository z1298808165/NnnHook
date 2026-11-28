package io.nnnhook.util;

import io.nnnhook.core.Anchor;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 字段操作工具。
 *
 * 目标 APK 里字段名也可能被混淆（premium 作为方法名 0 次，字段同样不可信），
 * 所以这里按「类型 + 名字片段」双条件定位，而不是按精确名。
 */
public final class FieldKit {

    private static final String TAG = "NnnHook.FieldKit";

    /** 认为"像会员标记"的名字片段，全小写比较。去重后保留语义最窄的几个。 */
    private static final String[] HINTS = {
            "premium", "vip", "subscri", "ispro", "paid"
    };

    /**
     * 字段查找缓存。反序列化路径上 SponsoredHook / RestrictionHook / AntiDeleteHook
     * 每个对象都要找字段，走 getDeclaredField 每次都会抛 NoSuchFieldException 再回退，
     * 在消息刷屏时是实打实的开销。字段集合在类加载后不再变化，按 Class 缓存即可。
     */
    private static final Map<Class<?>, Map<String, Optional<Field>>> FIELD_CACHE =
            new ConcurrentHashMap<>();

    private FieldKit() {}

    /**
     * 把对象上所有疑似 premium 的 boolean 字段置 true。
     *
     * 只改 boolean，不碰其它类型，避免破坏对象状态。
     * final 字段也尝试改：TL 模型里这类字段大量是 final，跳过它等于这条路径无效；
     * 反射改非 static final 实例字段在 ART 上是可行的，失败就跳过该字段。
     *
     * @return 实际被置位的字段个数，调用方用它判断这条弱路径是否真起了作用
     */
    public static int forcePremiumFlags(Object target) {
        if (target == null) return 0;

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
                if (!looksLikePremiumFlag(f)) continue;
                // static final 是编译期常量，改它没有运行时意义，直接跳
                int mod = f.getModifiers();
                if (Modifier.isStatic(mod) && Modifier.isFinal(mod)) continue;
                try {
                    f.setAccessible(true);
                    f.setBoolean(target, true);
                    changed++;
                } catch (Throwable ignore) {
                    // 单个字段失败不影响其它字段
                }
            }
            c = c.getSuperclass();
        }
        if (changed > 0) {
            L.i(TAG, "premium flags set: " + changed + " on " + target.getClass().getName());
        }
        return changed;
    }

    /**
     * 按字段名精确置 true。用于 TL 模型上名字已确认保留的字段（如 premium）。
     * 这是当前唯一可信的会员路径：字段名在目标版本实测保留原名。
     *
     * @return 是否真的写进去了
     */
    public static boolean setBooleanField(Object target, String name) {
        if (target == null || name == null) return false;
        Field f = find(target.getClass(), name);
        if (f == null) return false;
        if (f.getType() != boolean.class) return false;
        try {
            f.setAccessible(true);
            f.setBoolean(target, true);
            return true;
        } catch (Throwable t) {
            L.w(TAG, "setBooleanField(" + name + ") 失败: " + t);
            return false;
        }
    }

    /** 按 Anchor 里登记的字段名逐个尝试，命中一个即可。 */
    public static boolean setPremium(Object target, String[] names) {
        if (target == null || names == null) return false;
        for (String n : names) {
            if (setBooleanField(target, n)) return true;
        }
        // 名字全不对时退回模糊匹配（覆盖字段名被混淆的版本）
        return forcePremiumFlags(target) > 0;
    }

    private static boolean looksLikePremiumFlag(Field f) {
        if (f.getType() != boolean.class) return false;
        String n = f.getName();
        if (n == null) return false;
        String lower = n.toLowerCase(Locale.ROOT);
        for (String h : HINTS) {
            if (lower.contains(h)) return true;
        }
        return false;
    }

    /** 在类层级上按名字找字段，找不到返回 null。结果按类缓存。 */
    public static Field find(Class<?> c, String name) {
        if (c == null || name == null) return null;
        return FIELD_CACHE
                .computeIfAbsent(c, k -> new ConcurrentHashMap<>())
                .computeIfAbsent(name, n -> Optional.ofNullable(lookup(c, n)))
                .orElse(null);
    }

    private static Field lookup(Class<?> c, String name) {
        Class<?> cur = c;
        while (cur != null && cur != Object.class) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException e) {
                cur = cur.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /**
     * 把对象上的某个集合字段清空。字段可能是 final，直接对容器 clear。
     * 赞助消息与撤回更新都要做这件事，放在这里避免两份重复实现。
     *
     * @return 真的清掉了内容才返回 true
     */
    public static boolean clearCollection(Object target, String fieldName) {
        if (target == null) return false;
        Field f = find(target.getClass(), fieldName);
        if (f == null) return false;
        try {
            Object v = f.get(target);
            if (!(v instanceof Collection)) return false;
            Collection<?> c = (Collection<?>) v;
            if (c.isEmpty()) return false;
            c.clear();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

}
