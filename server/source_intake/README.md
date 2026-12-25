# S1 收源脚本（server/source_intake）

浮光流水线第一步：把公开直播源**收进来、规范化、裁到上限、出可下发清单**。
每天由 VPS cron 跑一轮，**产出入库不下发** —— 端上拿什么由 S6/S7 决定，本包
绝不改 `app/` 下的端上下发文件（流水线四格约束 8）。

```
三层收源 -> 解析 -> 规范化/去重 -> 分类配额裁剪 -> sources.m3u + subscription.json + 运行报告
```

## 一、输入（钉死）

| 层 | 源 | 角色 | 说明 |
|---|---|---|---|
| 基线 | `app/src/main/assets/iptv/cn_prefiltered.m3u` | 输入（本地读） | 现网 1020 EXTINF / 1011 uniq / 340 频道；也用来建 tvg-id 对齐表 |
| 第 1 层 | vbskycn/iptv `iptv4.m3u` | **主源** | `live.zbds.top` 主、`raw.githubusercontent.com` 回落；每 6h 重建（-L 66.7~68.3%） |
| 第 2 层 | Guovin/iptv-api `ipv4.txt` | **备源/补充池** | Pages 成品断更 >57 天（`Last-Modified` 停在 2026-10-12），**只能当补充池，不能当活水** |
| 补充 | iptv-org `countries/cn.m3u` + `languages/zho.m3u` | 补充源 | 调研 §4 推荐组合里的补充线，补国际/港台中文台 |
| 第 3 层 | `manual/` 目录 | **主人手投** | 丢 `*.m3u` / `*.txt`（M3U 或 `名称,URL`）进去即并入；优先级最高、强制保留 |

### 1.1 渠道正本（2026-12-23 扩张后：34 路登记 / 30 路启用）

老板 2026-12-23 04:26 拍板「多多扩张收集公共源的渠道」。渠道列表正本在
`config/sources.json`，每条带 `channel_kind`（类别）+ `measured`（实测条数/净新增/上游更新时间）。
下表数字是 2026-12-23 实测（`check_source_channels.py` 巡检 + 与现有池查重），**死渠道不收**：

