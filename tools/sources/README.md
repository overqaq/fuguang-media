# 收源推送周期（Mac → VPS → 客户端）

一句话：**Mac 负责收和验，VPS 负责存和发，客户端开 app 自动拿最新。**

```
Mac (launchd, 每 6h)
  tools/sources/publish_cycle.sh
    ├─ 1) 直播  tools/liveaudit/refresh_live_list.sh   收源 → 探线 → 出内置清单 + 门禁
    ├─ 2) 点播  tools/sources/probe_vod_round.py       DoH + --resolve 直连，测活/内容/可播链
    ├─ 3) 合并  tools/sources/build_vod_doc.py         实测 → priority，bump vod_version
    ├─ 4) 推送  scp → import_m3u.py（直播）/ 覆盖 vod_sources.json（点播）
    └─ 5) 自检  两个下发口都要 200，点播版本号必须变
            ↓
VPS https://api.example.com（自建下发服务器）
    GET /v1/sources        直播清单（channels + 每条线 state/evidence/rank）
    GET /v1/vod/sources    点播池（sources + priority + vod_version）
            ↓
客户端冷启动自动拉（已有实现，构建时给 SOURCES_BASE_URL 就亮）
```

## 为什么验在 Mac 不在 VPS

直播线和 maccms 采集站基本都是国内 CDN。海外 VPS 直连测出来的延迟对中国用户
没有代表性，会把好站判成慢站。本地国内宽带出口跟用户侧同构，所以**验在本地、
VPS 只存发**。VPS 上那个 `tools/liveness_probe.py` 是另一条线（S2 判活），别混。

## 用法

```sh
bash tools/sources/publish_cycle.sh                 # 完整一轮（直播探线要几十分钟）
bash tools/sources/publish_cycle.sh --skip-live     # 只跑点播（快）
bash tools/sources/publish_cycle.sh --dry-run       # 不推送，只看合并结果

bash tools/sources/install_cycle.sh install         # 装 6 小时定时器
bash tools/sources/install_cycle.sh status          # 状态 + 最近三轮结果
bash tools/sources/install_cycle.sh run             # 立刻手动触发一轮
bash tools/sources/install_cycle.sh uninstall
```

产物都落在 `outputs/evidence/source_cycle/`：`round_<时间戳>.log`（整轮日志）、
`vod_probe.json`（点播逐源实测）、`vod_sources_<时间戳>.json`（推上去的清单）。

## 补台：按已 confirmed 主机猜兄弟流（`guess_sibling_streams.py`）

某个台整池候选全死（CCTV-1 就这样）时，重跑老候选永远补不回来——得**猜新线**：
已 confirmed 的同一主机往往有同命名规律的兄弟流，只是没被公开清单收录。

```sh
# 1) 猜候选：从判定缓存里只挑 verdict=confirmed 的流抽命名模板，目标台代号换成 cctv1/cctv1hd/cctv1md/...
python3 tools/sources/guess_sibling_streams.py \
    --m3u app/src/main/assets/iptv/cn_prefiltered.m3u \
    --confirmed outputs/evidence/source_chain_20261222/content/content_cache.json \
    --need cctv1 --out /tmp/guess_cctv1.m3u

# 2) 送内容闸**之前**先按 host 预筛（雷797）：同频道、池子里已有同主机的线，
#    直接跳过——同主机变体就算判成 confirmed 也会被 dedupe_gate 挡回，白烧抽帧预算。
#    开关读同一份 dedupe_rules.json 的 live.one_url_per_host_per_channel（雷742）。
python3 tools/sources/candidate_prefilter.py \
    --candidates /tmp/cand.json --pool app/src/main/assets/iptv/cn_prefiltered.m3u \
    --out /tmp/kept.json --evidence outputs/evidence/.../prefilter.json

# 2.5) 可达粗筛：**实测不划算，默认不加**（第十二轮，雷802）。
#    安全档比直接全探还慢 7.6%（全探本来就 12 路并发，死线耗时和好线耗时在墙上时间里重叠），
#    激进档快 34% 但误杀 5%。工具留着给串行/低并发场合：
#    python3 tools/sources/coarse_screen.py --candidates cand.json --out kept.json --evidence ev.json

# 3) 预筛剩下的必须过闸（台标 OCR + 音频三条判定 + 广告循环），HTTP 200 只算拉得通
python3 tools/sources/verify_live_content.py --m3u /tmp/guess_cctv1.m3u --all \
    --out outputs/evidence/source_chain_20261222/content/guess_verdict.json

# 4) 过闸的写进 server/source_intake/manual/*.m3u（手投池，优先级最高）+ 清单正本，再走 publish_cycle 推
bash tools/sources/publish_cycle.sh --skip-live
```

三条硬规矩（都是踩出来的，详见 docs/pits.md 雷731/雷732）：

- **只认 confirmed**：模板只从判定缓存里 `verdict=confirmed` 的流抽，拿死线当模板会猜出一堆垃圾。
  末段是 `1080p`/`index` 这种清晰度/入口名的 url 不当模板。
- **302 写短链不写跳转后的地址**：`gslb/…?id=`、`live/xxxhd.m3u8` 每次 302 到**不同后端**并现签
  `jsbt/jsbk`、`u=/t=/k=` token，把跳转后的地址写死 = 写了一条会过期的线。
  端上跟不跟跳转查代码：`FanqiePlayer.kt` 的 `HeaderHttpFactory` 里 `setAllowCrossProtocolRedirects(true)`，跟。
- **一次拉不通不算死**：GSLB 会轮死后端，`content_rules.json` 的 `playlist_retries`（默认 4）负责重试；
  这类线的判定天然会在 confirmed/unverified 之间翻，别因为一轮 unverified 就删线。

