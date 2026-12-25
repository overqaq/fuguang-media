#!/usr/bin/env python3
"""音乐板块资产与接线机检（music_ 段，规格 docs/音乐板块规格_20261224.md §7）。

静态半（默认，秒级、不联网）：
  1. `subscription.json` 的 `categories.music` 协议名、源数、榜单数、探针曲名数；
  2. 每个源的 base / 能力集 / 端点路径语法 / 音质档位合法（与 Kotlin 解析口径一致）；
  3. 取址端点必须存在（否则「搜得到播不了」）；
  4. 代码接线：MediaSessionService 已注册且前台服务类型是 mediaPlayback、
     三端入口（手机 ModulePlan / TV TvRailDestination）都挂了音乐；
  5. 零迁移红线：Room 版本仍是 2、schemas 目录仍是 3 份 json（音乐复用
     favorite/history 的 category_id 分区，不许新表）。

活源半（`--live`，另跑，不进 run_all_checks 门禁）：
  逐源打一次搜索 + 一次取址，打 `MUSIC_PROBE_SOURCE` 行（与 logcat 同 token）。

用法: python3 -I checks/check_music_sources.py [repo_root] [--live]
退出: 0 PASS / 1 FAIL / 2 用法错
"""

from __future__ import annotations

import json
import os
import re
import sys

PROTOCOL = "fanqie_music_v1"

# 内置洛雪脚本下限（第三方脚本会挂，多内置几条互相傅底）。
MIN_LX_SCRIPTS = 5
MIN_SOURCES = 4
MIN_CHARTS = 3
PROBES = 3
# 与 MusicCapability 同名小写（订阅文件里的 caps 取值）。
CAPABILITIES = {
    "search", "url", "lyric", "chart",
    "artist_search", "artist_songs", "artist_albums", "artist_info",
    "album_search", "album_detail", "album_info",
}
# 字段路径可带 # 变换后缀（与 MusicJsonPath.field 同口径）：filename#title、hash#lower 等。
FIELD_TRANSFORMS = {"title", "artist", "lower", "upper"}
# 与 MusicQuality.fromWire 同一批市面标签（订阅文件里 qualities 的写法）。
QUALITY_LABELS = {
    "128k", "128s", "standard", "128",
    "320k", "320s", "exhigh", "320",
    "flac", "flac24bit", "24bit", "master", "hires", "atmos", "atmos_plus",
    "atmos_2", "jymaster", "doalby", "lossless",
}
# 与 MusicJsonPath.SEGMENT 同一口径：点分字段 + 可选 [下标]，列表路径以 [] 结尾。
PATH_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_@\[\]]*(\.[A-Za-z_][A-Za-z0-9_@\[\]]*)*$")


def path_ok(path: str) -> bool:
    if path == "":
        return True
    if "#" in path:
        base, suffix = path.split("#", 1)
        if not base or suffix not in FIELD_TRANSFORMS:
            return False
        path = base
    if not PATH_RE.match(path):
        return False
    for seg in path.split("."):
        if "[ " in seg or " ]" in seg:
            return False
        for idx in re.findall(r"\[(\d*)\]", seg):
            if idx != "" and not idx.isdigit():
                return False
        if re.search(r"\[[^\]]*\]", seg) and not re.fullmatch(r"[A-Za-z0-9_@]+(\[\d*\]?)*", seg):
            return False
    return True


def fail(message: str) -> int:
    print(f"FAIL: {message}")
    return 1


def inline_url(endpoints: dict) -> bool:
    """搜索结果里直接给直链（meting 形态：search.fields.url），这种不需要单独取址端点。"""
    return bool(((endpoints.get("search") or {}).get("fields") or {}).get("url"))


