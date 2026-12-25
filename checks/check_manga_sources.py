#!/usr/bin/env python3
"""漫画板块接线与源健康机检（manga_ 段，规格 docs/漫画板块_20261224.md）。

静态半（默认，秒级、不联网）：
  1. 源注册表非空，拷贝漫画在列（当前唯一实测可达的中文源）；
  2. **排序键白名单**：源里用到的 ordering 只能是实测有效的四个键。
     拷贝漫画对未知键不报错、静默退回默认排序，首页会排出一堆重复行
     （2026-12-24 踩过：`-datetime_created` / `-click_week` 都是无效的）；
  3. **图片分辨率白名单**：CDN 只服务 `c800x` / `c1500x`，默认必须是 1500。
     填 `1200` 会整章 404，阅读器满屏「本页没取到」（实测踩过）；
  4. 请求头必须带 Version / Origin / Region / platform，缺一个就 code=200000 拿不到；
  5. 镜像域名 >= 2 个（主域被墙时靠备域）；
  6. Room：版本 3、MIGRATION_2_3 在、三张 manga 表都注册；
  7. UI 接线：FanqieTab.MANGA / ModulePlan / MainActivity 建协调器 / 三种阅读模式
     / 分页用 HorizontalPager（不许用 LazyColumn 凑翻页）；
  8. 两条实测修出来的行为红线：工具栏打开时吃掉点击（否则点击穿透到下层既翻页又留栏），
     搜索有防抖（拷贝漫画有频率墙）；
  9. **源清单已数据化**：`subscription.json` 里有 `categories.manga`（协议名/镜像/请求头/
     分辨率/限流全齐），`/v1/manga/sources` 下发口已注册，协调器三层收敛
     （远程→随包订阅→内置）；镜像不得再写死在 Kotlin。

活源半（`--live`，另跑，不进 run_all_checks 门禁）：
  逐镜像打一次首页 + 一次章节列表 + 一次章节内容 + 一次真实页图 GET，
  打 `MANGA_PROBE_SOURCE` 行（与 logcat 同 token）。

用法: python3 -I checks/check_manga_sources.py [repo_root] [--live]
退出: 0 PASS / 1 FAIL / 2 用法错
"""

from __future__ import annotations

import json
import os
import re
import sys

# 2026-12-24 实测：只有这四个排序键真能改变顺序，其余静默退回默认。
VALID_ORDERINGS = {"", "-datetime_updated", "-popular", "datetime_updated", "popular"}
# CDN 实测只有 c800x / c1500x；c1200x 直接 404。
VALID_RESOLUTIONS = {"800", "1500"}
REQUIRED_HEADERS = ("Version", "Origin", "Region", "platform")
MIN_MIRRORS = 2
MIN_FEEDS = 5
API_VERSION_RE = re.compile(r'const val API_VERSION = "([\d.]+)"')
RESOLUTION_RE = re.compile(r'const val DEFAULT_RESOLUTION = "(\d+)"')
# 只抓 `ordering = "..."` 这种字面量赋值；`append("&ordering=")` 里那个不算。
ORDERING_RE = re.compile(r'(?<![&\w"])ordering\s*=\s*"([^"]*)"')
FEED_RE = re.compile(r'MangaFeed\(\s*"([^"]+)",\s*"([^"]+)"')


