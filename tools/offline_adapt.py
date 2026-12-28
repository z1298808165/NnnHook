#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
NnnHook 离线适配验证器。

不连真机、不开 LSPosed，直接对一个 APK 跑一遍与模块内 Engine 等价的查询，
输出 14 个 API 点的命中情况。换版本时先在这里跑，看哪一项掉成 MISS，
改完 Anchor 再装机，省掉"装机 → 重启 → 抓日志"的循环。

为什么能和真机一致：DexKit 那几类查询本质都是 dex 结构查询——
  declaredClass + name + returnType → 方法表
  usingStrings                      → 扫 const-string 指令
  usingFields                       → 扫 iget/iput/sget/sput 指令
androguard 读得到同样的信息，所以结果与 logcat 对齐（已对比）。

用法：
    python tools/offline_adapt.py <apk路径>
    python tools/offline_adapt.py tools/samples/nnngram-v13.2.1.apk

依赖：pip install androguard
"""
from __future__ import annotations

import re
import sys
import zipfile
import argparse

try:
    from loguru import logger
    logger.remove()          # 关掉 androguard 的逐项解析日志
except Exception:
    pass

from androguard.core.dex import DEX


# ── 锚点常量（与 Anchor.java 同步；改锚点两边一起改）──────────────────
TLRPC_USER = "Lorg/telegram/tgnet/TLRPC$User;"
TLRPC_USER_FULL = "Lorg/telegram/tgnet/TLRPC$UserFull;"
TLRPC_CHAT = "Lorg/telegram/tgnet/TLRPC$Chat;"
SPONSORED_MSGS = "Lorg/telegram/tgnet/TLRPC$messages_SponsoredMessages;"
CONNECTIONS_MANAGER = "Lorg/telegram/tgnet/ConnectionsManager;"
ANTI_DELETE_UPDATE = "Lorg/telegram/tgnet/tl/TL_update$TL_updateDeleteMessages;"

# 与 Engine.SEARCH_PKGS 一致：DexKit 的 searchPackages 过滤
SEARCH_PKGS = ("org.telegram", "xyz.nextalone", "tw.nekomimi",
               "uz.unnarsx", "app.mdgram", "momo.gram")

DESERIALIZERS = ("TLdeserialize", "fromConstructor")
PREMIUM_FIELD = "premium"
# 旧版（≤ v13.2.1）loadConfig 路径的字符串锚点
LIMIT_KEY = "dialog_filters_limit_default"
# 新版（v13.4.6+）配置初始化方法里的配置键（Anchor.LIMIT_CONFIG_KEYS）
LIMIT_CONFIG_KEYS = (
    "saved_dialogs_pinned_limit_premium",
    "dialog_filters_limit_premium",
)
LIMIT_FEATURE_VALUES = (30, 100)

INTRINSIC_SUPPLIER = "Ljava/util/function/IntSupplier;"
# androguard 4.1.4 的 invoke 输出格式：
#   invoke-static | v2, v3, v4, v5, v1, Lj10;->方法名(Ljava/lang/String; I I I Luk7;)Lql2;
# 注意是 `->` 而不是 dexdump 的 `.`，参数之间带空格
INVOKE_RE = re.compile(r"(L[^;]+;)->([^(]+)\(([^)]*)\)(\S+)")

OK, MISS = "✓", "×"


def in_search_pkg(cls_desc: str) -> bool:
    """DexKit searchPackages 的等价判断：类名（点分）是否落在目标包内。"""
    if not cls_desc.startswith("L"):
        return False
    name = cls_desc[1:-1].replace("/", ".")
    return any(name == p or name.startswith(p + ".") for p in SEARCH_PKGS)


def params_of(desc: str):
    """'(IILfoo;)V' -> ['I', 'I', 'Lfoo;']"""
    if not desc.startswith("("):
        return []
    body = desc[1:desc.index(")")]
    out, i = [], 0
    while i < len(body):
        c = body[i]
        if c == "L":
            j = body.index(";", i)
            out.append(body[i:j + 1])
            i = j + 1
        elif c == "[":
            j = i
            while body[j] == "[":
                j += 1
            if body[j] == "L":
                k = body.index(";", j)
                out.append(body[i:k + 1])
                i = k + 1
            else:
                out.append(body[i:j + 1])
                i = j + 1
        else:
            out.append(c)
            i += 1
    return out


def ret_of(desc: str) -> str:
    return desc.split(")")[-1]


def short(d: str) -> str:
    return d[1:].rstrip(";").replace("/", ".") if d.startswith("L") else d


class Method:
    __slots__ = ("cls", "name", "ret", "params", "em")

    def __init__(self, cls, name, ret, params, em):
        self.cls, self.name, self.ret, self.params, self.em = cls, name, ret, params, em

    @property
    def key(self):
        return f"{self.cls}#{self.name}({','.join(self.params)}){self.ret}"

    def instructions(self):
        code = self.em.get_code()
        if code is None:
            return []
        try:
            return code.get_bc().get_instructions()
        except Exception:
            return []


def invokes_of(m: "Method"):
    """方法体里 invoke-* 的目标：(类描述符, 方法名, 返回类型描述符)。"""
    out = []
    for ins in m.instructions():
        n = ins.get_name()
        if not n or not n.startswith("invoke"):
            continue
        mo = INVOKE_RE.search(ins.get_output())
        if mo:
            out.append((mo.group(1), mo.group(2), mo.group(4)))
    return out


class Index:
    def __init__(self):
        self.methods: list[Method] = []
        self._seen = set()
        self.fields: dict[str, set[str]] = {}
        self.field_types: dict[str, set[str]] = {}
        self.dex_count = 0

    def add(self, raw: bytes):
        d = DEX(raw)
        self.dex_count += 1
        for c in d.get_classes():
            cdesc = c.get_name()
            try:
                # 字段名：ClassDef 上的 get_fields 返回 EncodedField
                self.fields.setdefault(cdesc, set()).update(
                    f.get_name() for f in c.get_fields())
            except Exception:
                pass
            try:
                # 字段类型描述符：新版上限识别要认 IntSupplier 字段
                self.field_types.setdefault(cdesc, set()).update(
                    f.get_descriptor() for f in c.get_fields())
            except Exception:
                pass
            for em in c.get_methods():
                try:
                    desc = em.get_descriptor()
                    m = Method(cdesc, em.get_name(), ret_of(desc),
                               params_of(desc), em)
                except Exception:
                    continue
                if m.key in self._seen:      # 多 dex 会重复定义同一个类
                    continue
                self._seen.add(m.key)
                self.methods.append(m)

    def by_name(self, name, ret=None, nparams=None, cls=None):
        out = []
        for m in self.methods:
            if m.name != name:
                continue
            if ret is not None and m.ret != ret:
                continue
            if nparams is not None and len(m.params) != nparams:
                continue
            if cls is not None and m.cls != cls:
                continue
            out.append(m)
        return out

    def using_strings(self, needle):
        out = []
        for m in self.methods:
            for ins in m.instructions():
                if ins.get_name() != "const-string":
                    continue
                if needle in ins.get_output():
                    out.append(m)
                    break
        return out

    def using_fields(self, field, ret=None, nparams=None):
        needle = "->" + field
        out = []
        for m in self.methods:
            if ret is not None and m.ret != ret:
                continue
            if nparams is not None and len(m.params) != nparams:
                continue
            for ins in m.instructions():
                n = ins.get_name()
                if not n or not n.startswith(("iget", "sget")):
                    continue
                out_txt = ins.get_output()
                if needle + " " in out_txt or out_txt.rstrip().endswith(needle):
                    out.append(m)
                    break
        return out


def run(apk: str) -> int:
    print(f"APK: {apk}")
    idx = Index()
    with zipfile.ZipFile(apk) as z:
        names = sorted(n for n in z.namelist()
                       if n.startswith("classes") and n.endswith(".dex"))
        for n in names:
            print(f"  解析 {n} …", end="\r", flush=True)
            idx.add(z.read(n))
    print(" " * 40, end="\r")

    ok = 0
    total = 0
    lines = []

    def put(state, code, detail):
        nonlocal ok, total
        total += 1
        if state == OK:
            ok += 1
        lines.append(f"{state} [{code}] {detail}")

    print(f"\n── dex {idx.dex_count} 个 / 方法 {len(idx.methods)} 个 ──\n")

    put(OK, "bridge", f"dex={idx.dex_count}")

    # TL 反序列化落点
    deser = [m for cls in (TLRPC_USER, TLRPC_USER_FULL)
             for nm in DESERIALIZERS for m in idx.by_name(nm, ret=cls)]
    put(OK if deser else MISS, "premium.deser",
        f"{len(deser)} 个: " + " + ".join(f"{short(m.cls)}#{m.name}" for m in deser)
        if deser else "TLRPC$User/UserFull 上没有 TLdeserialize")

    # 会员字段
    has_field = PREMIUM_FIELD in idx.fields.get(TLRPC_USER, set())
    put(OK if has_field else MISS, "premium.field",
        f"TLRPC$User 有 boolean premium（字段共 "
        f"{len(idx.fields.get(TLRPC_USER, set()))} 个）"
        if has_field else "TLRPC$User 上没有 premium 字段")

    # 会员判定（无参 boolean 读 premium）
    flags = idx.using_fields(PREMIUM_FIELD, ret="Z", nparams=0)
    put(OK if flags else MISS, "premium.flag",
        f"{len(flags)} 个: " + " + ".join(f"{short(m.cls)}#{m.name}" for m in flags)
        if flags else "没有读 premium 的无参 boolean")

    # 受限标记
    chats = [m for nm in DESERIALIZERS for m in idx.by_name(nm, ret=TLRPC_CHAT)]
    put(OK if chats else MISS, "premium.content",
        f"TLRPC$Chat {len(chats)} 个落点" if chats
        else "TLRPC$Chat 上没有 TLdeserialize")

    # 广告
    spo = [m for nm in DESERIALIZERS for m in idx.by_name(nm, ret=SPONSORED_MSGS)]
    put(OK if spo else MISS, "sponsored",
        f"{len(spo)} 个落点" if spo else "messages_SponsoredMessages 上没有 TLdeserialize")

    # 发送层
    senders = idx.by_name("sendRequest", cls=CONNECTIONS_MANAGER)
    put(OK if senders else MISS, "read_receipt/online/screenshot",
        f"sendRequest × {len(senders)} 个重载" if senders
        else "ConnectionsManager#sendRequest 未命中")

    # 防撤回
    anti = idx.by_name("readParams", cls=ANTI_DELETE_UPDATE)
    put(OK if anti else MISS, "anti_delete",
        f"{len(anti)} 个 readParams" if anti
        else "TL_updateDeleteMessages#readParams 未命中")

    # 上限落点（两条路径，与 Engine.resolve 一致）
    # 旧版（≤ v13.2.1）：loadConfig 引用 dialog_filters_limit_default，
    # 且类必须落在 searchPackages 里（v13.4.6 的 a8 在默认包，带包过滤查不到——
    # 这是第一次适配上限掉成 0 命中的直接原因，离线这里也要按同样的过滤复现）
    loaders = [m for m in idx.using_strings(LIMIT_KEY) if in_search_pkg(m.cls)]

    # 新版（v13.4.6+）：配置初始化方法引用配置键 → invoke 返回配置项类 →
    # 该类有唯一 ()I 实例方法（getter）且带 IntSupplier 字段
    getters = []
    for key in LIMIT_CONFIG_KEYS:
        for init in idx.using_strings(key):
            for cls, _name, _ret in invokes_of(init):
                if not (cls.startswith("L") and cls.endswith(";")):
                    continue
                if cls.startswith(("Ljava/", "Landroid/", "Lkotlin/", "Landroidx/")):
                    continue
                if INTRINSIC_SUPPLIER not in idx.field_types.get(cls, set()):
                    continue
                ints = [m for m in idx.methods
                        if m.cls == cls and m.ret == "I" and not m.params]
                if len(ints) == 1 and ints[0] not in getters:
                    getters.append(ints[0])

    if getters:
        put(OK, "pin_limit/folder_limit",
            f"配置项 getter {len(getters)} 个: "
            + " + ".join(f"{short(m.cls)}#{m.name}()I" for m in getters))
    elif loaders:
        put(OK, "pin_limit/folder_limit",
            f"loadConfig {len(loaders)} 个: "
            + " + ".join(f"{short(m.cls)}#{m.name}" for m in loaders))
    else:
        put(MISS, "pin_limit/folder_limit",
            f"没有方法引用 {LIMIT_KEY}（旧版）也没有配置项 getter（新版）")

    for ln in lines:
        print(ln)
    print(f"\n── 离线可验证项 {ok}/{total} ──")
    print("说明：pin/folder 的实际抬升依赖运行时字段值 / 配置键"
          f"（旧版特征值 {list(LIMIT_FEATURE_VALUES)}），离线只能验证落点存在。")
    return 0 if ok == total else 1


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    a = ap.parse_args()
    return run(a.apk)


if __name__ == "__main__":
    sys.exit(main())
