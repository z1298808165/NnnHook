package io.nnnhook;

import io.nnnhook.core.AdaptCache;
import io.nnnhook.core.AdaptProgress;
import io.nnnhook.core.Anchor;
import io.nnnhook.core.Engine;
import io.nnnhook.core.HookPoint;
import io.nnnhook.core.Prefs;
import io.nnnhook.core.Resolved;
import io.nnnhook.hook.Hooks;
import io.nnnhook.ui.AdaptDialog;
import io.nnnhook.util.L;
import io.nnnhook.util.TypeNames;

import android.content.Context;

import androidx.annotation.NonNull;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * API 102 模块入口。
 *
 * 一次适配的完整流程：
 *
 *   1. 取指纹（目标 versionCode + lastUpdateTime + 模块 versionCode + Anchor.ANCHOR_REV）
 *   2. 指纹命中缓存 → 直接把落点标识反射成 Method，装 hook，跳过 DexKit（最慢的一步）
 *   3. 指纹不命中 → DexKit 重新识别，结束后把落点标识写回缓存
 *   4. 首个 Activity 起来时弹适配报告（AdaptDialog）
 *
 * 什么时候必须重新适配：
 *   - 目标 app 换版（versionCode / lastUpdateTime 变）
 *   - 模块换版（versionCode 变）
 *   - 锚点改了（ANCHOR_REV 必须手动 +1）
 *   - 缓存里的落点反射全部失败（类/方法被删）→ 自动回退到重新识别
 */
public final class Entry extends XposedModule {

    static final String TAG = "NnnHook.Entry";

    private final AdaptProgress progress = new AdaptProgress();

    /** 本进程是否已装过 hook。模块实例每进程一个，进程内装一次就够。 */
    private volatile boolean installed;

    /**
     * 待写入的缓存。onPackageLoaded 阶段 Application 还没创建，
     * appContext() 返回 null，指纹算不出来；把落点留到 onPackageReady 落盘。
     */
    private volatile String pendingPkg;
    private volatile List<String> pendingSpecs;

    /** 上一次适配的包与 ClassLoader。热重载后要靠它们重装 hook。 */
    private volatile String lastPkg;
    private volatile ClassLoader lastCl;

    @Override
    public void onModuleLoaded(@NonNull XposedModuleInterface.ModuleLoadedParam param) {
        L.i(TAG, "onModuleLoaded api=" + getApiVersion()
                + " framework=" + getFrameworkName()
                + " verCode=" + getFrameworkVersionCode()
                + " process=" + param.getProcessName()
                + " systemServer=" + param.isSystemServer());
    }

    @Override
    public void onPackageLoaded(@NonNull XposedModuleInterface.PackageLoadedParam param) {
        if (!Anchor.supports(param.getPackageName())) return;
        adapt(param.getPackageName(), param.getDefaultClassLoader(),
                "loaded", param.isFirstPackage(), true);
    }

    @Override
    public void onPackageReady(@NonNull XposedModuleInterface.PackageReadyParam param) {
        if (!Anchor.supports(param.getPackageName())) return;
        if (installed) {
            // 已经装完了，这个阶段只为把没写成的缓存补上
            flushCache();
            return;
        }
        adapt(param.getPackageName(), param.getClassLoader(), "ready", param.isFirstPackage(), true);
    }

    @Override
    public boolean onHotReloading(@NonNull XposedModuleInterface.HotReloadingParam param) {
        L.i(TAG, "onHotReloading, old handles will be dropped");
        installed = false;
        // 旧 hook 会被框架丢弃，弹窗挂载点也要复位，否则下次适配不会弹
        AdaptDialog.reset();
        // 框架可能换一个新实例来做重载，lastPkg 会是 null；用 App context 兜底。
        String pkg = lastPkg;
        if (pkg == null) {
            Context ctx = appContext();
            if (ctx != null) pkg = ctx.getPackageName();
        }
        if (pkg == null || !Anchor.supports(pkg)) {
            L.w(TAG, "onHotReloading 拿不到目标包名，拒绝重载（保持旧 hook）");
            return false;
        }
        // 把包名塞进状态下发给 onHotReloaded，跨实例也能拿到
        param.setSavedInstanceState(pkg);
        return true;
    }