| 渠道类别 | id | 名称 | 类型 | 入池 | 实测条数 | 净新增 | 上次存活 | 上游更新 | URL |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Guovin/vbskycn 及镜像 | `vbskycn` | vbskycn/iptv | m3u | ✅ | 290 | 31 | 2026-12-22 | 2026-12-23 | `https://live.zbds.top/tv/iptv4.m3u` |
| Guovin/vbskycn 及镜像 | `guovin` | Guovin/iptv-api | tvbox | ✅ | 277 | 0 | 2026-12-22 | — | `https://guovin.github.io/iptv-api/ipv4.txt` |
| Guovin/vbskycn 及镜像 | `guovin-ipv6` | Guovin/iptv-api ipv6.txt | tvbox | ✅ | 663 | 465 | 2026-12-22 | 2026-10-12 | `https://guovin.github.io/iptv-api/ipv6.txt` |
| GitHub 近期维护仓库 | `yang-gather` | YanG-1989/m3u Gather | m3u | ✅ | 123 | 0 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/YanG-1989/m3u@main/Gather.m3u` |
| GitHub 近期维护仓库 | `burningc4` | BurningC4/Chinese-IPTV | m3u | ✅ | 58 | 0 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/BurningC4/Chinese-IPTV@master/TV-IPV4.m3u` |
| GitHub 近期维护仓库 | `fanmingming` | fanmingming/live ipv6 | m3u | ✅ | 82 | 13 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/fanmingming/live@main/tv/m3u/ipv6.m3u` |
| GitHub 近期维护仓库 | `taizi-tivplay` | taizi123789/iptv-vod tivplay.m3u | m3u | ✅ | 1000 | 1022 | 2026-12-22 | — | `https://raw.githubusercontent.com/taizi123789/iptv-vod/main/tivplay.m3u` |
| GitHub 近期维护仓库 | `taizi-live` | taizi123789/iptv-vod live.m3u | m3u | ✅ | 336 | 0 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/taizi123789/iptv-vod@main/live.m3u` |
| GitHub 近期维护仓库 | `ccsh-live` | CCSH/IPTV live.m3u | m3u | ✅ | 5250 | 4625 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/CCSH/IPTV@main/live.m3u` |
| GitHub 近期维护仓库 | `ccsh-lite` | CCSH/IPTV live_lite.m3u | m3u | ✅ | 2734 | 2470 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/CCSH/IPTV@main/live_lite.m3u` |
| GitHub 近期维护仓库 | `aptv-main` | Kimentanm/aptv iptv.m3u | m3u | ✅ | 122 | 94 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/Kimentanm/aptv@master/m3u/iptv.m3u` |
| GitHub 近期维护仓库 | `aptv-bjyd` | Kimentanm/aptv 北京移动 | m3u | ✅ | 75 | 75 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/Kimentanm/aptv@master/m3u/bjyd.m3u` |
| GitHub 近期维护仓库 | `aptv-hbyd` | Kimentanm/aptv 河北移动 | m3u | ✅ | 80 | 73 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/Kimentanm/aptv@master/m3u/hbyd.m3u` |
| GitHub 近期维护仓库 | `aptv-sdyd` | Kimentanm/aptv 山东移动 | m3u | ✅ | 457 | 1179 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/Kimentanm/aptv@master/m3u/sdyd.m3u` |
| GitHub 近期维护仓库 | `chinaiptv-all` | hujingguang/ChinaIPTV cnTV1_ALL | m3u | ✅ | 405 | 368 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/hujingguang/ChinaIPTV@main/cnTV1_ALL.m3u8` |
| GitHub 近期维护仓库 | `chinaiptv-guonei` | hujingguang/ChinaIPTV cnTV2_GuoNei | m3u | ✅ | 87 | 77 | 2026-12-22 | — | `https://raw.githubusercontent.com/hujingguang/ChinaIPTV/main/cnTV2_GuoNei.m3u8` |
| GitHub 近期维护仓库 | `wangjiayun` | wangjiayun110-art/iptv-web iptv4.m3u | m3u | ✅ | 1592 | 323 | 2026-12-22 | 2026-04-01 | `https://cdn.jsdelivr.net/gh/wangjiayun110-art/iptv-web@master/iptv4.m3u` |
| GitHub 近期维护仓库 | `stonearro` | stonearro/iptv-playlist all.m3u | m3u | ✅ | 269 | 108 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/stonearro/iptv-playlist@main/output/all.m3u` |
| GitHub 近期维护仓库 | `taizi-vod` | taizi123789/iptv-vod vod.m3u | m3u | ⏸ watch | 825 | 825 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/taizi123789/iptv-vod@main/vod.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-cn` | iptv-org countries/cn | m3u | ✅ | 165 | 0 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/countries/cn.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-zho` | iptv-org languages/zho | m3u | ✅ | 239 | 0 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/languages/zho.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-tw` | iptv-org countries/tw | m3u | ✅ | 32 | 9 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/countries/tw.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-hk` | iptv-org countries/hk | m3u | ✅ | 18 | 7 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/countries/hk.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-mo` | iptv-org countries/mo | m3u | ✅ | 7 | 1 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/countries/mo.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-sg` | iptv-org countries/sg | m3u | ✅ | 11 | 6 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/countries/sg.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-my` | iptv-org countries/my | m3u | ✅ | 6 | 2 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/countries/my.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-yue` | iptv-org languages/yue | m3u | ✅ | 10 | 5 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/languages/yue.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-news` | iptv-org categories/news | m3u | ⏸ watch | 1088 | 1058 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/categories/news.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-sports` | iptv-org categories/sports | m3u | ⏸ watch | 511 | 485 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/categories/sports.m3u` |
| iptv-org 国家/语言/分类 | `iptvorg-index` | iptv-org index.m3u（全球） | m3u | ⏸ watch | 11597 | 11370 | 2026-12-22 | — | `https://iptv-org.github.io/iptv/index.m3u` |
| 接口现拼型 | `alantang-ipv4` | alantang1977/iptv_api live_ipv4.m3u | m3u | ✅ | 1923 | 1873 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/alantang1977/iptv_api@main/output/live_ipv4.m3u` |
| 接口现拼型 | `yang-migu` | YanG-1989/m3u Migu.m3u | m3u | ✅ | 43 | 1 | 2026-12-22 | — | `https://raw.githubusercontent.com/YanG-1989/m3u/main/Migu.m3u` |
| tvbox 站点表直播段 | `qist-itv` | qist/tvbox ITV.txt | tvbox | ✅ | 636 | 636 | 2026-12-22 | — | `https://cdn.jsdelivr.net/gh/qist/tvbox@master/ITV.txt` |
| tvbox 站点表直播段 | `qist-fty` | qist/tvbox FTY/id.txt | tvbox | ✅ | 59 | 59 | 2026-12-22 | — | `https://raw.githubusercontent.com/qist/tvbox/master/FTY/id.txt` |

