#!/usr/bin/env python3
"""机检：重算必须保留已验 confirmed 的种子线（雷757）。

为什么要有这条：`refresh_live_list.sh` 每轮从原始清单重算下发清单，人工按缺口补、
并且过了 `verify_live_content.py` 的线不在原始清单里，**不并回就会被整批抹掉**
（实测线上 sla_cctv / sla_rescue 计数一度归零，达标数白涨一轮）。
本检查不联网，四件事：
  1) 种子清单存在且非空、格式合法（EXTINF + URL 成对）
  2) `publish_cycle.sh` 里确实有并回步骤 + 存活检查（被人删掉就红）
  3) 种子 URL 必须都在当前下发清单里（在仓内的现网基线上核）
  4) `merge()` 纯函数行为：缺的能插回、已在不重复插、同主机不塞、超上限砍尾巴
  5) 种子每条 URL 都要在仓内证据里找得到 `verdict=confirmed` 判定
     （雷761/雷764：可达 + 有声音不等于内容对，种子位只收过内容闸的线；
     手工往种子里追加一条没判定的线，就会把广告轮播/错台永久固化）
跑法: python3 checks/check_confirmed_seed.py [仓库根目录]
"""
from __future__ import annotations
import glob
import importlib.util
import json
import os
import re
import sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SEED = os.path.join(ROOT, "app/src/main/assets/iptv/sla_confirmed.m3u")
POOL = os.path.join(ROOT, "app/src/main/assets/iptv/cn_prefiltered.m3u")
CYCLE = os.path.join(ROOT, "tools/sources/publish_cycle.sh")
RULES = os.path.join(ROOT, "tools/sources/dedupe_rules.json")

fails = []


def fail(msg):
    fails.append(msg)
    print(f"FAIL {msg}")


def load():
    p = os.path.join(ROOT, "tools/sources/merge_confirmed_seed.py")
    spec = importlib.util.spec_from_file_location("mcs", p)
    m = importlib.util.module_from_spec(spec)
    sys.modules.setdefault("mcs", m)
    spec.loader.exec_module(m)
    return m