    /**
     * 热重载完成。
     *
     * 框架只调用这一个回调，**不会**重走 onPackageLoaded/onPackageReady，
     * 旧 hook 又已经被丢掉了 —— 所以必须在这里自己重装，否则热重载之后
     * 所有功能会静默失效（这是最容易踩的坑，别省这段）。
     */
    @Override
    public void onHotReloaded(@NonNull XposedModuleInterface.HotReloadedParam param) {
        Object saved = param.getSavedInstanceState();
        String pkg = saved instanceof String ? (String) saved : lastPkg;

        ClassLoader cl = lastCl;
        if (cl == null) {
            Context ctx = appContext();
            if (ctx != null) {
                if (pkg == null) pkg = ctx.getPackageName();
                cl = ctx.getClassLoader();
            }
        }
        if (pkg == null || cl == null) {
            L.w(TAG, "onHotReloaded 但拿不到 pkg/ClassLoader，跳过重装");
            return;
        }
        L.i(TAG, "onHotReloaded, reinstalling for " + pkg);
        try {
            // 不弹适配窗：热重载是用户主动点的开关，不需要再看一遍报告
            adapt(pkg, cl, "hotreload", false, false);
        } catch (Throwable t) {
            L.e(TAG, "热重载后重装失败", t);
        }
    }

    // ══════════════════════════════════════════════════════════════

    /**
     * 读模块 App 写下的开关。
     *
     * 走 LSPosed 的 remote preferences：模块 App 侧用 XposedService 写同一份，
     * 目标进程用 getRemotePreferences 只读。拿不到（框架没给、key 不存在）就用默认值，
     * 绝不让配置问题把 hook 装崩。
     */
    private void loadPrefs() {
        try {
            Prefs.load(getRemotePreferences(Prefs.GROUP));
            L.i(TAG, "prefs: " + Prefs.dump());
        } catch (Throwable t) {
            Prefs.load(null);
            L.w(TAG, "读不到 remote preferences，用默认值: " + t);
        }
    }

    /** 适配报告弹窗是否允许。开关在设置里，默认开。 */
    private void attachDialog(boolean show) {
        if (show && Prefs.on(Prefs.K_ADAPT_DIALOG)) {
            AdaptDialog.attach(this, progress);
        } else {
            L.i(TAG, "适配报告弹窗已关闭，结果只写日志");
        }
    }

    private void adapt(String pkg, ClassLoader cl, String phase, boolean firstPackage,
                       boolean showDialog) {
        L.i(TAG, "target hit: " + pkg + " phase=" + phase + " first=" + firstPackage);
        lastPkg = pkg;
        lastCl = cl;
        // 开关快照要在装 hook 之前就位：Hooks 全程读 Prefs
        loadPrefs();
        progress.reset(pkg);

        // 用 system context 取 PackageManager（app context 这一阶段还没创建）；
        // 缓存文件按包名直接定位，目标进程读自己的 /data/data 是合法的。
        Context sys = systemContext();
        String fp = AdaptCache.fingerprint(sys, pkg);
        java.io.File cacheFile = AdaptCache.fileFor(pkg);
        List<String> cached = AdaptCache.load(fp, cacheFile);

        if (cached != null && !cached.isEmpty()) {
            Resolved r = fromCache(pkg, cl, cached);
            if (!r.isEmpty()) {
                markCacheHit(r);
                Hooks.install(this, r, progress);
                installed = true;
                progress.log();
                // 缓存命中说明这一版已经适配过：不再弹窗，只留日志。
                // 弹窗只在"需要重新适配"（首次/换版/改锚点/缓存失效）时出现。
                L.i(TAG, "缓存命中，跳过适配弹窗");
                return;
            }
            L.w(TAG, "缓存落点全部失效（类或方法被删），回退到重新识别");
            AdaptCache.clear(pkg);
        }

        try {
            Resolved r = Engine.forTarget(pkg, cl).resolve(progress);
            if (r.isEmpty()) {
                L.w(TAG, phase + " 阶段没有可信落点，模块保持 inert");
                progress.log();
                attachDialog(showDialog);
                return;
            }
            Hooks.install(this, r, progress);
            installed = true;
            progress.log();

            List<String> specs = specsOf(r);
            if (fp != null && cacheFile != null) {
                AdaptCache.save(fp, cacheFile, specs);
            } else {
                pendingPkg = pkg;
                pendingSpecs = specs;
                L.i(TAG, "缓存路径不可用，留到 onPackageReady 再写");
            }
            attachDialog(showDialog);
        } catch (Throwable t) {
            // 识别期异常不允许打断宿主进程启动
            L.e(TAG, "bootstrap failed at " + phase, t);
        }
    }