def read(path: str) -> str:
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def static_checks(root: str) -> int:
    rc = 0
    manga_dir = os.path.join(root, "app/src/main/java/com/fanqie/media/manga")
    source_path = os.path.join(manga_dir, "CopyMangaSource.kt")
    registry_path = os.path.join(manga_dir, "MangaSource.kt")
    models_path = os.path.join(manga_dir, "MangaModels.kt")
    db_path = os.path.join(root, "app/src/main/java/com/fanqie/media/data/FanqieDatabase.kt")
    app_path = os.path.join(root, "app/src/main/java/com/fanqie/media/ui/phone/FanqieApp.kt")
    plan_path = os.path.join(root, "app/src/main/java/com/fanqie/media/ui/phone/ModulePlan.kt")
    activity_path = os.path.join(root, "app/src/main/java/com/fanqie/media/ui/phone/MainActivity.kt")
    reader_path = os.path.join(root, "app/src/main/java/com/fanqie/media/ui/phone/MangaReaderScreen.kt")
    browse_path = os.path.join(root, "app/src/main/java/com/fanqie/media/ui/phone/MangaBrowseScreen.kt")

    for path in (source_path, registry_path, models_path, db_path, app_path, plan_path, activity_path, reader_path):
        if not os.path.isfile(path):
            print(f"MANGA_CHECK item=文件 ok=0 path={path}")
            return 1

    source = read(source_path)
    registry = read(registry_path)
    models = read(models_path)
    database = read(db_path)
    app = read(app_path)
    plan = read(plan_path)
    activity = read(activity_path)
    reader = read(reader_path)
    browse = read(browse_path) if os.path.isfile(browse_path) else ""

    # 1. 源注册表
    built_in = re.search(r"fun builtIn\(\).*?return\s+(listOf\([^)]*\))", registry, re.S)
    registered = "CopyMangaSource()" in (built_in.group(1) if built_in else registry)
    print(f"MANGA_CHECK item=源注册 ok={1 if registered else 0} copymanga={registered}")
    rc |= 0 if registered else 1

    # 2. 排序键白名单（源 + UI 两处都要查）
    bad = sorted({o for o in ORDERING_RE.findall(source) + ORDERING_RE.findall(models) if o not in VALID_ORDERINGS})
    ui_pairs = re.findall(r'"(-?[a-z_]+)" to "', models)
    bad += sorted({o for o in ui_pairs if o not in VALID_ORDERINGS})
    bad = sorted(set(bad))
    print(f"MANGA_CHECK item=排序键 ok={1 if not bad else 0} 非法={bad or '无'} 白名单={sorted(VALID_ORDERINGS)}")
    rc |= 1 if bad else 0

    # 3. 图片分辨率
    resolution = RESOLUTION_RE.search(source)
    res_ok = bool(resolution) and resolution.group(1) in VALID_RESOLUTIONS
    print(f"MANGA_CHECK item=图片分辨率 ok={1 if res_ok else 0} 默认={resolution.group(1) if resolution else '缺失'} 可用={sorted(VALID_RESOLUTIONS)}")
    rc |= 0 if res_ok else 1

    # 4. 必需请求头：2026-12-24 起这些头已从代码搬进 `categories.manga`（见第 10 项），
    #    这里只钉「代码真的把配置里的头逐个挂上」+ API 版本号在位。
    api_version = API_VERSION_RE.search(source)
    headers_applied = "config.headers.forEach" in source
    print(f"MANGA_CHECK item=请求头 ok={1 if api_version and headers_applied else 0} "
          f"version={api_version.group(1) if api_version else '缺失'} 按配置挂头={headers_applied}")
    rc |= 0 if api_version and headers_applied else 1

    # 5. 镜像
    mirrors = re.search(r"val MIRRORS = listOf\((.*?)\)", source, re.S)
    hosts = re.findall(r'"([^"]+\.[^"]+)"', mirrors.group(1)) if mirrors else []
    print(f"MANGA_CHECK item=镜像 ok={1 if len(hosts) >= MIN_MIRRORS else 0} 数量={len(hosts)}")
    rc |= 0 if len(hosts) >= MIN_MIRRORS else 1

    # 6. 首页栏目（行与行必须不同源，否则首屏全是重复卡）
    feeds = FEED_RE.findall(source)
    ids = [i for i, _ in feeds]
    dup = sorted({i for i in ids if ids.count(i) > 1})
    print(f"MANGA_CHECK item=首页栏目 ok={1 if len(feeds) >= MIN_FEEDS and not dup else 0} 数量={len(feeds)} 重复={dup or '无'}")
    rc |= 1 if len(feeds) < MIN_FEEDS or dup else 0

    # 7. Room
    db_v3 = "version = 3" in database
    migration = "MIGRATION_2_3" in database and "addMigrations(MIGRATION_1_2, MIGRATION_2_3)" in database
    tables = all(name in database for name in ("MangaShelfEntity", "MangaProgressEntity", "MangaHistoryEntity"))
    print(f"MANGA_CHECK item=Room ok={1 if db_v3 and migration and tables else 0} v3={db_v3} 迁移={migration} 三表={tables}")
    rc |= 0 if db_v3 and migration and tables else 1

    # 8. UI 接线
    tab = "MANGA(R.string.tab_manga" in app
    planned = "manga" in plan.lower()
    coordinator = "MangaCoordinator(" in activity
    modes = all(wire in models for wire in ('"webtoon"', '"paged_rtl"', '"paged_ltr"'))
    pager = "HorizontalPager(" in reader and "reverseLayout" in reader
    print(f"MANGA_CHECK item=UI接线 ok={1 if tab and planned and coordinator and modes and pager else 0} "
          f"tab={tab} 分区={planned} 协调器={coordinator} 三模式={modes} 分页Pager={pager}")
    rc |= 0 if tab and planned and coordinator and modes and pager else 1

    # 9. 两条实测行为红线。
    chrome_eats_taps = "detectTapGestures { onToggleChrome() }" in reader
    debounce = "delay(350)" in browse
    print(f"MANGA_CHECK item=行为红线 ok={1 if chrome_eats_taps and debounce else 0} "
          f"工具栏吃点击={chrome_eats_taps} 搜索防抖={debounce}")
    rc |= 0 if chrome_eats_taps and debounce else 1

    # 10. 源清单已数据化（2026-12-24 接进现有推送链）：镜像/请求头/限流不能再写死在 Kotlin。
    sub_path = os.path.join(root, "app/src/main/assets/subscription.json")
    contract_path = os.path.join(root, "app/src/main/java/com/fanqie/media/source/SourceModels.kt")
    buildcfg_path = os.path.join(root, "app/src/main/java/com/fanqie/media/source/SourceBuildConfig.kt")
    delivery_path = os.path.join(manga_dir, "MangaRemoteDelivery.kt")
    coordinator_path = os.path.join(manga_dir, "MangaCoordinator.kt")
    for path in (sub_path, contract_path, buildcfg_path, delivery_path, coordinator_path):
        if not os.path.isfile(path):
            print(f"MANGA_CHECK item=数据化文件 ok=0 path={path}")
            return 1
    sub = json.loads(read(sub_path))
    manga_block = (sub.get("categories") or {}).get("manga") or {}
    block_ok = manga_block.get("protocol") == "fanqie_manga_v1" and len(manga_block.get("sources") or []) >= 1
    copy_cfg = next((s for s in (manga_block.get("sources") or []) if s.get("id") == "manga-copymanga"), {})
    cfg_ok = (
        len(copy_cfg.get("mirrors") or []) >= MIN_MIRRORS
        and all(h in (copy_cfg.get("headers") or {}) for h in REQUIRED_HEADERS)
        and str(copy_cfg.get("image_resolution", "")) in VALID_RESOLUTIONS
        and int(copy_cfg.get("rate_interval_ms", 0)) > 0
    )
    contract = read(contract_path)
    buildcfg = read(buildcfg_path)
    delivery = read(delivery_path)
    coordinator = read(coordinator_path)
    wired = (
        'MANGA_PATH = "/v1/manga/sources"' in contract
        and "currentManga()" in buildcfg
        and "MangaWireParser" in delivery
        and "resolveSource()" in coordinator
        and "MANGA_SOURCE_PICK" in coordinator
        and "config.mirrors" in source
    )
    print(f"MANGA_CHECK item=源数据化 ok={1 if block_ok and cfg_ok and wired else 0} "
          f"订阅块={block_ok} 字段齐={cfg_ok} 下发接线={wired}")
    rc |= 0 if block_ok and cfg_ok and wired else 1

    return rc


