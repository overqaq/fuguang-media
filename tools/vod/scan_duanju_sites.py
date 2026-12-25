#!/usr/bin/env python3
"""短剧采集站海选：ac=list 只看「有没有短剧叶子分类」，为 probe_duanju.py 挑候选。

用法：python3 tools/vod/scan_duanju_sites.py [候选文件] [输出文件]
候选文件每行：源名<TAB>接口地址
"""
from __future__ import annotations

import json
import subprocess
import sys
import time
from urllib.parse import urlsplit

UA = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"
DOH = ["https://dns.alidns.com/resolve?name={h}&type=A", "https://doh.pub/dns-query?name={h}&type=A"]
KEYS = ("短剧", "女频", "男频", "爽", "擦边", "古装仙侠", "现代都市", "穿越", "言情", "重生", "脑洞", "都市")


def curl(url: str, resolve: str = "", timeout: int = 10) -> tuple[str, str]:
    cmd = ["curl", "-s", "--noproxy", "*", "-m", str(timeout), "-A", UA]
    if resolve:
        cmd += ["--resolve", resolve]
    cmd += ["-w", "\n@@%{http_code}", url]
    try:
        p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout + 3)
        body, _, code = (p.stdout or "").rpartition("\n@@")
        return body, (code.strip() or "000")
    except Exception as exc:  # noqa: BLE001
        return "", f"ERR:{type(exc).__name__}"


def real_ip(host: str) -> str:
    for tpl in DOH:
        body, code = curl(tpl.format(h=host), timeout=6)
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


def main() -> int:
    path = sys.argv[1] if len(sys.argv) > 1 else "candidates.txt"
    out = sys.argv[2] if len(sys.argv) > 2 else ""
    winners = []
    for raw in open(path, encoding="utf-8"):
        line = raw.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        name, _, api = line.partition("\t")
        name, api = name.strip(), api.strip()
        parts = urlsplit(api)
        host = parts.hostname or ""
        port = parts.port or (443 if parts.scheme == "https" else 80)
        ip = real_ip(host)
        resolve = f"{host}:{port}:{ip}" if ip else ""
        body, code = curl(api + "?ac=list", resolve)
        if code != "200":
            print(f"{name:16} {code:>3} 不可用 ip={ip or '-'}", flush=True)
            continue
        try:
            data = json.loads(body)
        except Exception:  # noqa: BLE001
            print(f"{name:16} 200 非JSON({len(body)}B)", flush=True)
            continue
        classes = data.get("class") or []
        hits = [c for c in classes if any(k in (c.get("type_name") or "") for k in KEYS)]
        print(f"{name:16} 200 分类{len(classes):<3} 短剧类{len(hits):<3} "
              f"{[(c['type_id'], c['type_name']) for c in hits][:6]}", flush=True)
        if hits:
            winners.append((name, api))
        time.sleep(0.3)
    print(f"\n有短剧分类的站点 {len(winners)} 个")
    if out:
        with open(out, "w", encoding="utf-8") as handle:
            for name, api in winners:
                handle.write(f"{name}\t{api}\n")
        print(f"候选已写入 {out}")
    return 0


main()
