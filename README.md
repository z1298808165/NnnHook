<h1 align="center">NnnHook</h1>

<p align="center">
  <img src="https://img.shields.io/github/v/release/z1298808165/NnnHook?label=release&color=blue" alt="Release" />
  <img src="https://img.shields.io/github/actions/workflow/status/z1298808165/NnnHook/ci.yml?label=CI" alt="CI" />
  <img src="https://img.shields.io/badge/Android-10%2B-3ddc84" alt="Android" />
  <img src="https://img.shields.io/badge/LSPosed-API%20102-6f42c1" alt="LSPosed" />
  <img src="https://img.shields.io/badge/license-MIT-lightgrey" alt="License" />
</p>

<p align="center">
  <b>解锁本地会员、置顶与文件夹上限、隐私开关</b><br />
  <sub>基于 DexKit 的锚点自推导 —— 理论上全版本通杀，换版本不需要改代码</sub>
</p>

* * *

NnnHook 是一个面向 **Nnngram**（`xyz.nextalone.nnngram`，Telegram 分支）的 LSPosed 模块（API 102）。

它做四件事：**解开本地会员权益**、**抬高置顶与文件夹上限**、**关掉在线 / 截图 / 输入中状态上报**
、**隐藏频道里的赞助消息**。每一项都能在模块的**功能开关**页单独开关（含已读回执拦截，
默认关闭 —— 理由见下）。全部在客户端完成，不发额外请求、不改协议。

**适配不靠写死名字，靠推导。** 落点由 **DexKit** 在运行时从「TL 类名 + 字段名 + TL 生成方法名」
重新推导，结果缓存进目标私有目录 —— 只要目标还遵循 Telegram 协议，锚点就成立，
理论上**全版本通杀**，不需要为新版本单独改代码。

> **本仓库是个人维护的适配层。** 目标是闭源混淆包，没有可用的上游源码可比对，
> 落点全部靠静态结构 + 真机日志反推得出。因此每次目标发版后，
> 有一部分落点需要按 `Anchor.java` 里登记的实测方法重新对齐 —— 这不是 bug，是这个方案的固有成本。

* * *

## 功能

当前基线：目标 **v13.4.6-f08e06c / code 1798241117**（三 dex 共 30.1 MB），
同时兼容 **v13.2.1-fb1b130**。v13.4.6 真机实测 **`ok=12/15`（3 项默认关）、20 个 hook、
`fail=0`、无崩溃**。功能开关见下一节。

| 能力 | 状态 | 落点 / 依据 |
|---|---|---|
| DexKit 建桥 | ✓ | `dex=3`，arm64 与 x86_64 均实测通过 |
| TL 反序列化落点 | ✓ | `TLRPC$User` / `TLRPC$UserFull` 的 `TLdeserialize` + `fromConstructor`，共 4 个 |
| **会员解锁** | ✓ | 双路径：4 个反序列化出口把 `TLRPC$User.premium` 置 true；2 个「读 premium 的无参 boolean」钉成 true |
| 受限内容解锁 | ✓ | `TLRPC$Chat` 的 3 个反序列化出口，清空 `restricted` / `restriction_reason` |
| 隐藏赞助消息 | ✓ | `TLRPC$messages_SponsoredMessages` 反序列化后清空结果列表 |
| 已读回执 | ○ | **默认关闭**。`readHistory` 是服务端权威的唯一入口，出站拦截会让本机置读、服务器记未读 —— 多设备必然不同步。要隐藏已读用账号隐私设置（见下） |
| 在线状态 | ○ | **默认关闭**。拦截 `account.updateStatus` 会让服务器认为设备常在线，影响 push 与「最后在线」 |
| 截图通知 | ✓ | 拦截 `messages.sendScreenshotNotification` |
| 输入中状态 | ○ | **默认关闭**。拦截 `messages_setTyping`，属可观测行为，按需开 |
| 防撤回 | ✓ | `TL_updateDeleteMessages` + `TL_updateDeleteChannelMessages` 的 `readParams` |
| **置顶上限** | ✓ | v13.4.6+：hook 配置项 getter `ql2#()I`，按配置键（`saved_dialogs_pinned_limit_*` 等）覆写为 1000；≤ v13.2.1：`loadConfig` 返回后抬 int 字段（特征值 30 / 100） |
| **文件夹上限** | ✓ | 同一条上限路径，配置键 `dialog_filters_limit_*` / `dialog_filters_chats_limit_*` |
| 版本自适应 | ✓ | 落点缓存按 `versionCode + 包名 + ANCHOR_REV` 三元组失效 |
| 适配报告 | ✓ | 打开目标时弹窗，逐项列出 `✓ / ×` 与耗时 |

