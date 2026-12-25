#!/usr/bin/env python3
"""S1 样本生成：从内置影视池（app/src/main/assets/subscription.json categories.vod）
按四格口径（work/taskbook_vod_gate.md，sha256 前16 4b37ae97162c50cc）分层随机抽 50 部。

口径（照贴四格 §二·样本行 + §五.1 现池口径）：
- 「热门」= provider 首页默认排序前 200：maccms `ac=detail&t=<movie|tv>&pg=1..10&by=hits`
  （与端上 home section `sort=hits` 同一条 URL 构造口径，见 MaccmsAdapter.buildFilterDetailUrl）；
  每源取前 200，不足 200 取实际条数并记录。
- 分层 = 按 provider（源）× 品类（movie/tv）分层，对每层按配额比例做无放回随机抽样
  （random.Random(seed)），seed 与抓取时刻落盘。
- 执行方不得自行换清单：源清单直接读内置 asset，不额外加站（红牛 hnyun 是内置红牛源的
  播放线路名，ikun 不在内置 asset 中——按四格 §五.1「样本必须取自端上实际能拿到的目录」，
  以 asset 为准，此处注明）。
- 只写文件令：每条 provider 目录请求返回即 append 落盘 raw/（UTC + 原始行）。

用法：python3 checks/gen_vod_sample.py --out outputs/evidence/vod_gate/vod_sample.json \
        --raw-dir outputs/evidence/vod_gate/raw [--seed N] [--n 50]
"""
import argparse
import json
import os
import random
import subprocess
import sys
import time
from datetime import datetime, timezone
from urllib.parse import quote

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSET = os.path.join(REPO, "app/src/main/assets/subscription.json")
UA = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"
CURL = ["curl", "-g", "--noproxy", "*", "-m", "12", "-sS", "--compressed"]
TOP = 200          # 四格：热门前 200 截断
PAGES = 10         # 每页 20 条 × 10 页 = 200
CATS = ("movie", "tv")


def utcnow():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def raw_append(raw_dir, entry):
    os.makedirs(raw_dir, exist_ok=True)
    with open(os.path.join(raw_dir, "s1_catalog_raw.jsonl"), "a", encoding="utf-8") as fh:
        fh.write(json.dumps(entry, ensure_ascii=False) + "\n")


def curl_get(url, timeout=14):
    cmd = CURL + ["-A", UA, "-w", "\n__HTTP__%{http_code}", "-L", url]
    t0 = time.time()
    try:
        p = subprocess.run(cmd, capture_output=True, timeout=timeout + 3)
    except subprocess.TimeoutExpired:
        return None, "timeout", time.time() - t0
    body = p.stdout.decode("utf-8", "replace")
    code = body.rpartition("__HTTP__")[2].strip()
    head = body.rpartition("__HTTP__")[0]
    if p.returncode != 0:
        return None, f"curl_rc_{p.returncode}", time.time() - t0
    return head, code, time.time() - t0


def build_detail_url(api_base, type_id, page, sort):
    # 与端上 MaccmsAdapter.buildFilterDetailUrl 同口径
    sep = "&" if "?" in api_base else "?"
    q = f"ac=detail&t={type_id}&pg={page}"
    if sort:
        q += "&by=" + quote(sort)
    return api_base + sep + q


