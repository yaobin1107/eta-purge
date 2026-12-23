#!/usr/bin/env python3
"""Eta Purge 目标锚点自动重定位（供目标应用自己升级后使用，无需重新编译模块）。

用法（在目标的 Linux 终端里）：
    pip install androguard
    python3 reanchor.py /data/app/~~xxx/io.github.mangi.eta-xxx/base.apk \
        --out /sdcard/Android/data/io.github.etapurge/files/targets.json

也可以按包写各自的覆盖文件（release / coexist / dev 互不覆盖）：
    python3 reanchor.py <apk> --package io.github.mangi.eta.coexist

原理：模块按「包名 + versionCode」隔离缓存，升级后缓存失效；随后依次尝试
① targets 覆盖 ② 缓存 ③ 已知版本映射（仅上游 Eta 4.0.2）④ 未混淆类名 ⑤ DexKit 字符串锚点。
本脚本把第 ① 步需要的描述符自动算出来并铺好，模块重启目标后即可命中。

变体判定：release 包名与上游 Eta 相同（io.github.mangi.eta），靠两个互斥字符串标记区分：
    delegation_depth: 1/1  → 上游 Eta（有 SubagentContextEnvelope / SubagentToolGuard）
    eta-gallery             → Eta Flat（无子代理信封/守卫，深度提升结构性不可用）

退出码：0 = 必需目标全部定位成功；1 = 有缺失（会打印原因）。
"""
import argparse
import json
import logging
import os
import sys
import zipfile


# 每个目标：锚点组（任一组全部命中即可）+ 与模块内 Validator 等价的形态校验。
TARGETS = {
    "prompt.messages": {
        "desc": "系统提示词注入点 (AgentPromptBuilder.buildSystemMessages)",
        "required": True,
        "anchors": [
            ["<identity>", "<principles>"],
            ["<principles>", "<tool_routing>"],
            ["</gui>", "</style>"],
            ["手机状态、个人记录或实时信息"],
            ["<roleplay_boundary>", "<identity>"],
            ["<tool_routing>", "</gui>"],
            # Eta Flat：正文搬进 buildCoreSystemPrompt 后，buildSystemMessages 体内只剩这些常量
            ["memory_get", "skills_read"],
            ["app_inspect", "subagent"],
            ["memory_get"],
            ["skills_read"],
        ],
    },
    "prompt.core": {
        "desc": "核心系统提示词改写点 (AgentPromptBuilder.buildCoreSystemPrompt)",
        "required": False,  # 兜底项：prompt.messages 命中时可以不装
        "anchors": [
            ["<identity>", "<principles>"],
            ["<identity>", "</style>"],
            ["<principles>", "手机状态、个人记录或实时信息"],
            ["<roleplay_boundary>", "<identity>"],
        ],
    },
    "retry.complete": {
        "desc": "模型响应重试点 (AgentModelRetry.complete)",
        "required": True,
        "anchors": [
            ["已重试", "已保留此前完成的工具结果"],
            ["已重试"],
            ["已保留此前完成的工具结果"],
            ["MODEL_RETRY"],
        ],
    },
    "compaction.compact": {
        "desc": "上下文压缩兜底点 (AgentContextSession.compact)",
        "required": True,
        "anchors": [
            ["CONTEXT_CHECKPOINT_FAILED"],
            ["CONTEXT_SUMMARY_FAILED"],
            ["CONTEXT_CHECKPOINT_FAILED", "CONTEXT_SUMMARY_FAILED"],
            ["CONTEXT_NOT_COMPACTABLE"],
        ],
    },
    "permission.permissions": {
        "desc": "运行时权限策略点 (AgentRuntimePolicy.permissions)",
        "required": True,
        "anchors": [
            ["agent_terminal_tools", "agent_browser_tools", "agent_subagent_enabled"],
            ["agent_terminal_tools", "agent_browser_tools"],
            ["agent_auto_compaction_enabled", "agent_subagent_enabled"],
            ["agent_terminal_tools", "agent_virtual_display_enabled"],
        ],
    },
    "subagent.envelope": {
        "desc": "子代理上下文信封 (SubagentContextEnvelope.wrapInitialPrompt)",
        "required": False,  # Eta Flat 上结构性不存在
        "anchors": [["delegation_depth: 1/1"], ["delegation_depth:"], ["subagent_context>"]],
    },
    "subagent.guard": {
        "desc": "子代理嵌套守卫 (SubagentToolGuard.evaluate)",
        "required": False,
        "anchors": [[]],
    },
}