`⏸ watch` = 实测存活但先不入池（外语台/影视轮播/全球大清单，原因写在 `notes` 里），
不算凑数：启用中的有 30 路，全部实测存活。

**论坛渠道（恩山/电视吧）= 人工渠道**：本轮实测 `agit.ai` 两份直播表返回 200 但是 JS 挑战页、
`肥猫.love`/`饭太硬.top`/`tv.iill.top`/`657.top`/`tvbox.cainisi.cf` 全 404 或 TLS 握手失败，
拿不到稳定 raw 链接 → 记 `channel_kind: forum_manual`，靠 `manual/` 目录手投，不登记自动渠道。

### 1.2 渠道巡检（连续 3 轮死自动标 stale）

```sh
python3 tools/sources/check_source_channels.py                    # 巡检 config 里全部渠道
python3 tools/sources/check_source_channels.py --probe-list /tmp/候选.txt   # 探候选，不登记
python3 tools/sources/check_source_channels.py --only ccsh-live --workers 4
```

逐渠道：Range 探大小（>50MB 记 `too_big` 不整份拉）→ 直连拉取（连接类错误重试 3 次，雷732）→
**核 body**（200 但 `{"error":...}` / HTML 空壳判死，雷722）→ 解析条数 → 与现有池查重算**净新增** →
和上一轮比 Δ。状态写 `out/state/channel_health.json`，**连续 3 轮拉不通标 `stale`**。
产物：`outputs/evidence/source_channels/latest.md`（健康表）+ `latest.json`。

### 1.3 怎么加一条新渠道（三步）

1. **探**：把候选 url 一行一个写进文件，`check_source_channels.py --probe-list`，
   看它是不是真活、能解析出多少条、净新增几条（净新增 0 = 跟现有池重复，不值得加）。
2. **登记**：往 `config/sources.json` 的 `sources` 里加一条
   （`id/name/format/url/fallbacks/min_bytes/stale_warn_days/channel_kind/measured/notes`），
   `fallbacks` 里放 jsdelivr / fastly / gh-proxy 的备用取法；`notes` 写清来源和坑。
3. **验证**：`python3 -m server.source_intake run --repo-root . --out server/source_intake/out`
   跑一轮，看运行报告里这条是不是 `ok`、条目数对不对，再 `check_source_channels.py` 巡检一次。

口径依据：源调研终稿 v1.1（`113,502B / ecc6148c6…`）、合并验收口径
（`6,143B / 0a92763b…`）。推荐组合去重 781 uniq、净新增 682、合并 1693
（本次实跑 1695，vbskycn 滚动重建导致 ±2，报告里有对照）。

### 1.35 闸门：先过可达性+音频，再参与裁池（B 条）

渠道扩张后候选涨 4 倍但 SLA 达标数没涨（雷751），根因是裁池只看分类原始条数、不看能不能播。
现在流水线是 `抓取 -> 规范化 -> 去重 -> **闸门** -> 裁池 -> 产出`：

```sh
# 1) 出闸门判定（跟 SLA 同一套代码口径：可达 = 拉到列表且首分片够大；可用 = 可达 + 有声音）
python3 tools/sources/check_source_sla.py --asset /tmp/探测集.m3u --concurrency 24 \
    --gate-out server/source_intake/out/state/gate.json

# 2) 带闸门跑收源（默认就认 out/state/gate.json，也可 --gate-file 指定）
python3 -m server.source_intake run --repo-root . --out server/source_intake/out
```

规则写在 `params.json` 的 `gate` 段（机检钉住）：每频道最多留 `usable_keep` 条过闸可用线、
`spare_unreachable` 条「探过但不可达」备胎（今天死明天可能活）、`spare_unprobed` 条没探到的；
判定文件超过 `gate_max_age_hours` 小时**整份不采信**，退回无闸门裁法（宁可不裁，不拿过期结论裁线）。
实现 `server/source_intake/gate.py`，单测 `tests/test_gate.py`。