    /** onPackageReady 阶段补写缓存。 */
    private void flushCache() {
        List<String> specs = pendingSpecs;
        String pkg = pendingPkg;
        if (specs == null || pkg == null) return;

        Context sys = systemContext();
        String fp = AdaptCache.fingerprint(sys, pkg);
        java.io.File f = AdaptCache.fileFor(pkg);
        if (fp == null || f == null) {
            L.w(TAG, "ready 阶段缓存路径仍不可用，本进程不写缓存");
            return;
        }
        AdaptCache.save(fp, f, specs);
        pendingSpecs = null;
        pendingPkg = null;
    }

    /** 缓存 → Resolved：把落点标识反射回 Method，不建 DexKit 桥。 */
    private static Resolved fromCache(String pkg, ClassLoader cl, List<String> specs) {
        Resolved r = new Resolved(pkg, cl);
        for (String s : specs) {
            int i = s.indexOf('|');
            if (i <= 0) continue;
            String kind = s.substring(0, i);
            Method m = TypeNames.toMethod(s.substring(i + 1), cl);
            if (m == null) {
                L.w(TAG, "缓存落点已失效: " + s);
                continue;
            }
            if ("premium".equals(kind)) {
                r.premiumHooks.add(m);
            } else if ("premium.flag".equals(kind)) {
                r.premiumFlagHooks.add(m);
            } else if ("sponsored".equals(kind)) {
                r.sponsoredHooks.add(m);
            } else if ("send".equals(kind)) {
                r.sendRequestHooks.add(m);
            } else if ("delete".equals(kind)) {
                r.antiDeleteHooks.add(m);
            } else if ("loader".equals(kind)) {
                r.limitLoaderHooks.add(m);
            } else if ("limit".equals(kind)) {
                r.limitEntryHooks.add(m);
            } else if ("restrict".equals(kind)) {
                r.restrictedHooks.add(m);
            }
        }
        r.fromCache = true;
        r.premiumFieldPresent = !r.premiumHooks.isEmpty();
        return r;
    }