MARK_ETA = "delegation_depth: 1/1"
MARK_ETA_FLAT = "eta-gallery"


def parse_desc(desc):
    """Lpkg/Cls;->name(IILjava/lang/String;)V -> (class, name, params, ret)"""
    arrow = desc.index("->")
    cls = desc[:arrow]
    rest = desc[arrow + 2:]
    lp = rest.index("(")
    rp = rest.index(")", lp)
    name = rest[:lp]
    params = rest[lp + 1:rp].replace(" ", "")
    ret = rest[rp + 1:].strip()
    out = []
    i = 0
    while i < len(params):
        start = i
        while params[i] == "[":
            i += 1
        if params[i] == "L":
            i = params.index(";", i) + 1
        else:
            i += 1
        out.append(params[start:i])
    return cls, name, out, ret


def validate(target_id, desc):
    """与模块 TargetResolver 里的 Validator 等价（按 JVM 描述符形态判断）。"""
    try:
        cls, name, params, ret = parse_desc(desc)
    except Exception:
        return False
    if target_id == "prompt.messages":
        return len(params) == 9 and ret.startswith("L") and ret.endswith(";")
    if target_id == "prompt.core":
        # 返回 String；上游 9 参 / Eta Flat 10 参，第 2 个参数是 rootAvailable: Boolean
        return (ret == "Ljava/lang/String;"
                and 8 <= len(params) <= 10
                and params[1] == "Z")
    if target_id == "retry.complete":
        return len(params) == 7 and params[0] == "I" and ret != "V"
    if target_id == "compaction.compact":
        if ret != "V":
            return False
        # (X, I) R8 默认参数桥接
        if len(params) == 2 and params[1] == "I":
            return True
        # (ZZ) / (ZZZ) 未混淆
        if 2 <= len(params) <= 3 and all(p == "Z" for p in params):
            return True
        # (ZZI) / (ZZZI) R8 保留默认参数
        if 3 <= len(params) <= 4 and params[-1] == "I" and all(p == "Z" for p in params[:-1]):
            return True
        # compact$default 静态桥接：(Session, ZZZ, I, Object)
        if (len(params) == 6 and params[0] == cls and params[1:4] == ["Z", "Z", "Z"]
                and params[4] == "I" and params[5] == "Ljava/lang/Object;"):
            return True
        return False
    if target_id == "permission.permissions":
        return len(params) == 1 and params[0] == "Landroid/content/SharedPreferences;"
    if target_id == "subagent.envelope":
        return len(params) >= 8 and ret == "Ljava/lang/String;"
    if target_id == "subagent.guard":
        return (len(params) == 3 and params[0] == "Ljava/lang/String;"
                and params[1] == "Ljava/lang/String;" and params[2] == "Z")
    return False


