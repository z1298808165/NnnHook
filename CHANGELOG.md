# 更新日志

版本号规则：`主版本.次版本.修订号`

- **主版本**：适配方案本身变了（比如锚点策略重写）
- **次版本**：新增功能点
- **修订号**：修 bug、补锚点、只调参

## [1.1.1] - 2026-11-28

### 修复

- **v13.4.6 上限失效（无限置顶 / 文件夹上限）**：v13.4.6 重写了配置系统，上限不再落在
  `MessagesController`（旧 s6）的 int 字段上，而是 `a8` 持有的一组 `ql2` 配置项
  （配置键 + IntSupplier + 上下界），统一由 `ql2#()I` 读值；且 `a8` 在默认包，
  带 `searchPackages` 的 `usingStrings("dialog_filters_limit_default")` 直接 0 命中，
  旧 `loadConfig` 路径整体失效（缓存里没有 `loader|` 落点）。
  新增上限识别第二路径：按配置键（`saved_dialogs_pinned_limit_premium` 等）找到配置
  初始化方法 `a8.<init>` → 顺 invoke 拿到配置项类 `ql2` 的唯一 `()I` getter → 按 key
  覆写返回值为 1000（置顶 6 键 / 文件夹 4 键，受开关分别控制，其余配置项原样放行）。
  `ANCHOR_REV` 11 → 12；旧版 `loadConfig` 路径保留，v13.2.1 不受影响。
  真机 v13.4.6 实测：`dialogFiltersLimitPremium 30 / Default 10 / Chats 200/100 /
  savedDialogsPinnedLimit 100/5 → 1000`，适配报告两项 ✓。
- **离线适配器同步**：旧路径按 `searchPackages` 过滤（之前不过滤，v13.4.6 会假阳性地
  报 ✓）；新增配置项 getter 路径检查。
- **LSPosed 里进不到功能开关页**：`SettingsActivity` 缺
  `de.robv.android.xposed.category.MODULE_SETTINGS` 声明，且 `exported=false`。
  LSPosed 是用 `Intent(ACTION_MAIN).addCategory(MODULE_SETTINGS)` 解析模块设置页的，
  解析不到就退回「启动主界面」，于是只能落到信息页。已补 intent-filter 并开放 exported。
- 信息页文案点名入口位置，避免和自检按钮混淆。

## [1.1.0] - 2026-11-28

### 体积

- **release 包 686 KB → 571 KB，debug 4.36 MB → 1.62 MB**。三处改动：
  - `abiFilters` 去掉 x86 / x86_64（-613 KB，模拟器需单独出包）
  - `packaging.dex.useLegacyPackaging = true`，dex 压缩率 30%（-2.0 MB，AGP 默认 stored）
  - release 开 R8 + `shrinkResources`，dex 3.11 MB → 0.61 MB（kotlin-stdlib 占 dex 的 76%，
    裁掉未引用部分）
- 修掉 `proguard-rules.pro` 里一条从建库起就写错的 keep：`io.nnnhook.Anchor` 少了 `.core`，
  R8 静默忽略。之前没启用 R8，所以一直没暴露。
- DexKit 的 keep 收敛到上游 aar 自带的 consumer 规则（只保 native 方法与 `token` 字段），
  不再整库 keep。

### 新增

- **功能开关页**：模块 App →「功能开关」，11 项全部可单独开关（会员、受限内容、赞助、防撤回、
  已读、在线、截图、输入中、置顶上限、文件夹上限、适配弹窗）。
  写入 LSPosed remote preferences，目标进程用 `XposedModule#getRemotePreferences` 读同一份。
- **开关即时生效**：改完调 `XposedService#hotReloadModule`，框架丢旧 hook 后由
  `onHotReloaded` 自己重装（框架不会重走 package 回调，不重装就会静默失效）。
  热重载不可用时退化为下次冷启动生效，设置页给出结果。
- 依赖 `io.github.libxposed:service:102.0.0`（本地 aar 形式，见 build.gradle 注释）。

### 修复

- **多设备已读状态不同步**：`TL_messages_readHistory` / `TL_channels_readHistory` 之前被
  `ConnectionsManager#sendRequest` 无条件丢弃。本机是乐观置读（界面立刻变已读），服务器从未收到
  上报，`read_inbox_max_id` 不前进，其他设备拉到的始终是未读；频道未读红点还会反复长回来。
  已读拦截默认改为 **关**，隐私诉求交给账号自带的「隐私和安全 → 已读回执」。
- **开关形同虚设**：`RequestHook` 之前直接遍历 `BLOCKED_REQUESTS` 全量丢弃，不看任何开关。
  现统一走 `Anchor.blockRequest(...)`，逐项受 `Prefs` 控制。
- **防撤回漏频道**：只拦了 `updateDeleteMessages`，频道/超级群的
  `updateDeleteChannelMessages` 照样撤回。已补。
- **发送层返回类型不安全**：`sendRequest` 若某重载既不是 `int` 也不是 `void`，
  之前会返回 `null` 给宿主；现在这类重载直接放行并记一次日志。
- 在线状态拦截默认改为 **关**：会让服务器认为设备常在线，影响 push 与「最后在线」。
- 补 `TL_messages_setTyping`，默认关。此前 CHANGELOG 写了「拦截输入中」，代码里并没有这一项。

### 工程

- 开关快照在 `Prefs.load` 时固化，`Hooks` 与各 hook 不再读编译期常量；
  `Anchor` 里的 `ENABLE_*` 全部迁走，避免"改了常量但拦截表还在拦"的死角。
- `Engine` 落点探测不再受开关约束（结果要进缓存），只有安装阶段按开关决定 ok / disabled。

## [1.0.0] - 2026-11-18

首个可用版本。

### 功能

- **会员解锁**：双路径（反序列化出口置位 + 判定方法钉 true）
- **受限内容解锁**：`TLRPC$Chat` 三个反序列化出口清空 `restricted`
- **隐藏赞助消息**：清空 `messages_SponsoredMessages` 结果列表
- **已读回执 / 在线状态 / 截图通知 / 输入中**：统一在 `ConnectionsManager#sendRequest` 拦截
- **防撤回**：拦截 `TL_updateDeleteMessages#readParams`
- **置顶 / 文件夹上限**：抹掉 `loadConfig` 里的上限分支

### 工程

- 运行时可适配：落点由 DexKit 从 TL 层锚点推导，按版本三元组缓存
- 适配报告：启动弹窗逐项显示 `✓ / ×` 与耗时
- 离线验证器 `tools/offline_adapt.py`：PC 上直接验证 8 项落点，不用连真机
- CI：push 自动构建并发布到 `ci-latest` 预发布，支持 `[skip ci]`
- Release：打 `v*` 标签发布正式版

### 已知问题

- 只在 Nnngram v13.2.1 上完成全量实测
- 正式包在未配置签名时使用 debug 签名

### 移除

- 「双击分组标签跳到未读」功能尝试后移除：滚动 API 已打通
  （`layoutManager` 上被 R8 改名的 `scrollToPositionWithOffset`），
  但拿不到真实 adapter position，无法精确定位。详见 `Anchor.java` 注释。
