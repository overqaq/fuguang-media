#!/usr/bin/env python3
"""看门狗报警/派单判据：把「测量噪声」和「真掉线」分开（第九轮）。

背景（第八轮实证）：SLA 达标数本身随网络抖——推送前两轮 27/27，推送后两轮各 26/27，
**缺的台还不固定**（一轮山东、一轮 CCTV-8），直探证明是抖动窗口不是真缺口。
老判据只看「缺口签名变没变」（`changed=True` 就报警+派单），于是网络抖一下就
派一张补源单，追的是幻影缺口。老板原话是「出问题了再跳出来」，网络抖一下不算出问题。

判据（四条，`decide()` 里逐条对应）：
  1) **持续才报**：同一台连续两轮都在、且 gap 不小于上轮 → 报警+派单。
     第一轮只记日志（进 pending），不报警不派单。
  2) **抖动不报**：两轮缺的台不同 → 新出现的台各自算第一轮（进 pending），都不报警。
  3) **变大立刻报**：已经报过的台（confirmed）gap 变大，或 pending 里的台 gap 变大 →
     立刻报警，不等第二轮；这条不被「签名不同」吞掉。
     注意「变大」按**单台**算，不按「坏台数变多」算：新坏台是第一次观测，
     本身无从判断是抖动还是真坏，必须过第二轮（否则又回到追幻影缺口）。
  4) **抖动窗口护栏**：单轮坏台数比上轮多 ≥ `FLAP_JUMP`（默认 3）时判为抖动窗口，
     只记日志不报警，本轮整体重新算第一轮。真整体掉线会在下一轮因签名重复而确认报警，
     只晚一轮，不会漏。第八轮 r8c/r8d（各缺不同台、audio_calls=108、secs 526/746）
     和 18:34→20:36（2 台→5 台）就是这一类。

节流与老逻辑不回退：报警 6h / 派单 4h 的重复抑制仍在（`worsen` 例外，变坏必须再报）；
「工位忙不记 dispatch_at、下轮补派」由调用方 `source_sla_watch.sh` 保留；
达标（无缺口）完全静默。
"""
from __future__ import annotations

import argparse
import json
import os
import time

FLAP_JUMP = 3          # 单轮坏台数比上轮多这么多就判抖动窗口（判据 4）
RE_ALERT_S = 6 * 3600  # 同类缺口重复报警抑制（老逻辑，不许回退）
RE_DISPATCH_S = 4 * 3600


def parse_sig(sig: str) -> dict:
    """`台名:gap,台名:gap` → {台名: gap}；空串 → {}。"""
    out = {}
    for part in (sig or "").split(","):
        part = part.strip()
        if not part:
            continue
        name, _, g = part.rpartition(":")
        if not name:
            continue
        try:
            out[name] = int(g)
        except ValueError:
            out[name] = 1
    return out


def decide(prev: dict, gaps: dict, now: float | None = None, force: bool = False,
           re_alert_s: int = RE_ALERT_S, re_dispatch_s: int = RE_DISPATCH_S,
           flap_jump: int = FLAP_JUMP) -> dict:
    """返回 {alert, dispatch, branch, note, state}。state 是本轮要落盘的新状态。"""
    now = time.time() if now is None else now
    prev = prev or {}
    pending = {k: int(v) for k, v in (prev.get("pending") or {}).items()}
    confirmed = {k: int(v) for k, v in (prev.get("confirmed") or {}).items()}
    prev_fail = int(prev.get("fail_count") or 0)
    names = set(gaps)

    new_confirmed = {n: confirmed[n] for n in names if n in confirmed}
    state = {"status": "fail" if gaps else "pass", "fail_count": len(gaps),
             "sig": ",".join(f"{k}:{v}" for k, v in sorted(gaps.items())),
             "at": now}

    if not gaps:
        state.update(pending={}, confirmed={})
        return {"alert": False, "dispatch": False, "branch": "pass",
                "note": "达标，静默", "state": state}

    worsen = sorted(n for n in names
                    if (n in confirmed and gaps[n] > confirmed[n])
                    or (n in pending and gaps[n] > pending[n]))
    # 「持续」的参照物是**已知缺口**（pending 或已报过的 confirmed）：
    # 只看 pending 的话，确认后的下一轮会把同一个缺口当成「新坏台」，
    # 老逻辑里「同一缺口超过 6h 再报一次」就永远出不来。
    known = {**confirmed, **pending}
    persist = sorted(n for n in names if n in known and gaps[n] >= known[n])
    flap = prev_fail > 0 and (len(gaps) - prev_fail) >= flap_jump

    if flap:
        branch, why = "flap", f"坏台数 {prev_fail}→{len(gaps)}（+{len(gaps)-prev_fail}≥{flap_jump}）判抖动窗口"
    elif worsen:
        branch, why = "worsen", f"缺口变大立刻报：{'、'.join(f'{n}→{gaps[n]}' for n in worsen)}"
    elif persist:
        branch, why = "persist", f"连续两轮同缺口：{'、'.join(f'{n}缺{gaps[n]}' for n in persist)}"
    else:
        branch, why = "new", f"新坏台第一轮只记不报：{'、'.join(sorted(names))}"

    should = bool(force or branch in ("worsen", "persist"))
    alert_age = now - float(prev.get("alert_at") or 0)
    disp_age = now - float(prev.get("dispatch_at") or 0)
    throttled = []
    # 报警 6h / 派单 4h 两个节流各自独立（老逻辑如此，不许回退）；
    # worsen 是「变坏了」这个新事实，不受节流管。
    alert = should and (force or branch == "worsen" or alert_age >= re_alert_s)
    dispatch = should and (force or branch == "worsen" or disp_age >= re_dispatch_s)
    if should and not alert and not force:
        throttled.append(f"报警被 {re_alert_s//3600}h 节流压住（距上次 {int(alert_age/60)}min）")
    if should and not dispatch and not force:
        throttled.append(f"派单被 {re_dispatch_s//3600}h 节流压住（距上次 {int(disp_age/60)}min）")

    if branch in ("persist", "worsen"):
        for n in names:
            new_confirmed[n] = gaps[n]
        new_pending = {}
    else:
        new_pending = {n: gaps[n] for n in names if n not in new_confirmed}
    state.update(confirmed=new_confirmed, pending=new_pending)
    if throttled:
        why += "；" + "；".join(throttled)
    return {"alert": alert, "dispatch": dispatch, "branch": branch, "note": why, "state": state}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--state", required=True, help="watch_state.json 路径（读+写回判据字段）")
    ap.add_argument("--sig", required=True, help="本轮缺口签名 台名:gap,台名:gap")
    ap.add_argument("--force", action="store_true", help="--force-alert：无条件报警")
    args = ap.parse_args()
    try:
        prev = json.load(open(args.state, encoding="utf-8"))
    except (OSError, ValueError):
        prev = {}
    r = decide(prev, parse_sig(args.sig), force=args.force)
    # 只回写判据字段，alert_at / dispatch_at 由调用方在真投出去之后写（雷：工位忙不能记）
    st = dict(prev)
    st.update(r["state"])
    os.makedirs(os.path.dirname(os.path.abspath(args.state)), exist_ok=True)
    json.dump(st, open(args.state, "w", encoding="utf-8"), indent=1)
    print("1" if r["alert"] else "0")
    print("1" if r["dispatch"] else "0")
    print(f"branch={r['branch']} {r['note']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