三类「由会员状态连带」的项（语音转文字、动态封面、无限收藏）不做独立 hook —— 它们读的就是
`User.premium`，会员一解开就跟着开。

**已读回执为什么默认关。** `messages.readHistory` / `channels.readHistory` 是客户端告诉服务器
「我在这个会话读到 max_id」的唯一途径。服务端收到后才更新 `read_inbox_max_id`，并用
`updateReadHistoryInbox` 广播给本账号的其他在线设备。在 `sendRequest` 层丢弃这个请求，界面照样
立刻变已读（本地乐观置读），但服务器一直记未读 —— 2 号设备拉到的就是未读，频道红点还会反复
长回来。想隐藏已读就走 **设置 → 隐私和安全 → 已读回执**：那是服务端抑制对对方的
`updateReadHistoryOutbox`，自己多设备之间的 Inbox 同步不受影响。

> 顺带一句：官方那条开关是双向的，关掉之后你也看不到别人的已读。协议层面没有「我能看别人、
> 别人看不到我」的口子，客户端的出站拦截也变不出这个能力，只能拿同步换。

* * *

## 功能开关

模块 App 里有 **功能开关** 页（打开模块 → 「功能开关」）。每项独立开关，写入 LSPosed 的
remote preferences，目标进程启动时读同一份快照。

| 分组 | 开关 | 默认 | 说明 |
|---|---|---|---|
| 会员与内容 | 会员解锁 | 开 | `TLRPC$User.premium` 置 true |
| | 受限内容解锁 | 开 | 清 `restricted` / `restriction_reason` |
| | 隐藏赞助消息 | 开 | 清空 sponsored 列表 |
| | 防撤回 | 开 | `updateDeleteMessages` + `updateDeleteChannelMessages` |
| 隐私上报 | 已读回执拦截 | **关** | 开着会断多设备已读同步 |
| | 在线状态拦截 | **关** | 开着服务器认为你常在线，可能影响 push |
| | 截图提示拦截 | 开 | 不发截图通知 |
| | 输入中拦截 | **关** | 不发 `setTyping` |
| 上限 | 置顶上限 | 开 | 置顶上限（100 / 5）抬到 1000 |
| | 文件夹上限 | 开 | 文件夹上限（30 / 10）与文件夹内会话上限抬到 1000 |
| 其他 | 适配报告弹窗 | 开 | 换版后弹一次落点清单 |

**改动怎么生效。** 开关动完会立即尝试 hot reload：框架丢掉旧 hook、重新走模块入口，
目标进程重新读一次快照。热重载不可用（目标没运行 / 框架不支持）就退化成下次冷启动生效，
设置页会把结果显示出来。

> 带 `:push` 之类的子进程也会一起重载，否则子进程还在跑旧开关。

* * *

## 安装

1. 设备需 **Android 10+（API 29）**、已 root、已装 **LSPosed**（API 102 及以上）
2. 从 [Releases](../../releases) 下载 APK 安装
3. LSPosed 管理器里启用 **NnnHook**，作用域勾选 **Nnngram**
4. 强制停止 Nnngram 再打开 —— 首次启动会弹适配报告，逐项显示落点状态

