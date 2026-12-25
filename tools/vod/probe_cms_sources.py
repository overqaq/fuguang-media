#!/usr/bin/env python3
"""采集站接口实测器（绕开本机 TUN 代理的 fake-ip）。

坑（2026-12-21）：本机开着 TUN 代理时，系统 DNS 和 `dig @223.5.5.5` 都会被劫持，
所有域名都返回 198.18.x.x（fake-ip 段）。这时 `curl --noproxy '*'` 只是不走 HTTP 代理，
流量照样进 TUN，测出来的「连不上」可能是代理线路死了，不是站点死了。
而且国内 DNS 还会把一些站解析到 Facebook 段（157.240.20.18）这种污染地址。

做法：先用 DoH 拿真 IP，再用 `curl --resolve 域名:端口:真IP` 直连，
这样测出来的才是「这台机器直连这个站」的真实结果。

用法：
  python3 tools/vod/probe_cms_sources.py candidates.txt
candidates.txt 每行：线路名<TAB>接口地址
"""
from __future__ import annotations

import json
import subprocess
import sys
import time
from urllib.parse import urlsplit

UA = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"
DOH = ["https://dns.alidns.com/resolve?name={h}&type=A", "https://doh.pub/dns-query?name={h}&type=A"]


def curl(url: str, resolve: str = "", timeout: int = 12) -> tuple[str, str]:
    cmd = ["curl", "-s", "--noproxy", "*", "-m", str(timeout), "-A", UA]
    if resolve:
        cmd += ["--resolve", resolve]
    cmd += ["-w", "\n@@%{http_code}", url]
    try:
        p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout + 4)
        body, _, code = (p.stdout or "").rpartition("\n@@")
        return body, (code.strip() or "000")
    except Exception as exc:  # noqa: BLE001
        return "", f"ERR:{type(exc).__name__}"


def real_ip(host: str) -> str:
    """DoH 拿真 IP（本机 DNS 被 fake-ip 劫持，不能用）。"""
    for tpl in DOH:
        body, code = curl(tpl.format(h=host), timeout=8)
        if code != "200":
            continue
        try:
            data = json.loads(body)
        except Exception:  # noqa: BLE001
            continue
        for ans in data.get("Answer") or []:
            if ans.get("type") == 1:
                return str(ans.get("data", ""))
    return ""


def probe(line: str, api: str) -> dict:
    parts = urlsplit(api)
    host = parts.hostname or ""
    port = parts.port or (443 if parts.scheme == "https" else 80)
    ip = real_ip(host)
    resolve = f"{host}:{port}:{ip}" if ip else ""
    started = time.time()
    body, code = curl(api + "?ac=list&t=1", resolve)
    ms = int((time.time() - started) * 1000)
    stats = ""
    try:
        d = json.loads(body)
        stats = f"分类{len(d.get('class') or [])} total={d.get('total')}"
    except Exception:  # noqa: BLE001
        stats = f"非JSON({len(body)}B)" + (f" {body[:30].strip()}" if body else "")
    polluted = bool(ip) and ip.startswith(("198.18.", "157.240."))
    return {
        "line": line, "api": api, "ip": ip or "-", "code": code, "ms": ms,
        "stats": stats, "note": "DNS疑似污染" if polluted else "",
    }


def main() -> int:
    path = sys.argv[1] if len(sys.argv) > 1 else "candidates.txt"
    rows = []
    for raw in open(path, encoding="utf-8"):
        line = raw.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        name, _, api = line.partition("\t")
        if not api:
            continue
        r = probe(name.strip(), api.strip())
        rows.append(r)
        print(f"{r['line']:20} {r['code']:>3} {r['ms']:>5}ms ip={r['ip']:16} {r['stats']:34} {r['note']:12} {r['api']}", flush=True)
        time.sleep(1.0)
    ok = [r for r in rows if r["code"] in ("200", "206")]
    print(f"\n合计 {len(rows)} 个候选，可用 {len(ok)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