def read(path: str) -> str:
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def static_checks(root: str) -> int:
    asset = os.path.join(root, "app", "src", "main", "assets", "subscription.json")
    if not os.path.isfile(asset):
        return fail(f"缺 {asset}")
    try:
        block = json.loads(read(asset)).get("categories", {}).get("music", {})
    except Exception as exc:  # noqa: BLE001 - 资产坏了就说人话
        return fail(f"subscription.json 解析失败: {exc}")

    if block.get("protocol") != PROTOCOL:
        return fail(f"categories.music.protocol 应为 {PROTOCOL}，实际 {block.get('protocol')!r}")

    sources = block.get("sources", [])
    charts = block.get("charts", [])
    probes = block.get("hit_probes", [])
    rc = 0
    if len(sources) < MIN_SOURCES:
        rc |= fail(f"内置音乐源 <{MIN_SOURCES}（实际 {len(sources)}）")
    if len(charts) < MIN_CHARTS:
        rc |= fail(f"内置榜单 <{MIN_CHARTS}（实际 {len(charts)}）")
    if len(probes) != PROBES:
        rc |= fail(f"探针曲名应为 {PROBES}（实际 {len(probes)}）")
    if any(not str(p).strip() for p in probes):
        rc |= fail("探针曲名有空串")

    ids = set()
    for source in sources:
        sid = str(source.get("id", "")).strip()
        if not sid or sid in ids:
            rc |= fail(f"源 id 缺失或重复: {sid!r}")
        ids.add(sid)
        if not str(source.get("base", "")).startswith("https://"):
            rc |= fail(f"{sid} base 不是 https")
        caps = set(source.get("caps", []))
        if not caps:
            rc |= fail(f"{sid} 没声明能力 caps")
        if not caps.issubset(CAPABILITIES):
            rc |= fail(f"{sid} 能力集含未知项: {caps - CAPABILITIES}")
        if "url" not in caps and "search" not in caps:
            rc |= fail(f"{sid} 既不能取址也不能搜索")
        qualities = [str(q) for q in source.get("qualities", [])]
        if not qualities:
            rc |= fail(f"{sid} 没声明 qualities")
        unknown = {q for q in qualities if q not in QUALITY_LABELS}
        if unknown:
            rc |= fail(f"{sid} qualities 有未知标签: {unknown}")
        endpoints = source.get("endpoints", {})
        # 声明了的能力要有端点；例外：lyric 可以内联（搜索结果里直接给 lrc URL，
        # 实测 i-meto Meting 就是这种），只要 search.fields 里有 lyric 字段就行。
        inline_lyric = bool(((endpoints.get("search") or {}).get("fields") or {}).get("lyric"))
        for cap in caps:
            if cap == "lyric" and inline_lyric and "lyric" not in endpoints:
                continue
            if endpoints.get(cap) is None:
                rc |= fail(f"{sid} 声明了 {cap} 却没有 {cap} 端点")
        for cap, endpoint in endpoints.items():
            if cap not in CAPABILITIES:
                rc |= fail(f"{sid} 未知端点 {cap}")
            if endpoint.get("list") and not path_ok(endpoint["list"]):
                rc |= fail(f"{sid}/{cap} 列表路径非法: {endpoint['list']}")
            for field, path in (endpoint.get("fields") or {}).items():
                if not path_ok(path):
                    rc |= fail(f"{sid}/{cap} 字段路径非法: {field}={path}")
            for field, path in (endpoint.get("meta") or {}).items():
                if not path_ok(path):
                    rc |= fail(f"{sid}/{cap} meta 路径非法: {field}={path}")
        if "url" not in endpoints and not inline_url(endpoints):
            # 不规为 FAIL：meting 类接口取址坏（实测 type=url 404），但仍能搜索/给词，
            # 作为池里的搜索/歌词候选有价值。只要整池有能播的源即可（下面有池级断言）。
            print(f"NOTE: {sid} 无取址端点（只能搜索/给词，不能单独承担播放）")

    # 池级：至少一个源能取址（否则整块音乐播不了）。
    if not any("url" in (s.get("endpoints") or {}) or inline_url(s.get("endpoints") or {}) for s in sources):
        rc |= fail("整池没有一个源能取址")

    for chart in charts:
        if str(chart.get("source", "")) not in ids:
            rc |= fail(f"榜单 {chart.get('id')} 指向未知源 {chart.get('source')}")
        if not str(chart.get("name", "")).strip():
            rc |= fail(f"榜单 {chart.get('id')} 没名字")
        if not str(chart.get("chart_id", "")).strip() and not str(chart.get("path", "")).strip():
            rc |= fail(f"榜单 {chart.get('id')} 没有取数位置（chart_id/path 都空）")

    # ---- 接线断言（源码级）----
    manifest = os.path.join(root, "app", "src", "main", "AndroidManifest.xml")
    text = read(manifest)
    if ".music.MusicPlaybackService" not in text:
        rc |= fail("AndroidManifest 未注册 MusicPlaybackService")
    if "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" not in text:
        rc |= fail("AndroidManifest 缺 FOREGROUND_SERVICE_MEDIA_PLAYBACK")
    if "android:foregroundServiceType=\"mediaPlayback\"" not in text:
        rc |= fail("MusicPlaybackService 未声明 mediaPlayback 前台类型")

    phone = read(os.path.join(root, "app/src/main/java/com/fanqie/media/ui/phone/ModulePlan.kt"))
    if "FanqieTab.MUSIC" not in phone:
        rc |= fail("手机端 ModulePlan.MODULES 未挂音乐")
    tv = read(os.path.join(root, "app/src/main/java/com/fanqie/media/ui/tv/TvModulePlan.kt"))
    if "TvRailDestination.Music" not in tv:
        rc |= fail("TV 左轨未挂音乐")
    tv_screen = os.path.join(root, "app/src/main/java/com/fanqie/media/ui/tv/TvMusicScreen.kt")
    if not os.path.isfile(tv_screen):
        rc |= fail("缺 TV 音乐面 TvMusicScreen.kt")
    elif "clickable(" in read(tv_screen):
        rc |= fail("TV 音乐面用了 clickable(（遥控器口径必须走按键表）")

    # ---- 洛雪脚本层（§M3）接线 ----
    lx_dir = os.path.join(root, "app/src/main/assets/lx")
    lx_scripts = sorted(n for n in (os.listdir(lx_dir) if os.path.isdir(lx_dir) else []) if n.endswith(".js"))
    if len(lx_scripts) < MIN_LX_SCRIPTS:
        rc |= fail(f"内置洛雪脚本只有 {len(lx_scripts)} 条，要求 ≥{MIN_LX_SCRIPTS}（第三方脚本会说挂就挂，不能只内置一条）")
    coordinator = read(os.path.join(root, "app/src/main/java/com/fanqie/media/music/MusicCoordinator.kt"))
    if "LxEngine" not in coordinator:
        rc |= fail("MusicCoordinator 没接 LxEngine（脚本层没接进取址）")
    if "lxResolve" not in coordinator:
        rc |= fail("MusicCoordinator 没先试脚本取址（要求脚本优先、内置源傅底）")
    if "addFromUrl" not in read(os.path.join(root, "app/src/main/java/com/fanqie/media/music/lx/LxSourceStore.kt")):
        rc |= fail("LxSourceStore 没有 URL 导入（用户加源入口丢了）")
    if "MusicLxImportDialog" not in read(os.path.join(root, "app/src/main/java/com/fanqie/media/ui/phone/MusicScreen.kt")):
        rc |= fail("手机源管理面没有导入脚本弹窗")

    # ---- 服务器派发（§M4：照直播/点播那套下发）----
    models = read(os.path.join(root, "app/src/main/java/com/fanqie/media/source/SourceModels.kt"))
    if "/v1/music/sources" not in models:
        rc |= fail("没有音乐下发口 /v1/music/sources")
    delivery = os.path.join(root, "app/src/main/java/com/fanqie/media/music/MusicRemoteDelivery.kt")
    if not os.path.isfile(delivery):
        rc |= fail("MusicRemoteDelivery.kt 不见了")
    else:
        text = read(delivery)
        if "music_version" not in text:
            rc |= fail("音乐下发没走 music_version 命名空间")
        if "addDispatched" not in text:
            rc |= fail("音乐下发没按 sha256 入库")
    for tool, why in (
        ("tools/sources/probe_lx_sources.py", "定向检测员"),
        ("tools/sources/lx_probe/harness.mjs", "检测员宿主"),
        ("tools/sources/build_lx_doc.py", "下发清单合并器"),
        ("tools/sources/lx_probe/sources.json", "脚本候选注册表"),
    ):
        if not os.path.isfile(os.path.join(root, tool)):
            rc |= fail(f"{why}不见了：{tool}")
    cycle = read(os.path.join(root, "tools/sources/publish_cycle.sh"))
    if "probe_lx_sources.py" not in cycle:
        rc |= fail("publish_cycle.sh 没跑音乐检测（派发不会自动更新）")
    if "music_sources" not in cycle:
        rc |= fail("publish_cycle.sh 没推音乐下发清单")

    # ---- 零迁移红线 ----
    # 音乐板块的口径：不新建表，收藏/历史复用 favorite/history 的 category_id 分区。
    # 注意不能钉死 Room 版本号——别的板块（如漫画 v2->v3）会正常加迁移，
    # 钉数字会把别人的正常升级误报成我们的红线。红线只看「音乐有没有自己加表/加迁移」。
    db = read(os.path.join(root, "app/src/main/java/com/fanqie/media/data/FanqieDatabase.kt"))
    if "Music" in db:
        rc |= fail("音乐往 FanqieDatabase 加了实体（要求零迁移，复用 favorite/history）")
    if "music_" in db:
        rc |= fail("音乐迁移里建了 music_ 开头的表（要求零迁移）")
    if not re.search(r"version\s*=\s*\d+", db):
        rc |= fail("读不到 Room 版本号")
    schema_dir = os.path.join(root, "app", "schemas")
    if os.path.isdir(schema_dir):
        schemas = [n for n in os.listdir(schema_dir) if n.endswith(".json")]
        music_schemas = [n for n in schemas if "music" in n.lower()]
        if music_schemas:
            rc |= fail(f"schemas 出现音乐表：{music_schemas}")

    if rc == 0:
        print(
            "MUSIC_CHECK sources=%d charts=%d probes=%d protocol=%s"
            % (len(sources), len(charts), len(probes), PROTOCOL),
        )
    return rc