> 首次适配要在目标 dex 上跑 DexKit 查询，约 **1~3 秒**；结果按版本缓存，
> 之后冷启动只读缓存。换版本会自动重算。

* * *

## 构建

环境要求：**JDK 21**（Gradle 8.9 起不来 JDK 25）、**compileSdk 36**、**build-tools 36.0.0**

```bash
# 调试包，产物在 app/build/outputs/apk/debug/
./gradlew :app:assembleDebug

# 正式包，没配签名密钥时用 debug 签名兜底（产物照样能装）
./gradlew :app:assembleRelease
```

配置正式签名（本地或 CI 都走同一套环境变量）：

```bash
export NNNHOOK_KEYSTORE=/path/to/release.jks
export NNNHOOK_KEYSTORE_PASSWORD=***
export NNNHOOK_KEY_ALIAS=***
export NNNHOOK_KEY_PASSWORD=***
./gradlew :app:assembleRelease
```

### 体积

| 变体 | 大小 | 说明 |
|---|---|---|
| release | **≈ 560 KB** | R8 + 资源收缩 + dex 压缩 |
| debug | ≈ 1.6 MB | 不混淆，便于看堆栈 |

三项关键配置（`app/build.gradle.kts`）：

1. **`abiFilters` 只留 `arm64-v8a` / `armeabi-v7a`** —— DexKit 的 x86 / x86_64 `.so`
   占 613 KB，只为模拟器准备。要在模拟器上跑，临时把对应 ABI 加回来重新构建。
2. **`packaging.dex.useLegacyPackaging = true`** —— AGP 默认把 dex 以 stored 方式塞进
   APK（为了直接 mmap），3.1 MB 原封不动。压缩后实测 30%，省约 2 MB。
3. **release 开 R8** —— dex 里 76% 是 kotlin-stdlib（DexKit 的硬依赖），R8 把没引用的
   部分裁掉后 dex 从 3.1 MB 降到 600 KB 左右。

> R8 之后 `Entry` / `NnnApp` / `Anchor` / `Prefs` / `HookPoint` 都按原名保留
> （`app/proguard-rules.pro`），DexKit 只按上游 consumer 规则保 native 方法与 `token` 字段。
> 改了混淆规则后，务必真机跑一次：DexKit 建桥失败会表现为模块完全不生效，logcat 里能看到
> `bridge 不可用`。
>
> 顺序很重要：`clean` 必须在 `assemble` 之前。AGP 增量打包会在 zip 里留下空洞，
> 增量包可能比干净包大出好几 MB，那不是依赖变胖。

CI 里把 keystore 转 base64 存进 `KEYSTORE_BASE64`，配合 `KEYSTORE_PASSWORD` / `KEY_ALIAS` /
`KEY_PASSWORD` 三个 secret 即可。

### 仪器测试（不需要 LSPosed）

```bash
# 验证 DexKit 建桥、usingStrings、MethodData→Method 是否可用
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=io.nnnhook.DexKitProbeTest
```

`app/src/androidTest/` 下有 10 个探针用例，分别验证建桥、锚点命中量、字段 dump、
上限/隐私落点、广告模型等。它们跑在目标进程外，只读目标 APK 的 dex。

* * *

## 架构

按职责分四层，依赖方向单一 —— `ui` / `hook` 依赖 `core`，`core` 依赖 `util`，反向不成立。

