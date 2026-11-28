package io.nnnhook.ui;

import io.nnnhook.NnnApp;
import io.nnnhook.core.Anchor;
import io.nnnhook.core.Prefs;
import io.nnnhook.util.L;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.service.HookedTarget;
import io.github.libxposed.service.HotReloadResult;
import io.github.libxposed.service.XposedService;

/**
 * 功能开关页。
 *
 * 写入路径：XposedService#getRemotePreferences("nnnhook") → LSPosed 数据库
 * 读取路径：目标进程里 XposedModule#getRemotePreferences("nnnhook")
 *
 * 开关动完就尝试一次 hot reload：框架会丢掉旧 hook 重新走模块入口，
 * 目标进程重新读一次快照。热重载不可用（目标没运行 / 框架不支持）时
 * 退化成"下次冷启动生效"，页面上会写清楚。
 */
public final class SettingsActivity extends Activity {

    private static final String TAG = "NnnHook.Settings";

    private final Handler ui = new Handler(Looper.getMainLooper());

    /** 连续拨开关时合并成一次热重载，避免框架那边排队打架。 */
    private final Runnable reloadTask = this::hotReload;

    private LinearLayout list;
    private TextView status;
    private SharedPreferences sp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(build());
        NnnApp.whenReady(this::onServiceReady);
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ── 界面 ─────────────────────────────────────────────────────

    private ScrollView build() {
        int pad = dp(16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("功能开关");
        title.setTextSize(20f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("改动会尝试热重载到运行中的目标 App；热重载失败则下次启动生效。");
        hint.setTextSize(12f);
        hint.setPadding(0, dp(6), 0, dp(6));
        root.addView(hint);

        status = new TextView(this);
        status.setTextSize(13f);
        status.setPadding(0, dp(4), 0, dp(10));
        root.addView(status);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);

        Button rebind = new Button(this);
        rebind.setText("重新检测 LSPosed 服务");
        rebind.setOnClickListener(v -> {
            NnnApp.bind();
            ui.postDelayed(this::refreshStatus, 300);
        });
        root.addView(rebind);

        Button open = new Button(this);
        open.setText("打开 Nnngram");
        open.setOnClickListener(v -> openTarget());
        root.addView(open);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        return sv;
    }

    private void onServiceReady() {
        ui.post(() -> {
            // service 可能比界面晚到，界面已经退了就别再动 view
            if (isFinishing() || isDestroyed()) return;
            refreshStatus();
            renderSwitches();
        });
    }

    private void refreshStatus() {
        if (status == null) return;
        XposedService svc = NnnApp.service();
        if (svc == null) {
            status.setText("○ LSPosed 服务未连接 —— 开关暂时不可用。"
                    + "\n确认模块在 LSPosed 里已启用，然后点下面的「重新检测」。");
            return;
        }
        String fw = svc.getFrameworkName() + " " + svc.getFrameworkVersion();
        StringBuilder sb = new StringBuilder("● 已连接 ").append(fw);
        List<String> names = new ArrayList<>();
        try {
            for (HookedTarget t : svc.getRunningTargets()) {
                names.add(t.getProcessName());
            }
        } catch (Throwable ignore) {
            // 目标列表拿不到不影响开关读写
        }
        sb.append("\n作用域：").append(String.join(", ", Anchor.scope()));
        sb.append("\n运行中：").append(names.isEmpty() ? "无（改动下次启动生效）"
                : String.join(", ", names));
        status.setText(sb.toString());
    }

    /** 按 Prefs.ITEMS 渲染，分组标题跟着组名变。 */
    private void renderSwitches() {
        list.removeAllViews();
        XposedService svc = NnnApp.service();
        if (svc == null) return;

        try {
            sp = svc.getRemotePreferences(Prefs.GROUP);
        } catch (Throwable t) {
            status.setText("读取配置失败：" + t);
            return;
        }

        String group = null;
        for (Prefs.Item it : Prefs.ITEMS) {
            if (!it.group.equals(group)) {
                group = it.group;
                list.addView(groupHeader(group));
            }
            list.addView(row(it, sp.getBoolean(it.key, it.def)));
        }
    }

    private TextView groupHeader(String name) {
        TextView tv = new TextView(this);
        tv.setText(name);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(14), 0, dp(4));
        return tv;
    }

    private LinearLayout row(Prefs.Item it, boolean checked) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        text.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(it.title);
        title.setTextSize(15f);
        text.addView(title);

        TextView summary = new TextView(this);
        summary.setText(it.summary);
        summary.setTextSize(12f);
        summary.setPadding(0, dp(2), dp(8), 0);
        text.addView(summary);

        row.addView(text);

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((v, isChecked) -> {
            if (sp == null) return;
            try {
                sp.edit().putBoolean(it.key, isChecked).apply();
                L.i(TAG, "set " + it.key + "=" + isChecked);
            } catch (Throwable t) {
                toast("写入失败：" + t);
                return;
            }
            ui.removeCallbacks(reloadTask);
            ui.postDelayed(reloadTask, 400);
            if (Prefs.K_READ_RECEIPT.equals(it.key) && isChecked) {
                toast("已读拦截会切断多设备已读同步。要隐藏已读又保持同步，"
                        + "用 Telegram 自带的隐私设置。");
            }
        });
        row.addView(sw);
        return row;
    }

    // ── 热重载 ───────────────────────────────────────────────────

    private void hotReload() {
        XposedService svc = NnnApp.service();
        if (svc == null) return;
        List<HookedTarget> targets = new ArrayList<>();
        try {
            for (HookedTarget t : svc.getRunningTargets()) {
                String p = t.getProcessName();
                for (String pkg : Anchor.scope()) {
                    // 主进程与 :push 之类的子进程都要重载，否则子进程还跑着旧开关
                    if (p != null && (p.equals(pkg) || p.startsWith(pkg + ":"))) {
                        targets.add(t);
                        break;
                    }
                }
            }
        } catch (Throwable ignore) {
            // 拿不到就退化成下次启动生效
        }
        if (targets.isEmpty()) {
            toast("目标未运行，改动下次启动生效");
            return;
        }
        for (HookedTarget t : targets) {
            try {
                svc.hotReloadModule(t, new Bundle(), (target, result) -> ui.post(() -> {
                    HotReloadResult.Status st = result == null ? null : result.status();
                    boolean ok = st == HotReloadResult.Status.SUCCEEDED;
                    String msg = ok
                            ? "已热重载：" + t.getProcessName()
                            : "热重载未完成（" + st + "），重启目标 App 生效";
                    toast(msg);
                    refreshStatus();
                }));
            } catch (Throwable e) {
                toast("热重载调用失败：" + e);
            }
        }
    }

    private void openTarget() {
        for (String pkg : Anchor.scope()) {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                startActivity(i);
                return;
            }
        }
        toast("没找到已安装的目标 App");
    }

    // ── 小工具 ───────────────────────────────────────────────────

    private void toast(String msg) {
        // 用 application context：热重载回调回来时页面可能已经退出
        Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
