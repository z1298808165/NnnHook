package io.nnnhook;

import android.app.Application;

import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;
import io.nnnhook.util.L;

/**
 * 模块 App 侧入口。
 *
 * 现代 Xposed API 下，模块 App 与框架之间靠 libxposed service 通信：
 * 应用一启动，框架就把 service binder 递过来，之后模块 App 才能读写
 * remote preferences（目标进程用 XposedModule#getRemotePreferences 读同一份）。
 *
 * 监听必须在 Application 里注册 —— 设置页可能比 binder 先起来，
 * 所以这里还留了一个"就绪后回调"的队列给它。
 */
public final class NnnApp extends Application {

    private static final String TAG = "NnnHook.App";

    private static volatile XposedService service;
    private static final List<Runnable> PENDING = new ArrayList<>();

    @Override
    public void onCreate() {
        super.onCreate();
        bind();
    }

    /** 重新注册一次监听，设置页的重试按钮用。 */
    public static void bind() {
        try {
            XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
                @Override
                public void onServiceBind(XposedService s) {
                    service = s;
                    L.i(TAG, "service bound: " + s.getFrameworkName() + " " + s.getFrameworkVersion());
                    firePending();
                }

                @Override
                public void onServiceDied(XposedService s) {
                    service = null;
                    L.w(TAG, "service died");
                }
            });
        } catch (Throwable t) {
            L.e(TAG, "registerListener 失败", t);
        }
    }

    /** 当前 service；未连接时返回 null。 */
    public static XposedService service() {
        return service;
    }

    /** service 就绪后执行；已就绪则立即执行。 */
    public static void whenReady(Runnable r) {
        synchronized (PENDING) {
            if (service == null) {
                PENDING.add(r);
                return;
            }
        }
        r.run();
    }

    private static void firePending() {
        List<Runnable> run;
        synchronized (PENDING) {
            run = new ArrayList<>(PENDING);
            PENDING.clear();
        }
        for (Runnable r : run) {
            try {
                r.run();
            } catch (Throwable t) {
                L.e(TAG, "pending task 失败", t);
            }
        }
    }
}