```
io.nnnhook
├── Entry                      模块入口，只做生命周期与包名判定
├── core                       与「怎么找落点」有关，不含任何具体功能的 hook 逻辑
│   ├── Anchor                 全部锚点常量（TL 类名、字段名、方法名、特征值）
│   ├── Engine                 用 DexKit 把锚点解析成 Method / Field 列表
│   ├── Resolved               解析结果容器，一次查询的全部产物
│   ├── HookPoint              14 个 API 点的枚举，供报告与统计
│   ├── AdaptProgress          适配进度与耗时统计
│   ├── AdaptCache             落点缓存（按版本三元组失效）
│   └── DexSource              从目标 APK 取 dex 字节
├── hook                       每个功能一个类，只关心「拿到落点之后做什么」
│   ├── Hooks                  安装入口，按 HookPoint 顺序调度
│   ├── PremiumHook            会员判定 / 反序列化出口
│   ├── RestrictionHook        受限内容
│   ├── SponsoredHook          赞助消息
│   ├── RequestHook            已读 / 在线 / 截图 / 输入中
│   ├── AntiDeleteHook         防撤回
│   └── LimitHook              置顶 / 文件夹上限
├── ui
│   ├── InfoActivity           模块主界面（状态、手动重适配）
│   └── AdaptDialog            启动时的适配报告弹窗
└── util                       纯工具，无业务语义
    ├── L                      统一日志
    ├── FieldKit               反射读写字段（含混淆名兜底）
    └── TypeNames              类型名判断（数组 / 基本类型）
```

**改代码前先确认改哪一层**：

| 想做的事 | 改哪 |
|---|---|
| 目标发版后落点失效 | `core/Anchor.java`（只改常量） |
| 新增一个 hook 功能 | `hook/` 加类 + `HookPoint` 加枚举 + `Hooks` 里注册 |
| 解析逻辑本身有问题 | `core/Engine.java` |
| 界面 / 报告展示 | `ui/` |
| 反射、日志等通用能力 | `util/` |

* * *

## 换版本后怎么适配

**只改 `Anchor.java`。** 流程：

```bash
# 1. 先在 PC 上离线跑一遍，不用连真机
python tools/offline_adapt.py <新APK>

# 2. 看哪项掉成 ×，按 Anchor 注释里登记的实测方法补锚点

# 3. 重跑离线工具，确认回到全 ✓

# 4. 再装机，看 logcat 的 ok=14/14
adb logcat -s NnnHook:V | grep -E "install done|适配报告"
```

离线工具覆盖 8 项（建桥、4 个 TL 落点、发送层、防撤回、上限落点），
剩下 6 项依赖运行时字段值，仍需真机确认一次。

### 为什么落点是这么找的

| 目标里的东西 | 稳不稳 | 用什么当锚点 |
|---|---|---|
| TL 类名 `org.telegram.tgnet.TLRPC$User` | **稳** | 直接写死 |
| TL 字段名 `premium` / `unread_count` | **稳** | 直接写死 |
| TL 生成方法 `TLdeserialize` / `readParams` | **稳** | 直接写死 |
| 业务类名 `DialogsActivity` | 不稳 | 从「持有某字段」反查 |
| 业务方法名 `isPremium()` | 不稳 | 从「读某字段 + 签名」推导 |
| 业务字段名 `scrollSlidingTextTabStrip` | 半稳 | 字段名常保留，方法名常被换 |

R8 能换掉类名、方法名、dex 切分，但动不了 TL 层 —— 那是协议生成的，改名就和服务器对不上。
所以锚点全部建立在 TL 层，业务层只做「结构推导」。

* * *

## 离线适配验证

DexKit 是 Android native 库，PC 上跑不了。但它的查询本质都是 dex 结构查询，
用 androguard 能等价复现 —— 于是有了 `tools/offline_adapt.py`：

```bash
pip install androguard
python tools/offline_adapt.py tools/samples/nnngram-v13.2.1.apk
```

输出与真机 logcat 同一套格式：

```
── dex 3 个 / 方法 139479 个 ──

✓ [bridge] dex=3
✓ [premium.deser] 4 个: TLRPC$User#TLdeserialize + #fromConstructor + UserFull#...
✓ [premium.field] TLRPC$User 有 boolean premium（字段共 59 个）
✓ [premium.flag] 2 个: messenger.bj#在自由的旅行中… + ui.Components.引导团建之力…
✓ [premium.content] TLRPC$Chat 3 个落点
✓ [sponsored] 1 个落点
✓ [read_receipt/online/screenshot] sendRequest × 7 个重载
✓ [anti_delete] 1 个 readParams
── 离线可验证项 8/8 ──
```