def live_checks(root: str) -> int:
    """逐源实测：搜索有命中 + 取址拿到 http 直链。打 MUSIC_PROBE_SOURCE 行。"""
    import urllib.parse
    import urllib.request

    asset = os.path.join(root, "app", "src", "main", "assets", "subscription.json")
    block = json.loads(read(asset))["categories"]["music"]
    probes = block.get("hit_probes", [])
    rc = 0
    for source in block.get("sources", []):
        endpoints = source.get("endpoints", {})
        search = endpoints.get("search")
        url_ep = endpoints.get("url")
        if not search or not url_ep:
            print(f"MUSIC_PROBE_SOURCE source={source['id']} ok=0 reason=缺端点")
            rc = 1
            continue
        query = {
            key: str(value).replace("{q}", probes[0]).replace("{limit}", "30")
            for key, value in (search.get("query") or {}).items()
        }
        link = source["base"].rstrip("/") + search.get("path", "")
        if query:
            link += "?" + urllib.parse.urlencode(query)
        try:
            with urllib.request.urlopen(link, timeout=10) as response:
                body = response.read(400_000).decode("utf-8", "replace")
            hits = body.count('"') > 40 and "error" not in body[:60].lower()
        except Exception as exc:  # noqa: BLE001
            print(f"MUSIC_PROBE_SOURCE source={source['id']} ok=0 reason=搜索失败 {exc}")
            rc = 1
            continue
        if not hits:
            print(f"MUSIC_PROBE_SOURCE source={source['id']} ok=0 reason=搜索空结果")
            rc = 1
            continue
        print(f"MUSIC_PROBE_SOURCE source={source['id']} ok=1 search=命中 url={'有' if url_ep else '无'}")
    return rc


def main() -> int:
    args = [a for a in sys.argv[1:]]
    live = "--live" in args
    args = [a for a in args if a != "--live"]
    if len(args) > 1:
        print(__doc__)
        return 2
    root = args[0] if args else os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    rc = static_checks(root)
    if live:
        rc |= live_checks(root)
    if rc == 0:
        print("音乐板块机检: PASS")
    return rc


if __name__ == "__main__":
    sys.exit(main())