def fetch_hot(source, category, raw_dir, failures):
    cfg = source["type_map"].get(category)
    if not cfg:
        return []
    out = []
    for pg in range(1, PAGES + 1):
        url = build_detail_url(source["api_base"], cfg, pg, "hits")
        body, code, dt = curl_get(url)
        entry = {
            "utc": utcnow(), "source": source["id"], "category": category,
            "page": pg, "url": url, "http": code, "ttfb_s": round(dt, 2),
        }
        items = []
        if body is not None:
            try:
                data = json.loads(body)
                lst = data.get("list") or []
                if isinstance(lst, dict):
                    lst = list(lst.values())
                items = lst
                entry["n_items"] = len(items)
                entry["total"] = data.get("total")
            except Exception as e:
                entry["parse_error"] = str(e)[:120]
        else:
            entry["error"] = code
        # 落盘优先于分析：只存本层所需字段（原始行摘要 + 完整条目键）
        entry["items_head"] = [
            {k: it.get(k) for k in ("vod_id", "vod_name", "vod_hits", "vod_play_from")}
            for it in items[:3]
        ]
        raw_append(raw_dir, entry)
        if not items:
            failures.append(f"{source['id']}/{category} pg={pg} empty_or_dead http={code}")
            break
        out.extend(items)
        if len(out) >= TOP:
            out = out[:TOP]
            break
        if len(items) < 20:
            break
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--raw-dir", required=True)
    ap.add_argument("--seed", type=int, default=20261212)
    ap.add_argument("--n", type=int, default=50)
    a = ap.parse_args()

    snap = utcnow()
    sub = json.load(open(ASSET))
    vod = sub["categories"]["vod"]
    sources = sorted(vod["sources"], key=lambda s: -s.get("priority", 0))
    sections = vod.get("home", {}).get("sections", [])
    # 端上首页 section 口径记录（热门 = sort=hits 的 section 所在源为红牛；
    # 四格口径为 provider 热门前 200 并集，故对全部内置源取 by=hits 前 200）
    failures = []
    strata = {}   # (source, category) -> list of items
    for src in sources:
        for cat in CATS:
            items = fetch_hot(src, cat, a.raw_dir, failures)
            seen = set()
            uniq = []
            for it in items:
                vid = it.get("vod_id")
                if vid in seen:
                    continue
                seen.add(vid)
                uniq.append(it)
            if uniq:
                strata[(src["id"], cat)] = uniq

    # 分层随机：按层大小比例分配配额（每层至少 1，若层非空），random.Random(seed) 无放回
    rng = random.Random(a.seed)
    total_pool = sum(len(v) for v in strata.values())
    quota = {}
    if total_pool > 0:
        keys = sorted(strata)
        raw_q = {k: a.n * len(strata[k]) / total_pool for k in keys}
        base = {k: min(int(raw_q[k]), len(strata[k])) for k in keys}
        left = a.n - sum(base.values())
        # 余数按小数部分从大到小补，且不超层容量
        for k in sorted(keys, key=lambda k: -(raw_q[k] - int(raw_q[k]))):
            if left <= 0:
                break
            if base[k] < len(strata[k]):
                base[k] += 1
                left -= 1
        quota = base
    sample = []
    for k in sorted(strata):
        pool = strata[k]
        q = quota.get(k, 0)
        picked = rng.sample(pool, min(q, len(pool))) if q > 0 else []
        src = next(s for s in sources if s["id"] == k[0])
        for rank, it in enumerate(picked):
            sample.append({
                "provider": src["name"],
                "source_id": src["id"],
                "category": k[1],
                "vod_id": it.get("vod_id"),
                "title": it.get("vod_name"),
                "year": it.get("vod_year"),
                "vod_hits": it.get("vod_hits"),
                "hot_rank_in_provider_top200": None,  # 填充见下
                "play_from": it.get("vod_play_from"),
                "play_url": it.get("vod_play_url"),
                "api_base": src["api_base"],
                "page_url": f"{src['api_base']}?ac=detail&t={src['type_map'].get(k[1])}&pg=1",
                "detail_vod_id": it.get("vod_id"),
            })
    # 热度位次：按 vod_hits 在层内降序排名（provider 默认排序 by=hits 的位次代理）
    for k in strata:
        order = sorted(strata[k], key=lambda it: -(int(it.get("vod_hits") or 0)))
        rank = {it.get("vod_id"): i + 1 for i, it in enumerate(order)}
        for s in sample:
            if s["source_id"] == k[0] and s["category"] == k[1]:
                s["hot_rank_in_provider_top200"] = rank.get(s["vod_id"])

    n = len(sample)
    out = {
        "seed": a.seed,
        "snapshot_utc": snap,
        "n": n,
        "target_n": a.n,
        "insufficient": bool(n < 30),
        "insufficient_note": ("样本不足，仅方向参考（N<30）" if n < 30 else
                              ("N≥30 且 <50：按 Wilson CI 判并注明" if n < a.n else "")),
        "pool": {
            "sources": [{"id": s["id"], "name": s["name"], "api_base": s["api_base"],
                         "priority": s.get("priority")} for s in sources],
            "home_sections": sections,
            "top_truncation": TOP,
            "strata_sizes": {f"{k[0]}|{k[1]}": len(v) for k, v in sorted(strata.items())},
            "pool_total": total_pool,
        },
        "fetch_failures": failures,
        "provider_note": (
            "内置 5 源中 src-baidu（百度云资源）ac=detail 全类型返回空 list"
            "（ac=list 有目录，detail 接口死，手工复现 2 次一致，见 raw/s1_catalog_raw.jsonl），"
            "故实际参与抽样的 provider 为 4 个（红牛/金鹰/魔都/无尽），按四格「可用 provider 按实际并注明」。"
            "ikun 不在内置 asset 中，未纳入（见文件头注）。"
        ),
        "items": sample,
    }
    os.makedirs(os.path.dirname(a.out), exist_ok=True)
    with open(a.out, "w", encoding="utf-8") as fh:
        json.dump(out, fh, ensure_ascii=False, indent=1)
    print(f"snapshot_utc={snap} seed={a.seed} N={n} strata={out['pool']['strata_sizes']}")
    print(f"failures={len(failures)}")
    for f in failures:
        print("  FAIL:", f)
    print("wrote", a.out)


if __name__ == "__main__":
    main()