## 源列表签名（已开）

两端代码早就写好了，只是一直没配 key。配法：

```sh
# 服务器（一次性）：key 写进 env，drop-in 挂上去
#   注意 systemd 的 drop-in **必须叫 *.conf**，叫 .env 会被默默忽略（踩过）
sudo tee /etc/crowd-latency-sources.env <<< "CROWD_SOURCES_SIGN_KEY=<key>"
sudo chmod 600 /etc/crowd-latency-sources.env
sudo mkdir -p /etc/systemd/system/crowd-latency.service.d
echo -e '[Service]\nEnvironmentFile=/etc/crowd-latency-sources.env' \
  | sudo tee /etc/systemd/system/crowd-latency.service.d/sources-sign.conf
sudo systemctl daemon-reload && sudo systemctl restart crowd-latency

# Mac：key 存 ~/fanqie-source-cycle/sources_sign.key（不进 git），
# 并写进 ~/.gradle/gradle.properties，以后裸构建自动带上
```

验过的三件事：

```
服务器：两个口都出 X-Fuguang-Signature，本地 openssl 算的 HMAC 完全一致
客户端：SRC_VERIFY ok=true alg=hmac-sha256 / SRC_FETCH ... verified=true
单测  ：hmacSignatureRoundTripsAndRejectsTampering 过（改一个字节就拒收）
```

**为什么选 HMAC 而不是先上 TLS**：如果客户端直连裸 IP 服务端，
公共 CA 不给裸 IP 签证书，要 TLS 得先有个域名（域名 + Let's Encrypt 免费证书，
或者自签 + 客户端钉证书）。HMAC 不用改网络拓扑就能挡住“中间人换源列表”。
key 在 APK 里，所以它防的是网络路径上的攻击者，不防拿到手机逆向的人。

## 客户端怎么开这条链

构建时给地址就亮，不给就是内置清单模式（远程是暗的）：

```sh
./gradlew :app:assembleDebug -PfanqieSourcesBaseUrl=https://api.example.com
# 要签名校验再加：-PfanqieSourcesHmacKey=<key>（服务器 CROWD_SOURCES_SIGN_KEY 同值）
```

实测冷启动日志示例：

```
SRC_FETCH ok=true url=https://api.example.com/v1/sources version=20260753 sources=554 elapsed_ms=855 cache_write=yes
SRC_APPLY tier=network version=20260753 sources=554 reason=network
VOD_FETCH ok=true url=https://api.example.com/v1/vod/sources vod_version=20270002 sources=5 elapsed_ms=387
```

## 已知边界

- **macOS TCC 不让 launchd 起的进程读 `~/Documents`**（实测 `Operation not permitted`，
  跟脚本放哪儿无关，它拦的是路径）。所以定时轮**不在仓库里跑**：
  `install_cycle.sh install` 把要用的脚本+数据 rsync 到 `~/fanqie-source-cycle/`，
  plist 指那里。**仓库改了脚本必须重跑一次 install** 才生效。
  定时轮产物在 `~/fanqie-source-cycle/outputs/`，不回写仓库（免得两边互盖）。
- **launchd 的 `StartInterval` 只在机器醒着时计时**。合盖睡一整天，醒来不会补跑欠下的
  轮次，所以额外开了 `RunAtLoad`（登录即跑）。要"每天固定几点"就得换
  `StartCalendarInterval`。
- **版本号从服务器现值往上加**，不看仓库副本：两边同号的话客户端认为没变，
  直接用缓存，新的 priority 就白推了。
- **传输是 http 不是 https**，靠 HMAC 签名保真（2026-12-22 已开，见下节）。
  签名只保证**来源真实**（中间人换不了源列表），不保内容保密——列表本身不是秘密。
- **点播 priority 只反映 Mac 这条出口的速度**，不等于用户侧最优。客户端本地实测仍是
  最终修正（众包 `/v1/ranking` 那条线管地区先验）。
- 直播推送走 `import_m3u.py`，按 m3u 的 sha256 幂等：清单没变就是 no-op，不会重复入库。
- 判活口径：点播要同时满足「接口 2xx + total>0 + detail 里解析出 http 直链」才算活，
  HTTP 200 但空壳一律判死（雷 704 的口径：没验到真东西不许说好）。

## SLA 看门狗（老板 2026-12-23 01:59 硬性指标）

**指标**：央视 + 热门台 >= 3 条「可用活源」，其他台 >= 1 条；达不到就一直找源。
「可用」= 可达（首分片取到 >=50KB）**且**有声音（有音轨 + 编码在安卓白名单 + mean > -60dB）。

```sh
python3 tools/sources/check_source_sla.py            # 全量检测（约 8 分钟）
python3 tools/sources/check_source_sla.py --only-hot # 只测央视+热门（快）
bash tools/sources/source_sla_watch.sh               # 检测 + 报警 + 自动派补源单
bash tools/sources/install_cycle.sh runsla           # 立刻手动触发一轮看门狗
bash tools/sources/install_cycle.sh status           # 看两个定时器状态 + 最近日志
```

- 定时器 `com.fanqie.sourcela`（launchd，2 小时一轮），跟收源周期共用镜像 `~/fanqie-source-cycle`
- 不达标 → 报警发本线线程 + 自动 `alma herdr send hc:t2v` 派补源单
- 防刷屏：缺口签名没变时报警 6 小时最多一次、派单 4 小时最多一次；
  派单没成功（工位忙）**不记 dispatch_at**，下轮自动补派
- 产物正本 `~/fanqie-source-cycle/outputs/evidence/source_sla/`：
  `latest.json`（机器读）/ `latest.md`（人读）/ `watch.log` / `watch_state.json` / `audio_cache.json`（音频判定 24h 缓存）