### 跨构建验证

三个完全不同的构建，同一套锚点全中：

| | Nnngram v13.2.1 | Nagram v13.1.1 | Telegram 官方 |
|---|---|---|---|
| dex / 方法数 | 3 / 139,479 | 4 / 141,776 | 4 / 116,003 |
| 混淆强度 | 全混淆（方法名变中文长句） | **未混淆** | 部分 |
| premium.flag | `bj#在自由的旅行中…` | `UserConfig#isPremium` | `d20#q` |
| loadConfig | `s6#引导尼古丁之力` | `MessagesController#applyAppConfig` | `sp#q` |
| 结果 | 8/8 | 8/8 | 8/8 |

v13.1.1 没做混淆这一点特别有用：它直接印证了 v13.2.1 里的推断 ——
`bj#在自由的旅行中…` 就是 `UserConfig#isPremium`，`s6#引导尼古丁之力` 就是
`MessagesController#applyAppConfig`。遇到全混淆的版本，先找同 app 的早期未混淆版「对名字」，
比对着中文长句猜快得多。

* * *

## 项目结构

```
.
├── app/src/main/java/io/nnnhook/    源码（四层，见「架构」）
├── app/src/androidTest/             10 个探针用例，不需要 LSPosed
├── app/src/main/resources/META-INF/xposed/
│   ├── module.prop                  模块元信息
│   ├── scope.list                   作用域（xyz.nextalone.nnngram 等）
│   └── java_init.list               入口类声明
├── tools/offline_adapt.py           PC 端离线适配验证器
├── tools/samples/                   验证样本（APK 不入库，见 .gitignore）
└── .github/workflows/
    ├── ci.yml                       每次 push 构建 → ci-latest 预发布
    └── release.yml                  打 v* 标签 → 正式 Release
```

### 分支与发布

| 触发 | 结果 |
|---|---|
| push 到任意分支 | CI 构建 debug 包，覆盖到 `ci-latest` 预发布 |
| commit message 含 `[skip ci]` / `[ci skip]` | 不构建 |
| 打 `v*` 标签（如 `v1.1.0`） | 构建 release 包，创建正式 Release |

* * *

## 已知边界

- **理论上全版本通杀，实测覆盖 Nnngram v13.2.1 与 v13.4.6**。锚点全部建在 TL 层，只要目标还用
  Telegram 协议就能推导出来；但真实设备上只完整验证过这两个版本，其他发行版
  （Nekogram 等）尚未实测。v13.4.6 重写了配置系统，上限改走配置项 getter 路径（见上表）。
- **不做协议层改动**。会员解锁是改「客户端读到的值」，服务端该拦的还是会拦
  （比如付费表情的发送校验）。
- **上限是客户端上限**。抬高的是客户端校验与 UI 提示，服务端仍有真实限制。
- **依赖 DexKit 2.0.5**。目标 dex 结构若发生大改（比如拆包、加壳），建桥可能失败，
  此时适配报告会停在 `bridge` 一项。
- **正式包默认 debug 签名**（没配密钥时），这种包不能覆盖安装到已有正式签名的设备上。

* * *

## 贡献

见 [CONTRIBUTING.md](CONTRIBUTING.md)。改动前先读「架构」那节的改哪一层对照表。

## 许可

[MIT](LICENSE)

## 致谢

- [DexKit](https://github.com/LuckyPray/DexKit) —— 运行时 dex 查询，整个适配层的基础
- [libxposed](https://github.com/libxposed/api) —— 模块 API
- [Nagram](https://github.com/NextAlone/Nagram) —— 目标应用的发行方