def live_checks(root: str) -> int:
    """逐镜像跑一遍「首页 → 章节 → 页图」，token 与 logcat 对齐。"""
    import urllib.parse
    import urllib.request

    source = read(os.path.join(root, "app/src/main/java/com/fanqie/media/manga/CopyMangaSource.kt"))
    # MIRRORS 存裸域名（代码里自己拼 https://），这里同一口径。
    mirrors = re.findall(r'"([a-z0-9.]+\.[a-z]{2,})"', re.search(r"val MIRRORS = listOf\((.*?)\)", source, re.S).group(1))
    version = API_VERSION_RE.search(source).group(1)
    resolution = RESOLUTION_RE.search(source).group(1)
    rc = 0
    failures = 0
    for host in mirrors:
        base = f"https://{host}/api/v3"
        headers = {
            "Accept": "application/json",
            "Origin": "https://2025copy.com",
            "Version": version,
            "Region": "0",
            "Webp": "0",
            "platform": "1",
            "User-Agent": "Mozilla/5.0",
        }

        def get(link: str, raw: bool = False):
            request = urllib.request.Request(link, headers=headers)
            with urllib.request.urlopen(request, timeout=15) as response:
                if raw:
                    return response.status, response.headers.get("Content-Type", ""), len(response.read(200_000))
                return json.loads(response.read(600_000).decode("utf-8", "replace"))

        try:
            comics = get(base + "/comics?limit=3&offset=0&ordering=-datetime_updated")
            items = comics["results"]["list"]
            # 源里字段叫 path_word（不是 path），搞错会 KeyError。
            path = items[0]["path_word"]
            chapters = get(base + f"/comic/{path}/group/default/chapters?limit=3&offset=0")
            uuid = chapters["results"]["list"][0]["uuid"]
            chapter = get(base + f"/comic/{path}/chapter/{uuid}")
            contents = chapter["results"]["chapter"]["contents"]
            raw_url = contents[0]["url"]
            url = re.sub(r"\d+(?=x\.(?:jpg|webp)$)", resolution, raw_url)
            status, ctype, size = get(url, raw=True)
            ok = status == 200 and ctype.startswith("image/") and size > 5_000
            print(f"MANGA_PROBE_SOURCE source=manga-copymanga host={host} ok={1 if ok else 0} "
                  f"comic={path} pages={len(contents)} img={status} {ctype} {size}B")
            rc |= 0 if ok else 1
        except Exception as exc:  # noqa: BLE001
            # 单个镜像挂了不算红（代码里会依次重试），全挂才是红。
            print(f"MANGA_PROBE_SOURCE source=manga-copymanga host={host} ok=0 reason={exc}")
            failures += 1
            continue
    if failures == len(mirrors):
        print(f"MANGA_PROBE_SOURCE source=manga-copymanga ok=0 reason=所有 {len(mirrors)} 个镜像全部不可达")
        rc = 1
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
        print("漫画板块机检: PASS")
    return rc


if __name__ == "__main__":
    sys.exit(main())