### 1.4 裁池口径（正本 `config/params.json`，机检钉住）

老板 2026-12-23 二期 D 条：配额数字不许悬空（拍板在笔记、执行在代码常量、没人核对）。
正本只有一份 `config/params.json`，代码默认值和 README 必须跟它一致，
`python3 checks/check_trim_params.py` 逐条核对，漂了就红。

| 参数 | 值 | 怎么定的 |
| --- | --- | --- |
| `soft_cap` | 2600 | 各分类 floor 之和（2150）留余量 |
| `hard_cap` | 3200 | soft_cap × 1.2 |
| `class_floors` | `央视` 420、`卫视` 300、`地方` 1150、`港澳台` 160、`其他` 120 | = `lines_per_channel` × 该类台数（央视 136 台 × 3、卫视 94 × 3、地方 1138 × 1、港澳台 155 × 1） |
| `lines_per_channel` | `央视` 3、`卫视` 3、`地方` 1、`港澳台` 1、`其他` 1 | SLA 硬性要求：央视/热门每台 ≥3 条可用活源，其他 ≥1 条 |
| `quota_basis` | `usable_lines` | 裁池配额按**过闸后的可用线数**算，不按原始候选数（B 条） |
| `gate.file` | `out/state/gate.json` | 闸门判定（`check_source_sla.py --gate-out` 产出，跟 SLA 同口径） |
| `gate.usable_keep` | 4 | 每频道最多留几条过闸可用线（need+1 当备胎） |
| `gate.spare_unreachable` | 1 | 每频道最多留几条「探过但不可达」的备胎（今天死明天可能活） |
| `gate.spare_unprobed` | 2 | 每频道最多留几条没探到的（探测预算有限，没探到≠死） |
| `gate.gate_max_age_hours` | 30 | 判定超过 30 小时不采信，退回无闸门裁法（宁可不裁也别拿过期结论裁线） |

```sh
python3 checks/check_trim_params.py     # 口径一致性机检
```

## 二、用法

```sh
# 正常跑一轮（联网）
python3 -m server.source_intake run --repo-root . --out server/source_intake/out

# 只用上次快照（断网排障）
python3 -m server.source_intake run --offline

# 单源失败演练：把主源主地址换成 404，仍要产出、退出码非 0
python3 -m server.source_intake run --override-url vbskycn=https://example.invalid/404.m3u

# 同输入两次跑的幂等复现（输入冻结，不联网、不受源滚动影响）
python3 -m server.source_intake run --replay-dir /path/to/frozen-inputs

# 接入 S2 判活历史（可选），裁法从冷启动切到真实可播率
python3 -m server.source_intake run --playability /path/to/playability.json
```

退出码：`0` 全绿 / `3` 有源失败或降级但**已产出**（报警，cron 会感知）/
`4` 致命（无法产出）/ `2` 用法错。

产出目录（`out/`，**不进 git**）：

```
out/
├── sources.m3u                  # 库内直播源清单（5 类分组，无时间戳 -> 可幂等）
├── subscription.json            # 从现网派生：version+1、generatedAt、url 指库内
├── runs/run-<UTC>.md            # 运行报告（抓取/去重/裁剪/失败源/断言/被裁明细）
├── logs/fetch-<UTC>.json        # 逐源抓取日志（http_code/字节/Last-Modified/curl 命令行/重试）
└── state/                       # 上次快照、版本、运行摘要（幂等与回落用）
```

cron 示例（每天 03:20，错开 S2 判活扫描）：

```cron
20 3 * * * cd /srv/fuguang && /usr/bin/python3 -m server.source_intake run --repo-root . >> /var/log/fuguang-s1.log 2>&1
```

## 三、产出契约

`sources.m3u`：

* `group-title` 归一为 5 类：`央视 / 卫视 / 地方 / 港澳台 / 其他`；
* `tvg-id` 只做**结构性归一后的精确匹配**对齐现网 340 频道表，对不上留空
  （不猜、不模糊匹配、不建人工别名表）；
* `x-source`（来源集合）、`x-rank`（类内偏好名次）、`x-internal`（1=组播/私网，
  公网不可判活，标记但不删）三项是给 S6/S2 的附加信息；
* **不含任何时间戳/版本号**，所以同一批输入连跑两次逐字节相同。

`subscription.json`：