    /** Resolved → 落点标识行（写缓存用）。 */
    private static List<String> specsOf(Resolved r) {
        List<String> out = new ArrayList<>();
        for (org.luckypray.dexkit.result.MethodData d : r.userDeserializers) {
            out.add("premium|" + TypeNames.spec(
                    d.getClassName(), d.getName(), d.getParamTypeNames()));
        }
        for (org.luckypray.dexkit.result.MethodData d : r.premiumFlagData) {
            out.add("premium.flag|" + TypeNames.spec(
                    d.getClassName(), d.getName(), d.getParamTypeNames()));
        }
        for (org.luckypray.dexkit.result.MethodData d : r.sponsoredDeserializers) {
            out.add("sponsored|" + TypeNames.spec(
                    d.getClassName(), d.getName(), d.getParamTypeNames()));
        }
        for (org.luckypray.dexkit.result.MethodData d : r.sendRequests) {
            out.add("send|" + TypeNames.spec(
                    d.getClassName(), d.getName(), d.getParamTypeNames()));
        }
        for (org.luckypray.dexkit.result.MethodData d : r.antiDeleteMethods) {
            out.add("delete|" + TypeNames.spec(
                    d.getClassName(), d.getName(), d.getParamTypeNames()));
        }
        for (org.luckypray.dexkit.result.MethodData d : r.restrictedMethods) {
            out.add("restrict|" + TypeNames.spec(
                    d.getClassName(), d.getName(), d.getParamTypeNames()));
        }
        for (org.luckypray.dexkit.result.MethodData d : r.limitLoaderMethods) {
            out.add("loader|" + TypeNames.spec(
                    d.getClassName(), d.getName(), d.getParamTypeNames()));
        }
        for (org.luckypray.dexkit.result.MethodData d : r.limitEntryMethods) {
            out.add("limit|" + TypeNames.spec(
                    d.getClassName(), d.getName(), d.getParamTypeNames()));
        }
        return out;
    }

    /** 缓存命中时，把不参与探测的点标成明确状态，避免进度条停在 PENDING。 */
    private void markCacheHit(Resolved r) {
        progress.target(r.pkg, -1);
        progress.begin(HookPoint.BRIDGE);
        progress.ok(HookPoint.BRIDGE, "缓存命中，跳过建桥");
        progress.begin(HookPoint.PREMIUM_DESER);
        progress.ok(HookPoint.PREMIUM_DESER,
                r.premiumHooks.size() + " 出口 + " + r.premiumFlagHooks.size()
                        + " 判定（缓存）");
        boolean send = !r.sendRequestHooks.isEmpty();
        boolean del = !r.antiDeleteHooks.isEmpty();
        boolean limit = !r.limitLoaderHooks.isEmpty() || !r.limitEntryHooks.isEmpty();

        for (HookPoint p : HookPoint.values()) {
            if (p == HookPoint.BRIDGE || p == HookPoint.PREMIUM_DESER) continue;
            // 下面这些由 Hooks.install 写真实结果
            if (p == HookPoint.PREMIUM_FIELD) continue;
            if (p == HookPoint.SPONSORED && Prefs.on(Prefs.K_SPONSORED)) continue;
            if (send && (p == HookPoint.READ_RECEIPT || p == HookPoint.ONLINE_STATUS
                    || p == HookPoint.SCREENSHOT || p == HookPoint.TYPING)) continue;
            if (del && p == HookPoint.ANTI_DELETE) continue;
            if (limit && (p == HookPoint.PIN_LIMIT || p == HookPoint.FOLDER_LIMIT)) continue;
            if (!r.restrictedHooks.isEmpty() && p == HookPoint.PREMIUM_CONTENT) continue;
            // 这三项不看落点、只看会员开关，交给 markMemberLinked 统一标
            if (p == HookPoint.TRANSCRIBE || p == HookPoint.TRANSLATE
                    || p == HookPoint.BUBBLES) continue;
            progress.disabled(p, "缓存模式，未重新探测");
        }
        Engine.markMemberLinked(progress);
    }

    @android.annotation.SuppressLint("PrivateApi")
    private static Context appContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable t) {
            L.w(TAG, "拿不到 Application context: " + t);
            return null;
        }
    }

    /**
     * system context。onPackageLoaded 阶段 Application 还没创建，但
     * ActivityThread 已经有了 system context，拿它只为访问 PackageManager
     * 查目标版本（算缓存指纹），不用于文件路径。
     */
    @android.annotation.SuppressLint("PrivateApi")
    private static Context systemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            Object ctx = at.getMethod("getSystemContext").invoke(thread);
            return ctx instanceof Context ? (Context) ctx : null;
        } catch (Throwable t) {
            L.w(TAG, "拿不到 system context: " + t);
            return null;
        }
    }
}
