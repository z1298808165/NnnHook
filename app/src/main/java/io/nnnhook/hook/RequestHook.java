package io.nnnhook.hook;

import io.nnnhook.core.Anchor;
import io.nnnhook.util.L;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedModule;

/**
 * 发送层拦截：已读回执 / 在线状态 / 截图提示。
 *
 * 三个功能共用一个落点 `ConnectionsManager#sendRequest(...)`：
 * hook 住所有重载，第一个参数是目标请求类就直接返回 0（不发送）。
 * 这样不用碰上层业务（readMessages / updateOnlineStatus 这些类名全被混淆）。
 *
 * 为什么安全：sendRequest 的第一个参数在 8 个重载里都是 TLObject，
 * 用类名精确匹配，只丢开关打开的那几类请求，其余原样 proceed。
 *
 * 注意：判断入口是 Anchor#blockRequest，逐项受 ENABLE_* 控制。
 * 已读回执默认关闭 —— 丢弃 readHistory 会让本机置读、服务器记未读，
 * 多设备之间的已读状态必然不同步（服务端靠 updateReadHistoryInbox 下发）。
 */
public final class RequestHook {

    private static final String TAG = "NnnHook.Request";

    private RequestHook() {}

    public static int install(XposedModule module, List<Method> senders,
                              Set<Method> seen, AtomicInteger blocked) {
        int hooked = 0;
        AtomicBoolean unknownWarn = new AtomicBoolean();
        for (Method m : senders) {
            if (m == null) continue;
            if (!seen.add(m)) continue;
            if (m.getParameterTypes().length == 0) continue;

            final Class<?> rt = m.getReturnType();
            final boolean returnsInt = rt == int.class;
            final boolean returnsVoid = rt == void.class;
            final String where = m.getDeclaringClass().getName() + "#" + m.getName()
                    + "/" + m.getParameterCount();
            try {
                module.hook(m).intercept(chain -> {
                    Object req = null;
                    try {
                        req = chain.getArg(0);
                    } catch (Throwable ignore) {
                        // 参数类型不匹配就当作不拦
                    }
                    if (req != null && Anchor.blockRequest(req.getClass().getName())) {
                        if (!returnsInt && !returnsVoid) {
                            // 既不是 int 也不是 void：返回值没法安全伪造（可能是 boolean/对象），
                            // 宁可放行也不要给宿主塞一个 null 出去。
                            if (unknownWarn.compareAndSet(false, true)) {
                                L.w(TAG, "不拦 " + req.getClass().getSimpleName()
                                        + "：sendRequest 返回 " + rt.getName() + " @ " + where);
                            }
                            return chain.proceed();
                        }
                        int n = blocked.incrementAndGet();
                        if (n <= 6) {
                            L.i(TAG, "dropped " + req.getClass().getSimpleName() + " via " + where);
                        }
                        return returnsInt ? 0 : null;
                    }
                    return chain.proceed();
                });
                hooked++;
                L.i(TAG, "hooked " + where);
            } catch (Throwable t) {
                L.e(TAG, "hook 失败: " + where, t);
            }
        }
        return hooked;
    }
}