def method_strings(method):
    code = method.get_code()
    if code is None:
        return set()
    try:
        insns = code.get_bc().get_instructions()
    except Exception:
        return set()
    out = set()
    for ins in insns:
        if ins.get_name() not in ("const-string", "const-string/jumbo"):
            continue
        raw = ins.get_output()
        # 输出形如：v0, "<identity>"；字符串里的引号会被转义
        q1 = raw.find('"')
        q2 = raw.rfind('"')
        if q1 < 0 or q2 <= q1:
            continue
        lit = raw[q1 + 1:q2]
        try:
            lit = lit.encode("utf-8").decode("unicode_escape").encode("latin-1").decode("utf-8")
        except Exception:
            pass
        out.add(lit)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("--out",
                    default="/sdcard/Android/data/io.github.etapurge/files/targets.json")
    ap.add_argument("--package", default="",
                    help="写 targets.<包名>.json（release / coexist / dev 各一份，互不覆盖）")
    ap.add_argument("--print-java", action="store_true")
    args = ap.parse_args()

    out_path = args.out
    if args.package:
        base = os.path.dirname(out_path) or "."
        out_path = os.path.join(base, "targets.%s.json" % args.package)

    try:
        from androguard.core.dex import DEX
    except Exception:
        print("缺少 androguard：先执行  pip install androguard")
        return 2

    logging.disable(logging.CRITICAL)
    if not os.path.isfile(args.apk):
        print("找不到 APK：" + args.apk)
        return 2

    z = zipfile.ZipFile(args.apk)
    dex_names = [n for n in z.namelist() if n.endswith(".dex")]
    if not dex_names:
        print("APK 内没有 dex")
        return 2

    # 收集 (方法描述符) -> 字符串集合
    per_method = []  # (descriptor, name, strings)
    all_strings = set()
    for dn in dex_names:
        d = DEX(z.read(dn))
        for c in d.get_classes():
            for m in c.get_methods():
                strings = method_strings(m)
                if not strings:
                    continue
                all_strings |= strings
                per_method.append((m.get_class_name() + "->" + m.get_name() + m.get_descriptor(),
                                   m.get_name(), strings))
    print(f"扫描 {len(dex_names)} 个 dex，含字符串常量方法 {len(per_method)} 个")

    has_eta = any(MARK_ETA in s for s in all_strings)
    has_flat = any(MARK_ETA_FLAT in s for s in all_strings)
    if has_eta and not has_flat:
        flavor = "eta"
    elif has_flat and not has_eta:
        flavor = "etaflat"
    elif has_eta and has_flat:
        flavor = "etaflat(both-markers)"
    else:
        flavor = "unknown"
    print(f"变体判定：{flavor}（{MARK_ETA}={has_eta}，{MARK_ETA_FLAT}={has_flat}）")

    result = {}
    problems = []
    for target_id, spec in TARGETS.items():
        if flavor.startswith("etaflat") and target_id.startswith("subagent."):
            print(f"[N/A] {target_id}：Eta Flat 结构性不存在，模块会标记为 unsupported")
            continue
        found = None
        for anchors in spec["anchors"]:
            if not anchors:
                continue
            hits = [desc for (desc, name, strings) in per_method
                    if all(any(a in s for s in strings) for a in anchors)
                    and validate(target_id, desc)]
            if len(hits) == 1:
                found = hits[0]
                break
            elif len(hits) > 1:
                problems.append(f"{target_id}: 锚点 {anchors} 命中 {len(hits)} 个，需人工确认")
                break
        if found:
            result[target_id] = found
            print(f"[OK] {target_id}: {found}")
        else:
            tag = "[MISS]" if spec["required"] else "[OPT-MISS]"
            print(f"{tag} {target_id} ({spec['desc']})：所有锚点组都没唯一命中")

    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=1)
    print("已写入 " + out_path)

    if args.print_java:
        print("\n// 可直接替换 TargetResolver.KNOWN_402 的值（仅上游 Eta 4.0.2 适用）")
        for k, v in result.items():
            print(f'KNOWN_402.put("{k}",\n        "{v}");')

    for p in problems:
        print("注意：" + p)
    missing = [k for k, spec in TARGETS.items()
               if spec["required"] and k not in result
               and not (flavor.startswith("etaflat") and k.startswith("subagent."))]
    if missing:
        print("缺失项：" + ", ".join(missing) + " —— 把本文件与 hook.log 一起交给维护者")
        return 1
    print("必需目标全部定位成功：强停目标再打开，状态页应显示 source=override")
    return 0


if __name__ == "__main__":
    sys.exit(main())
