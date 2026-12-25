#!/usr/bin/env python3
"""凭证过滤（编码变体收口）—— ① 闸门脚本与 ③ S1 产物侧共用的单一实现。

背景（taskbook_cred_fix.md）：单次正则会被**双重编码**绕过。
`app/src/main/assets/iptv/cn_prefiltered.m3u:687` 的 gztv URL 形如

    ...?txTime=65797c44&amp%3BtxSecret=<32hex>

`&amp%3B` 是 HTML 实体 `&amp;` 再 URL 编码的产物，裸跑词表正则看到的是
`&amp%3BtxSecret=`（参数名前多了一串实体残骸），不命中；只有把它展开回
`&txSecret=` 才露出真凭证。

口径（与 checks/check_no_credentials.sh 完全一致）：
  * 词表 = 14 参数逐参数 `[?&]param=` + 超集 `[?&][\\w]*(token|secret|key|auth)[\\w]*=`，
    大小写不敏感。
  * **展开算法**：对每个 URL 做交替展开至稳定——`urllib.parse.unquote` 与
    `html.unescape` 交替迭代，候选集合不再增长即停，上限 ``MAX_ROUNDS`` 轮。
    对集合里**每个**候选跑词表，任一命中即判凭证。

用法：
  * 作为库：``from server.source_intake.cred_filter import is_credential_url, scan_text``
  * 作为命令行（可独立喂单条 URL / 整份清单，用于自证）：
      python3 -m server.source_intake.cred_filter --url '<URL>'
      python3 -m server.source_intake.cred_filter --file <path.m3u>
"""

from __future__ import annotations

import html
import re
import sys
import urllib.parse
from typing import Iterable, List, Sequence, Tuple

# ---- 词表（与 checks/check_no_credentials.sh 同源，12-11 口径） ----
CRED_PARAMS: Tuple[str, ...] = (
    "accesstoken", "token", "txSecret", "wsSecret", "BtxSecret", "key",
    "encrypt", "ddCalcu", "authid", "sign", "SecurityKey", "userid",
    "msisdn", "assertID",
)

#: 14 参数逐参数模式（大小写不敏感）
PATTERN_14 = re.compile(
    r"[?&](" + "|".join(CRED_PARAMS) + r")=", re.IGNORECASE
)
#: 超集模式（P0-1 收口）：参数名含 token/secret/key/auth 任意子串
PATTERN_SUPERSET = re.compile(
    r"[?&][A-Za-z0-9_]*(token|secret|key|auth)[A-Za-z0-9_]*=", re.IGNORECASE
)

#: 交替展开上限轮次（任务书钉死 6）
MAX_ROUNDS = 6

#: HTML 实体残骸：`amp%3B` / `amp;` / `amp` 直接跟在 `?`、`&`、`:` 之后。
#: 源数据里 `&amp%3BtxSecret=` 是 `&amp;` 再 URL 编码的产物；展开到 `&amp;txSecret=`
#: 后 `html.unescape` 能解回 `&txSecret=`，但缺分号写法（`amp;txSecret=`、
#: `amp%3BtxSecret=` 在部分 Python 版本）解不动，残骸会挡住词表的 `[?&]` 锚点。
#: 这里把它当**候选变体**（不是改写原串）剥掉，让 `&txSecret=` 露出来。
ENTITY_RESIDUE = re.compile(r"(?<=[:?&])amp(?:%3B|%3b)?", re.IGNORECASE)


def _strip_residue(text: str) -> str:
    return ENTITY_RESIDUE.sub("", text)


def expand_variants(url: str, max_rounds: int = MAX_ROUNDS) -> List[str]:
    """交替展开至稳定：unquote、unescape 与实体残骸剥离三者交替，集合不再增长即停。

    返回候选集合（含原串自身），顺序稳定（按发现次序）便于复现。
    """
    if not url:
        return [""]
    seen = {url}
    frontier = [url]
    for _ in range(max_rounds):
        nxt: List[str] = []
        for cur in frontier:
            for fn in (urllib.parse.unquote, html.unescape, _strip_residue):
                try:
                    variant = fn(cur)
                except Exception:  # noqa: BLE001 - 展开失败只是少一个候选
                    continue
                if variant != cur and variant not in seen:
                    seen.add(variant)
                    nxt.append(variant)
        if not nxt:
            break
        frontier = nxt
    return list(seen)


def credential_hits(url: str) -> List[str]:
    """返回该 URL 在展开候选集上命中的模式名（空 = 无凭证）。"""
    hits: List[str] = []
    for variant in expand_variants(url):
        if PATTERN_14.search(variant):
            hits.append("14词表")
        if PATTERN_SUPERSET.search(variant):
            hits.append("超集")
    # 去重保序
    out: List[str] = []
    for h in hits:
        if h not in out:
            out.append(h)
    return out


def is_credential_url(url: str) -> bool:
    """True = 该 URL（含编码变形）命中凭证词表，应丢弃。"""
    return bool(credential_hits(url))


def scan_text(text: str) -> Tuple[int, List[Tuple[int, str, List[str]]]]:
    """扫描整份文本（清单/响应体），返回 (命中条数, [(行号, URL, 命中模式)])。

    只把像 URL 的行（http/https 开头）送进判定，避免把 `#EXTINF` 属性里的
    `group-title=` 之类误判。
    """
    hits: List[Tuple[int, str, List[str]]] = []
    for lineno, raw in enumerate(text.splitlines(), start=1):
        line = raw.strip()
        if not line.lower().startswith(("http://", "https://")):
            continue
        modes = credential_hits(line)
        if modes:
            hits.append((lineno, line, modes))
    return len(hits), hits


def filter_entries(entries: Iterable) -> Tuple[List, int, List[Tuple[str, List[str]]]]:
    """S1 产物侧过滤入口：过滤任何带 ``url`` 属性的条目序列。

    返回 (保留条目, 丢弃计数, [(url, 命中模式)])。命中凭证的条目被丢弃并计数，
    由调用方落日志——**改动最小化，不重构**。
    """
    kept: List = []
    dropped: List[Tuple[str, List[str]]] = []
    for entry in entries:
        url = getattr(entry, "url", None)
        if url is None:
            url = entry.get("url", "") if isinstance(entry, dict) else ""
        modes = credential_hits(url or "")
        if modes:
            dropped.append((url, modes))
            continue
        kept.append(entry)
    return kept, len(dropped), dropped


# ---------------------------------------------------------------- 命令行自证


def _main(argv: Sequence[str]) -> int:
    if len(argv) >= 2 and argv[0] == "--url":
        url = argv[1]
        modes = credential_hits(url)
        print("URL: %s" % url)
        print("展开候选数: %d" % len(expand_variants(url)))
        if modes:
            print("判定: 命中凭证（%s）→ 丢弃" % "+".join(modes))
            return 1
        print("判定: 干净 → 保留")
        return 0
    if len(argv) >= 2 and argv[0] == "--file":
        path = argv[1]
        with open(path, encoding="utf-8", errors="replace") as fh:
            n, hits = scan_text(fh.read())
        print("文件: %s 命中凭证 URL 数: %d" % (path, n))
        for lineno, url, modes in hits:
            print("  line %d [%s] %s" % (lineno, "+".join(modes), url))
        return 1 if n else 0
    print("用法: cred_filter.py --url '<URL>' | --file <path>", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(_main(sys.argv[1:]))