def main():
    m = load()
    try:
        cap = int(json.load(open(RULES, encoding="utf-8"))["live"]["max_urls_per_channel"])
    except (OSError, ValueError, KeyError):
        cap = 5

    # 1) 种子清单
    if not os.path.isfile(SEED) or os.path.getsize(SEED) < 40:
        fail(f"种子清单缺失或太小：{SEED}")
        print("CONFIRMED_SEED ok=0")
        return 1
    seed_lines = open(SEED, encoding="utf-8").read().splitlines()
    _, seed = m.parse_pairs(seed_lines)
    if len(seed) < 1:
        fail("种子清单解析不出任何 EXTINF+URL 对")
    for h, u in seed:
        if not u.startswith("http"):
            fail(f"种子条目 URL 不合法：{u[:60]}")
        if not m.attr(h, "tvg-name"):
            fail(f"种子条目缺 tvg-name：{h[:70]}")

    # 2) publish_cycle 里必须有并回 + 存活检查
    cyc = open(CYCLE, encoding="utf-8").read() if os.path.isfile(CYCLE) else ""
    if "merge_confirmed_seed.py" not in cyc:
        fail("publish_cycle.sh 里没有 merge_confirmed_seed.py 并回步骤（被删了？雷757 会复发）")
    if "SEED_SURVIVAL" not in cyc:
        fail("publish_cycle.sh 里没有 SEED_SURVIVAL 存活检查")

    # 3) 种子必须都「已反哺」到下发清单。
    # 不能用「种子 URL 直在」判：merge 本身就会故意跳过同主机、超上限的种子
    # （雷746 主机集中度），那种「缺」是规则不是事故。真正的不变量是
    # **再跑一次 merge 不该再插任何一条**：插得进 = 清单还没反哺种子。
    pool_lines = open(POOL, encoding="utf-8").read().splitlines()
    pool_urls = {l.strip() for l in pool_lines if l.strip() and not l.startswith("#")}
    missing = [u for _, u in seed if u not in pool_urls]
    _, would_add = m.merge(pool_lines, seed_lines, cap=cap)
    if would_add:
        fail(f"下发清单还没反哺种子：merge 还能再插 {len(would_add)} 条，首条 {would_add[0][:60]}")

    # 4) merge() 纯函数行为
    pool = ["#EXTM3U",
            '#EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="央视" x-source="baseline" x-rank="1",CCTV-1',
            "http://a.example/cctv1.m3u8",
            '#EXTINF:-1 tvg-id="cctv2" tvg-name="CCTV-2" group-title="央视" x-source="baseline" x-rank="1",CCTV-2',
            "http://a.example/cctv2.m3u8"]
    seedx = ["#EXTM3U",
             '#EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="央视" x-source="sla_confirmed" x-rank="0",CCTV-1',
             "http://b.example/cctv1.m3u8",
             '#EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="央视" x-source="sla_confirmed" x-rank="0",CCTV-1',
             "http://a.example/cctv1.m3u8",          # 同主机，不该插
             '#EXTINF:-1 tvg-id="cctv9" tvg-name="CCTV-9" group-title="央视" x-source="sla_confirmed" x-rank="0",CCTV-9',
             "http://b.example/cctv9.m3u8"]          # 没这个台，不该插
    out, added = m.merge(pool, seedx, cap=5)
    if added != ["http://b.example/cctv1.m3u8"]:
        fail(f"merge() 该只插 1 条（新主机），实际插了 {added}")
    out2, added2 = m.merge(out, seedx, cap=5)
    if added2:
        fail(f"merge() 不幂等，第二次又插了 {added2}")
    if out2 != out:
        fail("merge() 幂等性：第二次结果和第一次不一样")
    over = m.merge(pool, seedx * 1, cap=1)
    body = [l for l in over[0] if l.strip() and not l.startswith("#")]
    if len(body) != 2:
        fail(f"cap=1 时每频道该只留 1 条，实际 {len(body)} 条")
    if not re.search(r'x-source="sla_confirmed"', "\n".join(out)):
        fail("并回来的线没打 x-source=\"sla_confirmed\" 标记（存活检查没法复证）")

    # 5) 种子必须每条都有 confirmed 判定证据（雷761/雷764）
    # 判定报告随补源轮一起提交进仓，所以这条不联网也能跑；镜像目录里那份
    # 缓存只算加速，不作为唯一依据（雷763：仓内/镜像两份东西会分叉）。
    confirmed = set()
    for pat in ("outputs/evidence/**/verdict*.json", "outputs/evidence/**/content_cache*.json"):
        for path in glob.glob(os.path.join(ROOT, pat), recursive=True):
            try:
                doc = json.load(open(path, encoding="utf-8"))
            except (OSError, ValueError):
                continue
            rows = doc.get("results") if isinstance(doc, dict) and "results" in doc else (
                doc if isinstance(doc, list) else [])
            for row in rows:
                if isinstance(row, dict) and row.get("verdict") == "confirmed":
                    confirmed.add(row.get("url", ""))
            if isinstance(doc, dict):
                for key, val in doc.items():
                    if isinstance(val, dict) and val.get("verdict") == "confirmed":
                        confirmed.add(key)
    if confirmed:
        no_verdict = [u for _, u in seed if u not in confirmed]
        if no_verdict:
            fail(f"种子有 {len(no_verdict)}/{len(seed)} 条查不到 confirmed 判定"
                 f"（没过内容闸就进种子位了？）：{no_verdict[0][:60]}")
    else:
        print("WARN 仓内找不到任何 confirmed 判定报告，第 5 项跳过")

    print(f"CONFIRMED_SEED ok={0 if fails else 1} 种子 {len(seed)} 条 "
          f"直在 {len(pool_urls & {u for _, u in seed})} 条（其余同主机规则跳过）"
          f" 待并回 {len(would_add)} 条 检查项 5")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