* 从现网 `app/src/main/assets/subscription.json` 派生，**只动三处**：
  `version`（每次成功产出 +1，内容相同也递增）、`generatedAt`、
  `categories.iptv.url`（指向 `lib://source-intake/sources.m3u`）；
* **`epg` 字段原样不动**（仍为 `epg.51zmt.top`）：该字段将由 S9 换成自建地址，
  S1 不碰；`max_channels_per_group` 等其他字段也不动。

## 四、裁池口径（任务书约束 1/4、R4）

* 软上限 **1600**（告警线 / 本轮真裁目标），硬上限 **2000**；
* **分类配额**：央视 / 卫视两个核心类**全额保留**；地方 / 港澳台按 0.9 比例算
  配额并抬到地板（地板 = `max(配置地板, 现网该类条数)`，保证地方不缩水）；
  配额总和超线时先从「其他」类减到地板，再依次压地方 / 港澳台（均不低于地板），
  极端情况才按「可压缩量」等比例压且每类至少留 1 条 —— **地方台不会被整类清空**；
* **类内排序**：有 S2 历史可播率就按可播率降序；冷启动（S2 未上线）按「类内
  均衡」——按频道轮转，每个频道先保 1 条再保第 2 条，频次序由（能对上现网
  tvg-id、非内网专用、源优先级、稳定散列）决定，**不是字典序、不是文件顺序**；
* **人工白名单**（`config/whitelist.txt`，`url` 或 `tvg-id` 一行一条）与
  **主人手投**命中即不裁；
* 某类被裁 >50% 时，报告自动写书面理由（`reason_if_cut_over`）。

## 五、幂等与单源失败

* 同一批输入连跑两次：`sources.m3u` 逐字节相同；`subscription.json` 只有
  `version` / `generatedAt` 两处不同；
* 单源失败**不崩**：主地址失败 -> 回落地址 -> 上次快照，逐级降级；其余源继续；
  有源失败/降级/用陈旧快照时**退出码 3**（报警），产照出；
* 瞬时网络故障（连接失败/超时/TLS/空回包/5xx/限流）**自动重试 1 次**再降级，减少
  「一次抖动就把池子切到另一个口径」的噪声；iptv-org 端点不跨口径回落仓库
  `streams/` 文件（164 vs 525 条，会污染池子），只回落上次快照；
* `--replay-dir` 用本地冻结输入重放（`<source_id>.m3u/.txt`），专供验收/排障做
  「同一批输入两次跑」的逐字节幂等复现；
* 写完临时文件再 `os.replace` 原子替换，失败不留半成品。

## 六、抓取坑（都写在代码里）

* `curl -sS --noproxy '*' -L` 一律照带（雷556 本机 fake-ip 代理；`-L` 是判活主口径）；
* GitHub 系只走 `raw.githubusercontent.com`，不碰匿名 API（雷554 60/h 限流）；
* 响应恰好落在 **~6KB** 窗口判为静默截断（雷589）；
* 新快照 < 上次字节数 **60%** 判为缩水，不覆盖好数据；
* Guovin 的 `Last-Modified`/清单内更新时间超阈值（默认 30 天）在报告里升级为告警；
* 清单内 `🕘️更新时间` 伪条目不会被当成频道（M3U 与 TVBox 两种格式都处理）。

## 七、norm 通用件（S11 复用）

`norm.py` 是**纯函数、零依赖、无 I/O** 的规范化层，S1 与 S11（EPG 免费兜底）
共用同一套规则：

* `url_key()` / `is_internal_only()` —— URL 去重指纹、内网专用标记；
* `display_name_key()` —— EPG display-name 基础规范化（去空格 / 全半角 / 繁简 /
  去「频道」类后缀），S11 用它求同，**不建人工别名表**（约束 11③）；
* `classify()` —— 5 类归一；`align_tvg_id()` —— tvg-id 精确对齐（对不上留空）。

改这里等于改端上 `ChannelNormalizer.kt` 的口径，必须两端同步。

## 八、测试

```sh
python3 -m unittest discover -s server/source_intake/tests -t .
```

覆盖：URL 折叠/令牌原样、频道名与 tvg-id 归一、分类优先级、M3U/TVBox/`#genre#`/
BOM 解析、配额地板与地方不整类清空、白名单强制保留、输入顺序无关（洗牌三遍
结果一致）、版本递增、幂等逐字节、单源失败退出码 3、epg/现网 asset 不动、
手投强制保留。
