# ── libxposed ──────────────────────────────────────────────────────
# api 是 compileOnly，运行时由框架注入，R8 看不到这些类，必须放过
-dontwarn io.github.libxposed.api.**
-keep class io.github.libxposed.api.** { *; }

# 模块入口：框架通过 META-INF/xposed/java_init.list 按类名反射实例化，
# 类名一旦被混淆就加载不到（这里直接 keep 原名，省掉 adaptresourcefilecontents）
-keep class io.nnnhook.Entry { *; }
-keep class io.nnnhook.NnnApp { *; }

# 锚点表里全是给 DexKit 用的字符串，保留常量与类本身，避免被内联后难以排查
-keep class io.nnnhook.core.Anchor { *; }
-keep class io.nnnhook.core.Prefs { *; }
-keep class io.nnnhook.core.HookPoint { *; }

# ── DexKit ─────────────────────────────────────────────────────────
# aar 自带 consumer 规则，只保 native 方法与 token 字段（上游认可的边界）：
#   -keepclasseswithmembers,includedescriptorclasses class org.luckypray.dexkit.** {
#       native <methods>; long token; }
# 这里只补一条 dontwarn，其余交给上游规则，避免过度 keep 把整个库钉死在 dex 里。
-dontwarn org.luckypray.dexkit.**

# ── Kotlin（DexKit 的查询 DSL 依赖）────────────────────────────────
-keep class kotlin.Metadata { *; }
-keepclassmembers class kotlin.jvm.functions.** { *; }
-dontwarn kotlin.**

# ── 通用 ───────────────────────────────────────────────────────────
# 泛型签名 / 注解 / 内部类：DexKit 与 kotlin 元数据都依赖这些属性
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod
