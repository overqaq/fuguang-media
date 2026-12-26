#!/usr/bin/env python3
"""直播源 SLA 看门狗（老板 2026-12-23 01:59 硬性要求）。

老板原话：「我的硬性要求是央视和热门电视台至少有 3 个可以用的活源，
其他电视台至少有一个活着的源，达不到就一直找。」

口径（写死在这里，别靠自觉）：
  - 一条「可以用的活源」= 同时过三关：
      ① 可达：m3u8 拉到且有真实分片（首分片 >=50KB），或裸流能拿到 >=32KB
      ② 有声音：有音轨 + 编码在安卓白名单内 + mean_volume > -60dB
      ③ 不是广告轮播（短循环不推进）—— 由 verify_live_content 的缓存判定提供，
         本脚本默认信任闸门已剔过的线上清单，只补 ①②
  - 央视（频道名含 CCTV/央视）与 hot=True 的台：可用活源 >= 3
  - 其他台：可用活源 >= 1
  - 任一不达标 → 退出码 1，报告里列出缺几条、缺哪个台

分母口径（老板 2026-12-23 14:25 收窄，正本 `tools/sources/sla_scope_rules.json`）：
  CCTV 付费子频道（第一剧场/风云系/世界地理/CHC 等）、CGTN 多语种、CETV1
  **不补源、不报警、不算缺口**，在探测前就剔除（名单写在配置里，不在代码里硬编码）。
  实际分母 = 央视主频道 + 热门卫视（2026-12-23 再收窄：其他小电视台不再维护）。

数据源：线上下发清单 GET ${FUGUANG_VPS_HTTP}/v1/sources（端上真正消费的），
      可用 --asset 换成本地 m3u 做对照。

用法:
  python3 tools/sources/check_source_sla.py                     # 全量
  python3 tools/sources/check_source_sla.py --only-hot          # 只测央视主频道+热门卫视（快）
  python3 tools/sources/check_source_sla.py --no-audio          # 只测可达，不验音频（最快）
产物:
  outputs/evidence/source_sla/latest.json   机器读（盯工读这份）
  outputs/evidence/source_sla/latest.md     人读摘要
  outputs/evidence/source_sla/audio_cache.json  音频判定缓存（默认 24h）
退出码: 0=达标 1=不达标 2=探测本身出错（清单拉不到等）
"""
from __future__ import annotations

import argparse
import concurrent.futures
import datetime as dt
import json
import os
import re
import subprocess
import sys
import time
from collections import defaultdict

# 仓库根：脚本所在目录的上两级。launchd 跑的是 Documents 外的镜像（TCC 拦 Documents），
# 写死路径会让镜像轮和仓库轮读到两份东西（雷720 同族）。可用 FUGUANG_REPO 覆盖。
REPO = os.environ.get("FUGUANG_REPO") or os.path.dirname(os.path.dirname(os.path.dirname(
    os.path.abspath(__file__))))
sys.path.insert(0, os.path.join(REPO, "tools", "liveaudit"))
from probe_live_sources import PLAYLIST_MARK_RE, SEG_RE  # noqa: E402  复用同一判活正则
# 频道名归一函数用采集端那一份（tools/prefilter），不在 SLA 里另写一份：
# 两份归一规则一旦漂移，SLA 算的台和池子里的台就对不上（雷742/雷754 同族）。
sys.path.insert(0, os.path.join(REPO, "tools", "prefilter"))
from prefilter_iptv import normalize_channel  # noqa: E402  马甲名归母台（含 channel_aliases.json）
from seed_evict import update_ledger  # noqa: E402  死线台账（第十轮，雷792）

VPS = os.environ.get("FUGUANG_VPS_HTTP", "https://api.example.com")
UA = ("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")
FFPROBE = os.environ.get("FUGUANG_FFPROBE", os.path.expanduser("~/.local/bin/ffprobe"))
FFMPEG = os.environ.get("FUGUANG_FFMPEG", os.path.expanduser("~/.local/bin/ffmpeg"))
# 产物固定落 launchd 镜像目录（定时轮的家），仓库里手动跑也写同一份，
# 免得两份 latest.json 让盯工读错（雷720 同族）。
OUT_DIR = os.environ.get("FUGUANG_SLA_DIR") or os.path.expanduser(
    "~/fanqie-source-cycle/outputs/evidence/source_sla")
AUDIO_CACHE = os.path.join(OUT_DIR, "audio_cache.json")
LEDGER = os.path.join(OUT_DIR, "reach_ledger.json")   # 逐条可达台账（第十轮，雷792 的地基）

# 安卓官方保证支持的音频编码（雷729：mp2 不在内，手机解不了=没声音）
ANDROID_AUDIO = {
    "aac", "mp4a", "mp3", "mp3adu", "mp3adufloat", "mp3float", "mp3on4",
    "mp3on4float", "flac", "opus", "vorbis", "pcm_s16le", "pcm_s16be",
    "pcm_s24le", "pcm_f32le", "amrnb", "amrwb", "evrc", "qcelp", "alac",
}
SILENCE_DB = -60.0
# 雷831：`no_audio` 的缓存寿命单独缩短（其余结论按 --cache-hours 默认 24h）。
NO_AUDIO_TTL_HOURS = 2.0
MIN_HOT = 3
MIN_OTHER = 1
# 达标分母口径正本（老板 2026-12-23 14:25 收窄、12-23 再收窄：只算央视主频道 + 热门卫视）。
# 名单写在 sla_scope_rules.json，不在代码里硬编码（雷742/雷754：同一个口径值必须一处定义）。
SCOPE_RULES = os.path.join(REPO, "tools", "sources", "sla_scope_rules.json")
# 雷765：音频判定里哪些是「确定性结论」（可以进缓存、不用重探），
# 哪些是「探测本身没跑成」（瞬时，必须重探且不进缓存）。
_DETERMINISTIC_FAIL = re.compile(r"^(bad_audio_codec|no_audio|silent_audio)")
_TRANSIENT_FAIL = re.compile(r"_fail$|^exception|^timeout")   # 用 search：`ffprobe_fail` 的 _fail 在尾部


def is_cctv(name: str, group: str) -> bool:
    s = f"{name} {group}".upper()
    return "CCTV" in s or "央视" in s


def probe_alive(url: str, timeout: int, attempts: int = 3) -> dict:
    """可达性：拉清单/裸流 + 首分片复核，失败重拉 attempts 次。

    两处必须这么写：
    ① GSLB 地址（gslb/zbdq5.m3u8?id=、/live/xxxhd.m3u8）每次 302 到不同后端，有死有活，
       一次连不上不能判死线（雷732）；
    ② 302 换 host 后分片是相对路径，要按**跳转后的最终地址**解析，按原地址拼会 404 误杀（雷734）。
    """
    last: dict = {"ok": False, "kind": "unknown"}
    for i in range(max(1, attempts)):
        last = _probe_once(url, timeout)
        if last.get("ok"):
            return last
        if i + 1 < max(1, attempts):
            time.sleep(2)
    return last


def _probe_once(url: str, timeout: int) -> dict:
    cmd = ["curl", "-sS", "--noproxy", "*", "--compressed", "-L", "--max-redirs", "3",
           "--max-time", str(timeout), "--max-filesize", str(2 * 1024 * 1024),
           "-A", UA, "-o", "-", "-w", "\n@@CODE=%{http_code} SIZE=%{size_download} FIN=%{url_effective}",
           url]
    try:
        p = subprocess.run(cmd, capture_output=True, timeout=timeout + 3)
    except subprocess.TimeoutExpired:
        return {"ok": False, "kind": "timeout"}
    out = p.stdout.decode("utf-8", "replace")
    import re as _re
    m = _re.search(r"@@CODE=(\d+) SIZE=(\d+) FIN=(.*)$", out, _re.S)
    code = m.group(1) if m else ""
    body = out[: m.start()] if m else out
    size = int(m.group(2)) if m else len(body)
    final = m.group(3).strip() if m else url
    if not code.startswith("2"):
        return {"ok": False, "kind": "http", "http": code}
    head = body[:4096]
    if PLAYLIST_MARK_RE.search(head) or SEG_RE.search(head):
        segs = [l.strip() for l in body.splitlines() if l.strip() and not l.startswith("#")]
        if not segs:
            return {"ok": False, "kind": "noseg"}
        seg = segs[0]
        seg_url = seg if seg.startswith("http") else final.rsplit("/", 1)[0] + "/" + seg.lstrip("/")
        sp = subprocess.run(["curl", "-sS", "--noproxy", "*", "-L", "--max-redirs", "3",
                             "--max-time", str(timeout), "-A", UA, "-o", "/dev/null",
                             "-w", "%{http_code} %{size_download}", seg_url],
                            capture_output=True, timeout=timeout + 3)
        cols = (sp.stdout or b"").decode().split()
        scode = cols[0] if cols else ""
        ssize = int(float(cols[1])) if len(cols) > 1 else 0
        if scode.startswith("2") and ssize >= 50 * 1024:
            return {"ok": True, "kind": "playlist+seg", "bytes": ssize, "final": final}
        return {"ok": False, "kind": "noseg", "http": scode, "bytes": ssize}
    if size >= 32 * 1024:
        return {"ok": True, "kind": "media", "bytes": size, "final": final}
    return {"ok": False, "kind": "thin", "bytes": size}


# 雷778：SLA 的「可用」原来只验可达+音频，`cctv8k`（CCTV-8K 超高清）冒充 CCTV-8
# 也能计入达标，还占同主机坑位把真线挡在池外。这一层把台名对不上的剔掉。
# 只认两种硬证据，不做模糊猜测（误剔比漏剔贵）：
#   ①内容闸判定（verdict）：wrong_channel / ad_loop 直接剔，confirmed 直接放行；
#   ②没判定过的，用 URL 里的台名 token 兜（雷761 字母后缀家族）。
UHD_SUFFIX_RE = re.compile(r"(4k|8k)$", re.I)
CCTV_TOKEN_RE = re.compile(r"cctv[\s\-_]?0?(\d{1,2})([a-z\+＋]*)", re.I)


def url_channel_token(url: str) -> str:
    """从 URL 里提 CCTV 台名 token（`cctv8k`、`G_CCTV-8-HQ`、`cctv15hd`）；提不出返回 ""。
    tsfile 那种 `/tsfile/live/0008_1.m3u8` 没台名，返回空串，呷不到判定就不误剔。"""
    m = CCTV_TOKEN_RE.search(os.path.basename(url.split("?")[0]) or url)
    return m.group(0) if m else ""


def content_reject(url: str, channel: str, verdicts: dict) -> str:
    """这条线能不能算这个台的可用活源？返回拒因，"" 表示不拒。"""
    v = verdicts.get(url) or {}
    verdict = str(v.get("verdict", ""))
    if verdict in ("wrong_channel", "ad_loop"):
        return f"content:{verdict}"
    if verdict == "confirmed":
        return ""
    tok = url_channel_token(url)
    if not tok:
        return ""
    t_norm = normalize_channel(tok)
    c_norm = normalize_channel(channel)
    if t_norm == c_norm:
        return ""
    tm = CCTV_TOKEN_RE.search(tok)
    cm = CCTV_TOKEN_RE.search(c_norm) or CCTV_TOKEN_RE.search(channel)
    if not (tm and cm):
        return ""
    if tm.group(1) != cm.group(1):
        return f"token:{t_norm}!={c_norm}"
    # 号数相同但归一不等：只有清晰度家族后缀（4k/8k）算不同台，
    # `cctv5plus` 这种写法后缀不当不同台处理（CCTV-5+ 的常见写法，误剔会假摔）
    if UHD_SUFFIX_RE.search(t_norm) and not UHD_SUFFIX_RE.search(c_norm):
        return f"token:{t_norm}!={c_norm}"
    return ""


def cache_key_to_url(key: str) -> str:
    """判定缓存的键还原成 URL（雷819）。

    `verify_live_content.py` 的缓存键是 `id|name|url` 三段复合键，而 `content_reject`
    按 URL 查判定。整键当 URL 用 → 573 条判定一条也查不中，confirmed 的硬证据全丢，
    只能退回 URL token 猜台名 → 已验明台标的线被当冒充台踢掉（实测 CCTV-8 的
    `live/cctv8k.m3u8` 被判 `token:cctv8k!=cctv8`，内容闸其实早判过 confirmed）。
    """
    return key.rsplit("|", 1)[-1] if "|" in key else key


def load_content_verdicts(paths: list) -> dict:
    """收内容判定：仓内 `verdict*.json` + 镜像 `content_cache.json`。
    读不到不拦轮（退回只靠 URL token 兜），但会在日志里说。"""
    out: dict = {}
    for path in paths:
        if not os.path.isfile(path):
            continue
        try:
            doc = json.load(open(path, encoding="utf-8"))
        except (OSError, ValueError):
            continue
        rows = doc.get("results") if isinstance(doc, dict) and "results" in doc else (
            doc if isinstance(doc, list) else [])
        for row in rows:
            if isinstance(row, dict) and row.get("url"):
                out[row["url"]] = {"verdict": row.get("verdict", ""),
                                    "channel": row.get("channel", "")}
        if isinstance(doc, dict):
            for key, val in doc.items():
                if not (isinstance(val, dict) and "verdict" in val):
                    continue
                parts = key.split("|")
                url = cache_key_to_url(key)
                if not url:
                    continue
                out[url] = {"verdict": val.get("verdict", ""),
                            "channel": val.get("channel")
                            or (parts[1] if len(parts) >= 3 else "")}
    return out


def default_verdict_paths() -> list:
    pats = [os.path.join(REPO, "outputs/evidence/sla_cctv_20261223/verdict_t2v.json"),
            os.path.expanduser("~/fanqie-source-cycle/outputs/evidence/source_cycle/content_cache.json"),
            os.path.join(REPO, "outputs/evidence/source_cycle/content_cache.json")]
    return [p for p in pats if os.path.isfile(p)]


def second_reach_round(jobs: list, reach: dict, probe, delay: float = 15.0,
                       timeout: float = 6.0, workers: int = 6,
                       sleeper=time.sleep, log=None) -> list:
    """雷785：只对**第一轮判不可达**的线补第二轮可达。

    GSLB/跳转族（302/301、一次连不上）本来就是一次探不上的老毛病（雷732 明确要
    两轮、间隔 15s），而 SLA 以前只探一轮——同一批线在筛查脚本里算活、在 SLA 里算死，
    达标数就随抖动上下跳（实测 CCTV-8 单轮判 2/3，直探三条音频全过）。
    全量不重跑（控制时长），判定口径不变：还是同一个 `probe`。
    返回被第二轮救回的 (ci, ui) 列表。
    """
    failed = [j for j in jobs if not reach.get((j[0], j[1]))]
    if not failed or delay < 0:
        return []
    if log:
        log(f"SLA_REACH 第二轮补探 {len(failed)} 条（第一轮不可达，间隔 {delay:.0f}s）", flush=True)
    if delay:
        sleeper(delay)
    rescued: list = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, workers)) as ex:
        futs = {ex.submit(probe, j[2], timeout): j for j in failed}
        for fut in concurrent.futures.as_completed(futs):
            j = futs[fut]
            try:
                ok2 = bool(fut.result().get("ok"))
            except Exception:  # noqa: BLE001
                ok2 = False
            if ok2:
                reach[(j[0], j[1])] = True
                rescued.append((j[0], j[1]))
                if log:
                    log(f"SLA_REACH 二轮救回 {j[2][:70]}", flush=True)
    return rescued


def requirement(ch: dict) -> int:
    return MIN_HOT if (ch.get("hot") or is_cctv(ch.get("name", ""), ch.get("group", ""))) else MIN_OTHER


def load_allowed_channels(path: str) -> set:
    """直播白名单：main_cctv_channels + hot_satellite_channels（归一后 id）。
    与端上 LiveScope 同口径；读不到时返回空集并退回旧的剔除规则口径。"""
    try:
        raw = json.load(open(path, encoding="utf-8"))
    except (OSError, ValueError) as exc:
        print(f"SLA_SCOPE allowlist_missing path={path} err={exc}", flush=True)
        return set()
    names = list(raw.get("main_cctv_channels") or []) + \
        list(raw.get("hot_satellite_channels") or [])
    return {normalize_channel(str(n)) for n in names if str(n).strip()}


def apply_scope_allowlist(chans: list, allowed: set) -> tuple:
    """只保留白名单内的台（按 normalize_channel 归一后比对），并统一标 hot=True
    （央视主频道 + 热门卫视都按 >=3 条可用活源要求）。返回 (kept, dropped_count)。"""
    if not allowed:
        return chans, 0
    kept = []
    for c in chans:
        if normalize_channel(str(c.get("name", ""))) in allowed:
            c = dict(c)
            c["hot"] = True
            kept.append(c)
    return kept, len(chans) - len(kept)


def load_scope(path: str) -> list:
    """读分母剔除规则 → [(id, reason, [编译好的正则])]。文件缺失/坏掉不拦轮，
    只是不剔除（口径退回旧的「央视系全算」），并在日志里明说。"""
    try:
        raw = json.load(open(path, encoding="utf-8"))
    except (OSError, ValueError) as exc:
        print(f"SLA_SCOPE ok=0 读不到剔除规则（{exc}），本轮不剔除、退回全央视系口径", flush=True)
        return []
    import re as _re
    rules = []
    for item in raw.get("exclusions", []):
        pats = [_re.compile(p, _re.I) for p in item.get("name_regex", [])]
        if pats:
            rules.append((item.get("id", ""), item.get("reason", ""), pats))
    return rules


def exclusion_id(ch: dict, rules: list) -> tuple:
    """命中哪条剔除规则 → (规则id, 理由)；不在剔除范围返回 ("", "")。"""
    name = str(ch.get("name", ""))
    for rid, reason, pats in rules:
        if any(p.search(name) for p in pats):
            return rid, reason
    return "", ""


def merge_alias_channels(chans: list) -> tuple:
    """马甲名归进母台（主管 2026-12-23 15:2x 裁定，别名正本
    `tools/prefilter/channel_aliases.json`，归一函数跟采集端同一个）。

    归一后同名的频道 URL 取并集（按 URL 去重），所以母台可用源**只增不减**；
    母台选归一 key == 自己 id 的那个（`cctv4` 而不是 `cctv4欧洲`），同权重取条数多的。
    雷754 的正解就这条：马甲名该归一，不是给马甲单独凑 3 条线。
    返回 (归一后的频道列表, [(母台名, [被并的台名])])。"""
    groups: dict[str, list] = {}
    for c in chans:
        groups.setdefault(normalize_channel(str(c.get("name", ""))), []).append(c)
    merged, merges = [], []
    for key, grp in groups.items():
        if len(grp) == 1:
            merged.append(grp[0])
            continue
        grp.sort(key=lambda c: (str(c.get("id", "")).lower() != key, -len(c.get("urls", []))))
        base = dict(grp[0])
        seen = {u["url"] for u in base["urls"]}
        absorbed = []
        for other in grp[1:]:
            absorbed.append(str(other.get("name")))
            for u in other.get("urls", []):
                if u["url"] not in seen:
                    seen.add(u["url"])
                    base["urls"] = base["urls"] + [u]
        base["merged_from"] = absorbed
        merged.append(base)
        merges.append((str(base.get("name")), absorbed))
    return merged, sorted(merges)


def fetch_online(url: str, timeout: int = 25) -> list[dict]:
    p = subprocess.run(["curl", "-sS", "--noproxy", "*", "-m", str(timeout), url],
                       capture_output=True, text=True)
    if p.returncode != 0 or not p.stdout.strip():
        raise RuntimeError(f"fetch failed rc={p.returncode} {p.stderr[:200]}")
    d = json.loads(p.stdout)
    chans = d["categories"]["iptv"]["channels"]
    chans = [c for c in chans if str(c.get("id", "")).lower() not in ("radio", "广播")]
    chans = [c for c in chans if "radio" not in str(c.get("name", "")).lower()]
    return chans


def cache_ttl_hours(note: str, default_h: float) -> float:
    """音频结论的缓存寿命按结论类型分（雷831）。

    `bad_audio_codec` / `silent_audio` 是确定性结论，按默认 24h 存；
    `no_audio` 不是——`_audio_once` 里「拉不通和真没音轨分不清时宁可判坏」，
    它一半是「当时那一次没取到流」。24h 照抄会把一条好线冻结一整天
    （实测 `107.150.60.122/live/cctv4md.m3u8` 12-25 22:56 判 no_audio，
    12-26 01:1x 串行复探 `audio_ok:aac`，CCTV-4 因此整天缺 1）。
    """
    return min(default_h, NO_AUDIO_TTL_HOURS) if str(note).startswith("no_audio") else default_h


def load_cache(path: str, ttl_h: float) -> dict:
    try:
        raw = json.load(open(path, encoding="utf-8"))
    except Exception:  # noqa: BLE001
        return {}
    now = time.time()
    out = {}
    for k, v in raw.items():
        ttl = cache_ttl_hours(v.get("note", ""), ttl_h) * 3600
        if v.get("at", 0) > now - ttl:
            out[k] = v
    return out


def audio_ok(url: str, timeout: int = 45, attempts: int = 2) -> tuple[bool, str]:
    """有音轨 + 编码在安卓白名单 + 非静音 → (True, 说明)；否则 (False, 原因)。

    GSLB 地址一次拉不通不能判死（雷732），探测失败重探 attempts 次；
    但「编码不支持/真静音」是确定性结论，不重试。
    """
    last: tuple[bool, str] = (False, "ffprobe_fail")
    for i in range(max(1, attempts)):
        last = _audio_once(url, timeout)
        if last[0] or not last[1].endswith("_fail"):
            return last
        time.sleep(2)
    return last


def _audio_once(url: str, timeout: int) -> tuple[bool, str]:
    codecs: list[str] = []
    try:
        p = subprocess.run([FFPROBE, "-v", "error", "-show_entries",
                            "stream=codec_type,codec_name", "-of", "csv=p=0", url],
                           capture_output=True, text=True, timeout=timeout)
        for line in (p.stdout or "").splitlines():
            cols = [c.strip() for c in line.split(",")]
            if "audio" in cols and cols and cols[0] not in codecs:
                codecs.append(cols[0])
    except Exception:  # noqa: BLE001
        return False, "ffprobe_fail"
    if not codecs:
        # 拉不通和真没音轨分不清时，宁可判坏：没声音的源老板要它没用
        return False, "no_audio"
    bad = [c for c in codecs if c not in ANDROID_AUDIO]
    if bad:
        return False, f"bad_audio_codec:{'/'.join(bad)}"
    try:
        p = subprocess.run([FFMPEG, "-hide_banner", "-loglevel", "info",
                            "-rw_timeout", str(int(timeout * 1e6 // 2)), "-user_agent", UA,
                            "-i", url, "-t", "10", "-af", "volumedetect", "-f", "null", "-"],
                           capture_output=True, text=True, timeout=timeout + 25)
        import re
        m = re.search(r"mean_volume:\s*(-?[0-9.]+)\s*dB", p.stderr or "")
        if m and float(m.group(1)) <= SILENCE_DB:
            return False, f"silent_audio:{m.group(1)}dB"
    except Exception:  # noqa: BLE001
        return False, "volume_probe_fail"
    return True, f"audio_ok:{'/'.join(codecs)}"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default=f"{VPS}/v1/sources")
    ap.add_argument("--asset", default="", help="改用本地 m3u（对照用）")
    ap.add_argument("--only-hot", action="store_true", help="只测央视+热门")
    ap.add_argument("--no-audio", action="store_true", help="只测可达，不验音频")
    ap.add_argument("--concurrency", type=int, default=14)
    ap.add_argument("--audio-concurrency", type=int, default=0,
                    help="音频探测并发（默认可达并发的 1/3，雷765：ffmpeg 抢 CPU 会误杀）")
    ap.add_argument("--timeout", type=int, default=4)
    ap.add_argument("--cache-hours", type=float, default=24.0)
    ap.add_argument("--gate-out", default="",
                    help="把逐线判定（可达/音频）写出去，给收源裁池当闸门输入用")
    ap.add_argument("--scope-rules", default=SCOPE_RULES,
                    help="达标分母剔除规则（默认 tools/sources/sla_scope_rules.json）")
    ap.add_argument("--reach-retry-delay", type=float, default=15.0,
                    help="第一轮不可达的线隔这么多秒补第二轮（雷785）；负数=不补第二轮")
    ap.add_argument("--verdicts", default="",
                    help="内容判定证据 json（逗号分隔）；不传用仓内 verdict_t2v.json + 镜像 content_cache.json")
    args = ap.parse_args()

    os.makedirs(OUT_DIR, exist_ok=True)
    t0 = time.time()
    scope_allowed = load_allowed_channels(args.scope_rules)

    if args.asset:
        from probe_live_sources import parse_m3u
        chans = parse_m3u(os.path.join(REPO, args.asset))
        for c in chans:
            norm = normalize_channel(str(c.get("name", "")))
            c["hot"] = (norm in scope_allowed) if scope_allowed else is_cctv(
                c.get("name", ""), c.get("group", ""))
    else:
        try:
            chans = fetch_online(args.url)
        except Exception as e:  # noqa: BLE001
            print(f"SLA ERROR 清单拉不到: {e}", flush=True)
            return 2
    scope_dropped = 0
    if scope_allowed:
        before = len(chans)
        chans, scope_dropped = apply_scope_allowlist(chans, scope_allowed)
        print(f"SLA_ALLOWLIST 保留 {len(chans)}/{before} 个台 "
              f"（央视主频道+热门卫视 {len(scope_allowed)} 台，口径外不再维护）", flush=True)
    if args.only_hot:
        chans = [c for c in chans if requirement(c) == MIN_HOT]

    # 分母口径（老板 12-23 14:25）：付费子频道/CGTN/CETV1 不补源、不报警、不算缺口。
    # 在探测**之前**就剔，不是算完再藏：这些台占了央视系一大半，探测预算直接省下来。
    scope_rules = load_scope(args.scope_rules)
    excluded = []
    if scope_rules:
        kept = []
        for c in chans:
            rid, reason = exclusion_id(c, scope_rules)
            if rid:
                excluded.append({"name": c.get("name"), "rule": rid, "reason": reason})
            else:
                kept.append(c)
        chans = kept
        by_rule = {}
        for e in excluded:
            by_rule[e["rule"]] = by_rule.get(e["rule"], 0) + 1
        print(f"SLA_SCOPE 剔除 {len(excluded)} 个台 {by_rule}，分母剩 {len(chans)} 个台", flush=True)

    # 马甲名归母台（先剔后并：被剔的付费子频道不能把自己的线灌进母台）。
    chans, merges = merge_alias_channels(chans)
    for parent, absorbed in merges:
        print(f"SLA_MERGE {parent} ← {' + '.join(absorbed)}", flush=True)

    cache = {} if args.no_audio else load_cache(AUDIO_CACHE, args.cache_hours)
    new_cache = dict(cache)

    # 第一关：可达（全量，快）
    jobs = [(ci, ui, u["url"]) for ci, c in enumerate(chans)
            for ui, u in enumerate(c["urls"])]
    reach: dict[tuple[int, int], bool] = {}
    reach_why: dict[tuple[int, int], str] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as ex:
        futs = {ex.submit(probe_alive, j[2], args.timeout): j for j in jobs}
        for fut in concurrent.futures.as_completed(futs):
            j = futs[fut]
            try:
                res = fut.result()
                reach[(j[0], j[1])] = bool(res.get("ok"))
                if not reach[(j[0], j[1])]:
                    reach_why[(j[0], j[1])] = str(res.get("kind") or res.get("http") or "unreachable")
            except Exception as exc:  # noqa: BLE001
                reach[(j[0], j[1])] = False
                reach_why[(j[0], j[1])] = f"exception:{str(exc)[:40]}"
    # 雷785：一轮不可达不能直接判死（GSLB 族老毛病），对失败线补一轮。
    rescued = second_reach_round(jobs, reach, probe_alive, delay=args.reach_retry_delay,
                                 timeout=args.timeout, workers=args.concurrency,
                                 log=lambda *a, **k: print(*a, **k))
    for key in rescued:
        reach_why.pop(key, None)      # 二轮通了就不留失败原因
    reach_t = time.time() - t0

    # 逐条可达台账（第十轮，雷792 修法的地基）：死线自动退种子要知道「连续几轮不通」，
    # 而单轮不可达是抖动（雷785），必须跨轮累计。写失败不影响本轮判定。
    try:
        round_id = dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds")
        observations = {j[2]: {"ok": bool(reach.get((j[0], j[1]))),
                               "reason": reach_why.get((j[0], j[1]), "")} for j in jobs}
        try:
            prev_ledger = json.load(open(LEDGER, encoding="utf-8"))
        except (OSError, ValueError):
            prev_ledger = {}
        json.dump(update_ledger(prev_ledger, observations, round_id),
                  open(LEDGER, "w", encoding="utf-8"), indent=1)
        print(f"SLA_LEDGER 逐条可达台账已更新（{round_id}）-> {LEDGER}", flush=True)
    except OSError as exc:
        print(f"SLA_LEDGER 写台账失败（不影响本轮判定）：{exc}", flush=True)

    # 第二关：音频。只对「可达且还差名额」的线做，够数就停，结果进缓存（并行）。
    audio_calls = 0
    # 雷765：音频探测不能和可达共用并发预算。可达是纯 I/O（14 路没问题），
    # 音频每条要起 ffmpeg/ffprobe 跑 12s 采样 + 45s 超时，14 路抢 CPU 会把好线
    # 探成超时→「没声音」→可用数假跌（实测 CCTV-15 四条单独测 3/3 全过，
    # 并发轮只判 2 条）。给音频单独一个小预算，判定口径不变、只是不抢 CPU。
    audio_workers = max(2, args.audio_concurrency or (args.concurrency // 3))
    # 雷778：可达+有声音不等于就是这个台的线（cctv8k 冒充 CCTV-8），
    # 在音频探测**之前**就把台名对不上的剔掉：不花音频预算、不占可用名额。
    vpaths = [p.strip() for p in args.verdicts.split(",") if p.strip()] if args.verdicts \
        else default_verdict_paths()
    verdicts = load_content_verdicts(vpaths)
    print(f"SLA_CONTENT 判定证据 {len(verdicts)} 条（文件 {len(vpaths)} 份）；"
          f"台名对不上 / wrong_channel / ad_loop 的线不算可用", flush=True)
    content_dropped: dict[int, list] = defaultdict(list)
    per_ok: dict[int, list[dict]] = defaultdict(list)
    todo: dict[str, None] = {}
    for ci, c in enumerate(chans):
        need = requirement(c)
        alive = [chans[ci]["urls"][ui]["url"] for ui in range(len(c["urls"]))
                 if reach.get((ci, ui))]
        kept_alive = []
        for url in alive:
            why = content_reject(url, str(c.get("name", "")), verdicts)
            if why:
                content_dropped[ci].append({"url": url, "why": why})
                print(f"SLA_CONTENT 剔 {c.get('name')} {url[:70]} 原因={why}", flush=True)
            else:
                kept_alive.append(url)
        alive = kept_alive
        for url in alive:
            if len(per_ok[ci]) >= need:
                break
            if args.no_audio:
                per_ok[ci].append({"url": url, "audio": "skipped"})
                continue
            hit = cache.get(url)
            if hit is not None:
                if hit["ok"]:
                    per_ok[ci].append({"url": url, "audio": hit["note"]})
                continue
            todo.setdefault(url)
    audio_calls = len(todo)
    if todo:
        results: dict[str, tuple[bool, str]] = {}
        with concurrent.futures.ThreadPoolExecutor(max_workers=audio_workers) as ex:
            futs = {ex.submit(audio_ok, u): u for u in todo}
            for fut in concurrent.futures.as_completed(futs):
                u = futs[fut]
                try:
                    results[u] = fut.result()
                except Exception as e:  # noqa: BLE001
                    results[u] = (False, f"exception:{str(e)[:60]}")
        # 雷765：并发阶段判成「探测没跑成」（*_fail / exception）的，串行重探一遍。
        # 「编码不支持 / 真静音 / 没音轨」是确定性结论不重探；只有探测失败才重探，
        # 这时候并发已经退了，不会再抢 CPU。不重探就会把仪器抖动当成源坏了。
        retry = [u for u, (_ok, note) in results.items() if _TRANSIENT_FAIL.search(note)]
        for u in retry:
            results[u] = audio_ok(u)
        for u, (ok, note) in results.items():
            # 雷765：只缓存「能用」和确定性判死（mp2/真静音/没音轨）。
            # 探测失败是瞬时的，缓存 24h 等于把一次抖动冻结成一天假缺口。
            if ok or _DETERMINISTIC_FAIL.match(note):
                new_cache[u] = {"ok": ok, "note": note, "at": time.time()}
        for ci, c in enumerate(chans):
            if len(per_ok[ci]) >= requirement(c):
                continue
            for ui in range(len(c["urls"])):
                if len(per_ok[ci]) >= requirement(c):
                    break
                url = chans[ci]["urls"][ui]["url"]
                if not reach.get((ci, ui)):
                    continue
                r = results.get(url)
                if r and r[0]:
                    per_ok[ci].append({"url": url, "audio": r[1]})

    json.dump(new_cache, open(AUDIO_CACHE, "w", encoding="utf-8"), ensure_ascii=False, indent=1)

    rows = []
    fails = []
    for ci, c in enumerate(chans):
        need = requirement(c)
        got = len(per_ok[ci])
        alive_n = sum(1 for ui in range(len(c["urls"])) if reach.get((ci, ui)))
        row = {"id": c.get("id"), "name": c.get("name"), "group": c.get("group"),
               "hot": bool(c.get("hot")), "need": need, "urls_total": len(c["urls"]),
               "reachable": alive_n, "usable": got,
               "usable_urls": [x["url"] for x in per_ok[ci]],
               "merged_from": c.get("merged_from", []),
               "content_dropped": content_dropped.get(ci, []),
               "gap": max(0, need - got)}
        rows.append(row)
        if row["gap"]:
            fails.append(row)

    fails.sort(key=lambda r: (-r["gap"], r["group"], str(r["name"])))
    hot_rows = [r for r in rows if r["need"] == MIN_HOT]
    summary = {
        "generated_at": dt.datetime.now(dt.timezone.utc).isoformat(),
        "source": args.asset or args.url,
        "audio_checked": not args.no_audio,
        "audio_ffmpeg_calls": audio_calls,
        "channels": len(rows),
        "hot_or_cctv_channels": len(hot_rows),
        "hot_or_cctv_pass": sum(1 for r in hot_rows if r["gap"] == 0),
        "other_pass": sum(1 for r in rows if r["need"] == MIN_OTHER and r["gap"] == 0),
        "other_channels": sum(1 for r in rows if r["need"] == MIN_OTHER),
        "failing": len(fails),
        "scope_note": "白名单=央视主频道+热门卫视（老板 2026-12-23 再收窄，"
                      "正本 tools/sources/sla_scope_rules.json；已剔除付费子频道/CGTN/CETV 及所有小地方台）",
        "scope_allowed_channels": len(scope_allowed),
        "scope_dropped_channels": scope_dropped,
        "excluded_channels": len(excluded),
        "excluded_by_rule": {r: sum(1 for e in excluded if e["rule"] == r)
                             for r in sorted({e["rule"] for e in excluded})},
        "excluded_names": sorted({str(e["name"]) for e in excluded}),
        "merged_groups": [{"parent": p, "absorbed": a} for p, a in merges],
        "content_dropped_lines": sum(len(v) for v in content_dropped.values()),
        "reach_seconds": round(reach_t, 1),
        "reach_round2_rescued": len(rescued),
        "total_seconds": round(time.time() - t0, 1),
        "rows": rows,
        "fail_list": fails,
    }
    json.dump(summary, open(os.path.join(OUT_DIR, "latest.json"), "w", encoding="utf-8"),
              ensure_ascii=False, indent=1)

    if args.gate_out:
        # 逐线判定：给 server.source_intake 的裁池当输入（B 条：先过闸再参与配额）。
        # 音频只探到「够数就停」，所以没探到的标 unprobed，裁池时按不可用算但不删。
        lines_gate = {}
        for ci, c in enumerate(chans):
            for ui, u in enumerate(c["urls"]):
                url = u["url"]
                ok_reach = bool(reach.get((ci, ui)))
                audio = next((x["audio"] for x in per_ok[ci] if x["url"] == url), None)
                entry = {"reachable": ok_reach,
                         "usable": audio is not None,
                         "audio": audio if audio is not None else
                         ("unprobed" if ok_reach else "skip"),
                         "channel_id": c.get("id"), "channel_name": c.get("name"),
                         "group": c.get("group"), "need": requirement(c)}
                prev = lines_gate.get(url)
                if prev is None or (entry["reachable"] and not prev["reachable"]):
                    lines_gate[url] = entry
        gate = {"generated_at": summary["generated_at"], "source": summary["source"],
                "audio_checked": summary["audio_checked"],
                "usable_by_channel": {str(r["id"]): {"usable": r["usable"], "need": r["need"],
                                                     "reachable": r["reachable"],
                                                     "name": r["name"], "group": r["group"]}
                                      for r in rows},
                "lines": lines_gate}
        os.makedirs(os.path.dirname(os.path.abspath(args.gate_out)), exist_ok=True)
        json.dump(gate, open(args.gate_out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        print(f"GATE_OUT -> {args.gate_out} lines={len(lines_gate)} "
              f"reachable={sum(1 for v in lines_gate.values() if v['reachable'])}", flush=True)

    lines = [
        f"# 直播源 SLA · {summary['generated_at']}",
        "",
        f"- 口径：央视/热门 >= {MIN_HOT} 条可用活源，其他 >= {MIN_OTHER} 条（可用=可达+有声音）",
        f"- 白名单：央视主频道+热门卫视 {summary['scope_allowed_channels']} 台，"
        f"口径外剔除 {summary['scope_dropped_channels']} 个台（不再维护）",
        f"- 分母口径：{summary['scope_note']}，规则剔除 {summary['excluded_channels']} 个台"
        + (f"（{summary['excluded_by_rule']}）" if summary["excluded_by_rule"] else ""),
        f"- 央视主频道+热门卫视：{summary['hot_or_cctv_pass']}/{summary['hot_or_cctv_channels']} 达标",
        f"- 其他台：{summary['other_pass']}/{summary['other_channels']} 达标",
        f"- 不达标 {len(fails)} 个台；耗时 {summary['total_seconds']}s（可达 {summary['reach_seconds']}s，音频实探 {audio_calls} 次）",
        "",
        "| 频道 | 组 | 要求 | 清单条数 | 可达 | 可用 | 缺口 |",
        "|---|---|---|---|---|---|---|",
    ]
    for r in fails[:60]:
        lines.append(f"| {r['name']} | {r['group']} | {r['need']} | {r['urls_total']} "
                     f"| {r['reachable']} | {r['usable']} | **{r['gap']}** |")
    open(os.path.join(OUT_DIR, "latest.md"), "w", encoding="utf-8").write("\n".join(lines) + "\n")

    print(f"SLA hot/cctv {summary['hot_or_cctv_pass']}/{summary['hot_or_cctv_channels']} "
          f"other {summary['other_pass']}/{summary['other_channels']} "
          f"failing={len(fails)} audio_calls={audio_calls} "
          f"secs={summary['total_seconds']}", flush=True)
    for r in fails[:40]:
        print(f"  GAP {r['name']}({r['group']}) need={r['need']} usable={r['usable']} "
              f"reachable={r['reachable']} total={r['urls_total']}", flush=True)
    return 1 if fails else 0


if __name__ == "__main__":
    raise SystemExit(main())
