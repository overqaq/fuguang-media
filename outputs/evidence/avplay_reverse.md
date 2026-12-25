# AvPlay 逆向报告 —— 源体系 / 选源 / 记录 / 播放链路

任务：老板要做开源影视聚合（本地 Jellyfin 管成员+记录，线上源池动态增删，播放 302 到最快源，客户端硬解），AvPlay 是灵感来源。本报告回答「人家是怎么做的」，做到**机制定位 + 原理判定**为止，不做改名/重打包/签名/装机。

---

## 0. 材料、身份与方法（全部实测）

### 0.1 安装包来源（GitHub 被封，改走官网）

任务书给的发布仓 `anonymousjav/AvPlayRelease` **已被 GitHub TOS 封锁**，releases 页只剩通用壳页，拿不到资产直链：

```
$ curl -sL -m 30 https://api.github.com/repos/anonymousjav/AvPlayRelease
{"message":"Repository access blocked",
 "block":{"reason":"tos","created_at":"2026-11-25T12:07:02Z","html_url":"https://github.com/tos"}}
```

⇒ **star 数 2066 未核实**（仓库被封，API 与页面都取不到 stargazers_count）。改从官网取包：

```
$ curl -sL https://javrocket.top | grep -oE 'href="[^"]*\.(apk|ipa)"'
href="https://dl.javrocket.top/v2.3.1/AvPlay-2.3.1.apk"
href="https://dl.javrocket.top/v2.3.1/AvPlay-2.3.1.ipa"
```

### 0.2 成品文件与校验（验收线 1）

```
$ ls -l AvPlay-2.3.1.apk
-rw-r--r--  39463672   AvPlay-2.3.1.apk        # 39,463,672 字节（37.6 MiB）
$ md5 -q AvPlay-2.3.1.apk
00d9657faffa00aa3eca285b4d14134d
$ shasum -a 256 AvPlay-2.3.1.apk
981e790006f69673337e6f0891637adcd520eafdfca16a94e4cf373e5f4b73a8
$ file AvPlay-2.3.1.apk
Zip archive data, at least v0.0 to extract, compression method=deflate
```

下载注意：`dl.javrocket.top` 直连 TLS 握手前几秒会 0 字节，早两次 `SSL_ERROR_SYSCALL`（10s 超时）；带 `--retry 3` 后直连成功（**全程未挂代理**，实测均速 5.9 MB/s）。官网另有 macOS dmg / windows zip，说明是多端产品。

### 0.3 壳类型判定（按坑条款第一步）

```
$ unzip -l AvPlay-2.3.1.apk | grep -iE "libjiagu|libSecShell|libDexHelper|libnagion|ijiami|libmobisec|startApp"
（无输出）
$ unzip -l AvPlay-2.3.1.apk | grep -oE "classes[0-9]*\.dex"
classes.dex classes2.dex ... classes8.dex      # 8 个明文 dex，共约 90 MB
```

⇒ **无商业加固**（无 jiagu/360/腾讯/爱加密标记，dex 全明文），**不需要脱壳**，静态分析无遮挡。

### 0.4 技术栈判定（实测）

```
$ aapt dump badging AvPlay-2.3.1.apk | grep -E "^package|application-label:|launchable"
package: name='com.av.playground' versionCode='2030101' versionName='2.3.1' ...
application-label:'AvPlay'
$ unzip -l AvPlay-2.3.1.apk | grep composeResources | head -1
assets/composeResources/avplay.composeapp.generated.resources/drawable/...
```

- **Compose Multiplatform / Kotlin Multiplatform**（模块名 `AvPlay:composeApp`，`assets/composeResources`，同一套代码出 Android/iOS/macOS/Windows）。
- 网络栈 **Ktor client + kotlinx.serialization + coroutines Flow**；API 结果包装用 `com.skydoves.sandwich.ApiResponse`；图片 Coil3；存储 **Room + DataStore**；埋点 Firebase Crashlytics/Analytics + Mixpanel。
- 反编译：`jadx 1.5.1 --no-res` → 36238 个 java，122 处方法级报错（协程方法体 jadx 反编译不了，不影响结构判定）。自有代码包 `com.javrocket.playground`（1330 ui / 579 service / 200 model / 145 player / 133 store / 81 sync / 65 data / 54 network / 40 database / 34 webview）。

---

## 1. 源体系：内置源从哪来、什么协议、怎么增删

### 1.1 源是**代码内适配器**，不是数据表（实测）

`com/javrocket/playground/service/` 下每个源一个子包，共 **15 个**：

```
aggregator  av01  avdb  btdigg  huangguo  javdb  javlibrary  javmenu
javrocket   memojav  missav  sgpi  whatslink  xchina  xcili
```

内置默认域名硬编码在 `ServiceManager`（节选）：

```java
// ServiceManager.java:186-188
xcili   = ... flowOf("https://xcili.net") ...
btdigg  = ... flowOf("https://btdig.com") ...
whatslink = ... flowOf("https://whatslink.info") ...
// 各适配器包内
av01:      "https://www.av01.media"  "https://customers.iw01.xyz/api/v1/videos"
avdb:      "https://avdbapi.com"
huangguo:  "https://huangguoai.com"
sgpi:      IMG_BASE_URL = "https://jmtp731.zbx999.com"
missav:    "https://surrit.com/"
javdb:     "https://c0.jdbstatic.com" "https://jdforrepam.com" "https://tp.spfcas.com/rhe951l4q"
```

### 1.2 域名可**远程下发覆盖**，三层优先级（实测，这是本单最有价值的一条）

远程配置文件 `/avplayground_config.json`（dex 字串表实测存在），反序列化成 `model/Config`：

```java
// model/Config.java
private final Ads ads;  private final String homeLink;
private final Urls urls; private final Version version;   // version: versionCode/versionName/updateDescription
// model/Urls.java —— 每个源一条 UrlConfig(baseUrl)，共 10 条：
huangguo javdb javdbApiImage javgg javguru javlib javmenu memojav missav xchina
```

生效逻辑在 `service/WebsiteUrlConfigurationKt`：

```java
public static final Flow<String> websiteUrlConfiguration(
        Flow<LocalUrl> local,        // 用户自定义域名（LocalUrlStore）
        Flow<String> server,         // 远程 Config.urls.<source>.baseUrl
        Flow<Boolean> customEnabled) // 用户是否允许自定义该源域名
```

⇒ **优先级 = 用户自定义（开关开）> 服务端下发 > 内置默认**，且是 Flow 热更新（`stateIn` + `distinctUntilChanged`），换域名不用发版。`AppViewModel` 在 `"startup"` 和 `"user-agent-ready"` 两个时机调 `updateConfig()`，配置落 DataStore 缓存。

### 1.3 自有后端是**加密下发**（实测）

`sgpi` 是自有内容后端，域名 4 个轮换、随机取一个：

```java
// ServiceManager.java:180-182
List<String> listOf = listOf("https://api.b7f3192.com","https://api.b3d530f.com",
                             "https://api.7d87e17.com","https://api.6b18726.com");
sgpiBaseUrlArray = listOf;
Flow<String> flowOf = FlowKt.flowOf(CollectionsKt.random(listOf, Random.INSTANCE));
```

请求体加密、响应解密（`SGPiService.createEncryptedBody` / `decryptResponse`），算法用 Kotlin Multiplatform cryptography 库：

```
dex 字串: AESUtils / RSAUtils / AES CBC / RSA PKCS1 / PKCS1 / ECB / HmacSHA256
dev.whyoleg.cryptography.algorithms.AES$CBC$Key.cipher(...)   // AES/CBC
dev.whyoleg.cryptography.algorithms.RSA$PKCS1                 // RSA/PKCS1
// SGpiRequestConfig.java
private final String publicKey = "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAtHXnr6i9...";
private final String privateKey = "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQDM3SKlwhVilftpFodFBn4isxrSm9NxG/K3Ux6qQoH77vs7pJkGBr8Yhr1Wom2s2dpXzzXq17Iz0Hx1wooDSKWlQO6Ask9uyw13lTcLYt3TCad3lIIea/BQf75LxTlGyLN0QD9kgY0U+aqhnKxXrSiQ0frjtD11vF8h/KPZydkng7vAsAZAObonjxKoqzU+Nz4UzUdd42xV9kruQ7eUlcz6Fphn6/+Zxc2WdCr/cgVShjShcbH8I4MUPHl16ZuJFs3DM0TgIpL6CD0kLuzvuU/aVgl6eNrwyDq4NL811d+fRX2T6nfiO74TUXZ/3vlbrrrBl5Zy9x2ymP+oL6WP7nYfAgMBAAECggEAOBt0astuCfMjyRNHdushTqWY+gd9cGQEJJtaMa1HZlV8b0hUNKdSXQhCAOE5gnaj6xqwHKJ4huJZw/LE08Nowoq3B35ObPylspOmYLLyJ+Nj/0coH+bWCWYDG0NnvXAoXfVep0sn9Y+vYNXFCbo9+vPXb9ekYYN21psX0QUMOVrIb5tdJ1OY739bvydAotjkIcsQcThL04u1mF+6FNBms7pTiR6Sp+7ZvuDBV1wFZ6OjAIed9aIcSJQqSFVjxwgyHcT6RmzUFCvbVFyoHW/9cJ6Iqw17clQ4RlfXbh1vfhNrFgTiBiMcPKW90ikkpVPYCLajELo2RMtUhIzZ+KULyQKBgQDp/AzPHk5/XW4WcLczCJRsHiRjbSadSH2sSB0r9lq/Ju5hHzOHzXZPXqhWf4A/okuYve33QXe3Eem4TJK3MR+dyUcV99SDqdSRfubyQHQ9vBaR99+wXZA3yGvqnsQQAjROD7wnBkDJ6THi7ulQkS7ewdzpU6HffZtJnACQKzdmgwKBgQDgI6h3qTtla1IoyDDxDNZdmWTBIrBiqKtkhxFUkiSydOF0jMtpdPkjK08r6fBrrof11z1oW+FwmrLmovYpRNb68sLruYWiVR+U4Rz00kTQ1/nusdHaaFJRQk5yLbaitR198LhSCvWg43PKZKkOuCaVmtqy81t5z3mxFf3I0xQ/NQKBgFKP+qEWy5ILkK3gZfRfAahI1oQy3p4/FwE0jP6XNhwfC5w/mzo/GJEXEIU9Bi7uAIjL8+z8L9bsPjEm69oyPjq57BhnU5iF05jnU2yFq76g4MHu2gJscVgNo26tSPdxH62vxa9reG8GlvDBZphkMkqt01qNhR/MPYAyyMwWQ70rAoGBALXAVIDL6w0fjJzjUMR2y3FUzJ3MWkl2Sp0W5Ze1dip7msKe1Odr4gaBvQ54AevfuAJDClmQf+uGlmFtbb0jREx0BFmPs+xhqF1aedeQlhrft5y19txrUazw3pm5teqUgRi51U0589oF9sP9AhWcgDU6P/NyYRASjLRrh8KMX1OtAoGAPQpoII/1154GATbMWCUeRNCawhUDpmPI4hPomc9dmY7AeaB5LbcweuQ5kyHGOtn5ZMQcc0BIWpNP5j8QuCzBVIOZSYBhwQnf2mDvVFo2vQc5Zty1TSNLyTtzkhncuW7FQHoAynBp+pctvKRJkaq9piQStzEEfes94FMWEOaBHDA=";
```

⇒ **混合加密（RSA 包 AES key + AES/CBC 载荷），且公私钥都打进客户端**（防中间人/防脚本，不防逆向）。

### 1.4 源协议是**三合一**（实测）

| 协议 | 证据 | 用在哪些源 |
|---|---|---|
| 自有 REST | `/api/home` `/api/search` `/api/search/hot` `/api/search/suggest` `/api/search/tags/hot` `/api/videos` `/api/videos/{id}` `/api/videos/category/` `/api/videos/tag/` `/api/topics` `/api/ranks/` `/api/site/config` `/api/account/loginByPassword` `/api/account/registerByPassword` `/api/account/me` `/api/account/logout` `/api/v1/videos/search` | huangguo（普通影视）、av01 |
| **苹果CMS（Apple CMS v10）** | dex 字串 `api.php/provide/vod`（与 `/api/account/loginByPassword`、`iframe__shortcode` 同段） | 至少一个影视源走 CMS 标准接口 |
| HTML 爬虫 / WebView 解析 | jable.tv、missav.ws、supjav.com、netflav.com、bestjavporn.com、javdb.com、javlibrary.com、xchina.co、xcili.net、btdig.com、whatslink.info、memojav.org、huangguoai.com、pics.dmm.co.jp | 绝大多数 JAV 源 |

### 1.5 源增删：域名靠下发，**新增源靠发版**（实测 + 推断）

- 域名/镜像轮换：远程 Config + 用户自定义，**不发版即可换**（实测）。
- 新增/删除源：源=代码适配器，必须发版；`Config.version(versionCode/versionName/updateDescription)` + `ui/UpdatePromptDialogKt` 做**应用内更新提示**，下载地址 `AppConst.resolveDownloadUrl(homeLink)`，兜底 `URL_JAVROCKET = https://www.javrocket.top`（实测）。
- 编译期开关也存在：`AppConst.SHOW_XCHINA = false`（实测，说明有的源会整块关掉）。

---

## 2. 选源逻辑：多源测速 / 健康度 / 自动切换

**结论：全部在客户端，服务端不参与选路。** 两套机制并存：

### 2.1 播放地址竞速（并发 + 超时，实测）

```java
// PlaybackAggregatorService(site, baseUrl, userAgent)
discoverTargets(String avId) -> List<PlaybackTarget>
resolveTarget(PlaybackTarget) -> ResolvedPlaybackTarget
resolveTargets(List<PlaybackTarget>, long timeoutMillis) -> List<ResolvedPlaybackTarget>
// PlaybackTarget(id, title, url, referrer)   ← 每个候选自带 referrer
// 竞速器参数（构造默认值，实测）
new PlaybackTargetResolver(loader, defaultPlaybackTargetExtractors(),
        maxDepth = 4, maxPages = 12, concurrency = 3,
        targetTimeoutMillis = 15000, totalTimeoutMillis = 30000)
```

提取器链（实测）：`JavGuruGatewayExtractor → TurboVidExtractor → KnownPlayerExtractor → NestedFrameExtractor`，`awaitAll` 并发，单目标 15 s、总 30 s 封顶，嵌套 iframe 最深 4 层、最多 12 页。

⇒ 这是**「谁先出可用地址用谁」的竞速**，不是带宽测速。

### 2.2 源健康度熔断（实测，可直接抄）

```java
// service/javdb/JavDbCircuitBreaker
failureThreshold / cooldownMillis / openUntilMillis / probeInFlight
recordSuccess / recordFailure / allowRequest / releaseProbe
// 默认阈值（实测常量）
FAILURE_THRESHOLD = 3
COOLDOWN_MILLIS   = 600000        // 10 分钟
// service/javdb/JavDbChannelRouter
Map<String, JavDbCircuitBreaker> breakers;   // 每条通道一个熔断器
execute(channel="userList", capability=API_AND_HTML, operation=READ|WRITE,
        policy=API_PREFERRED_FALLBACK_HTML|HTML_ONLY, ...)
// JavDbCapabilitySupport: API_AND_HTML / API_ONLY / HTML_ONLY
```

⇒ 连续 3 次失败 → 该通道熔断 10 分钟，期间半开探测（`probeInFlight` 只放一个探针）；并且**同一源有 API 与 HTML 两条传输通道，API 优先、HTML 兜底**，按操作类型（读/写）与源能力选通道。

### 2.3 没有的东西（实测未见）

未见跨源带宽测速、未见服务端下发的源优先级表、未见「最快源」的 RTT 统计落库。`drawable/ic_brand_speedtest.xml` 只是图标资源。**推断**：所谓「选最快」在 AvPlay 里等价于「并发解析 + 超时淘汰 + 熔断避坑」。

---

## 3. 记录体系：本地/云端、账号、鉴权

### 3.1 记录全在本地 Room（实测，表结构权威）

```sql
CREATE TABLE IF NOT EXISTS `browse_history` (`source` TEXT NOT NULL, `itemType` TEXT NOT NULL,
  `itemId` TEXT NOT NULL, `title` TEXT NOT NULL, `description` TEXT NOT NULL, `coverPath` TEXT,
  `category` TEXT NOT NULL, `score` REAL NOT NULL, `episodeCount` INTEGER NOT NULL,
  `totalEpisodes` INTEGER NOT NULL, `isFinished` INTEGER NOT NULL, `hot` INTEGER NOT NULL,
  `lastEpisode` INTEGER NOT NULL, `visitedAt` INTEGER NOT NULL,
  PRIMARY KEY(`source`,`itemType`,`itemId`))

CREATE TABLE IF NOT EXISTS `Follow` (`platform` TEXT NOT NULL, `title` TEXT NOT NULL,
  `link` TEXT NOT NULL, `order` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL,
  PRIMARY KEY(`platform`,`link`))

CREATE TABLE IF NOT EXISTS `search_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT,
  `keyword` TEXT NOT NULL, `type` TEXT NOT NULL)
```

要点：观看记录主键是 **(source,itemType,itemId)**（跨源同一部片靠 itemId 归一）；进度只到 `lastEpisode` + `isFinished`，**没有单集内播放点位**；`Follow` 带用户手排 `order`。DAO 侧是 `BrowseHistoryDao.upsertSnapshot` + `pagingSource`（分页）。

### 3.2 云端 = **WebDAV 备份，不是自建云**（实测）

`sync/` 包下只有 `webdav/`：

```
AvPlayWebDavBackup / AvPlayWebDavBackupManifest / EncryptedPayload / PreparedWebDavBackup
FollowSyncItem / DeletedFollowSyncItem / AccountCredentialSyncItem / DeletedAccountSyncItem
WebDavAutoBackupScheduler / WebDavSyncService / DownloadedWebDavBackup / RestoreBackup
```

支持的 WebDAV 端点（dex 字串）：`dav.jianguoyun.com`、`webdav.123pan.cn/webdav`、`webdav.pcloud.com`、`webdav.yandex.ru`、`webdav.hidrive.ionos.com`、`app.koofr.net`。

⇒ 备份是**清单 + 加密载荷 + 墓碑（删除记录也同步）**，`mergeSyncedFollows` / `restoreSyncedFollows` 做合并，`WebDavAutoBackupScheduler` 定时自动备份。没有服务端用户库，换设备靠导回 WebDAV。

### 3.3 账号：没有中心账号，只有「源站账号保管」（实测）

```java
// store/AccountStore
accountByUsernameOrNull / addOrUpdateAccount / deleteAccount / currentAccount
clearApiTokensExcept / exportCredentials / importCredentials / replaceCredentials
resolveAndBindWebAccount / saveWebUsername / getDeletedAccounts / migrateLegacyAccountIfNeeded
AccountBackupSnapshot / AccountCredentialImportResult / AccountCredentialReplaceResult
```

- `AccountStore` = 多账号 + 每账号 API token + 凭据导出/导入（可随 WebDAV 同步）。
- `HuangGuoAccountStore` 走真账号接口：`/api/account/loginByPassword`、`registerByPassword`、`me`、`logout`（**用户名+密码**，未见 OAuth/第三方登录）。
- 源站登录靠 **WebView 自动填表 JS**：`ui/login/AutoFillCheckerKt`（找 `form[action*="/auth/signin"]`、`input[name="user[email]"]` 等并派发 input/change 事件）、`LoginStateCheckerKt`（读导航栏用户名判断是否已登录，用 `sessionStorage.javdb_login_submitted` 标记提交意图）。
- JAVDB 还有会话管理与重定向策略：`JavDbSessionManager`、`JavDbRedirectPolicyKt.JAVDB_LOGIN_PATHS = {"/login","/auth/signin","/user_sessions/new"}`。

---

## 4. 播放链路：直连还是中转、内核、防盗链

### 4.1 直连源站，无服务端中转（实测）

内核 **androidx.media3 / ExoPlayer**：

```java
// player/MediaPlayer.java:164-165
ExoPlayer build = new ExoPlayer.Builder(androidContext)
    .setMediaSourceFactory(new DefaultMediaSourceFactory(createDataSourceFactory(...)))
    .setAudioAttributes(mediaAudioAttributes, true).build();
// 轨道选择：限分辨率/码率/带宽
exoPlayer.setTrackSelectionParameters(maxVideoSize.setMaxVideoBitrate(maxBandwidth...).build());
```

`lib/` 下**没有任何播放器原生库**（无 ijkplayer/libmpv/libvlc，只有 crashlytics、sqliteJni、androidx graphics path、datastore counter）⇒ 纯 ExoPlayer，**硬解交给系统 MediaCodec**（与老板要的「客户端硬解」一致）。

### 4.2 取址靠 WebView 注入 JS 嗅探（实测，本单第二有价值）

`ui/web/WebViewMediaProbeScripts` 内嵌一大段 HookJavaScript，注入源站页面后：

- hook `window.fetch`、`XMLHttpRequest.open`、`HTMLMediaElement.prototype.src` setter、`setAttribute('src')`、`Hls.prototype.loadSource`；
- 兜底读 `performance.getEntriesByType("resource")`（注释明说：iOS WebKit 可能在 `video.src` 可观测前就发 HLS master）；
- 媒体地址正则：`/m3u8|mpd|mp4|m4s|\.ts(?:[?#]|$)|\/master\.txt(?:[?#]|$)|hls|dash|playlist|video/i`；
- 通过 `window.kmpJsBridge.callNative("avplayMediaProbeEvent", json)` 回传原生；
- 特例破解：JavGuru 网关（读 `window.cfg.cid/base/rtype/keys`，把 `cfg.keys` 指向的属性拼起来 **字符串反转** 拼出播放地址）、av01 `/cdn-access` 取 `access_token`、vidara `/api/stream` POST `{filecode,device}` 取 `streaming_url`；
- Cloudflare 处理：检测 `just a moment`、`#challenge-form`、`.cf-turnstile`、`challenges.cloudflare.com` → 上报 `probe.challenge`；还有 `ui/cloudflare/` 专门过签；
- 自动点播放：`activateKnownPlayer()`（`start_player()`、`#overlay_layer`、`[onclick*=start_player]`）。

⇒ 架构是 **「WebView 当取址器 + ExoPlayer 当播放器」**：源站的 JS/加密/风控都在 WebView 里跑完，真实媒体 URL 交给原生播放器直连拉流。

### 4.3 防盗链 = UA + Referer + Cookie 三件套，且双向同步（实测）

```java
// network/WebViewHttpIdentity：产出请求头 "User-Agent" / "Referer" / "Cookie"
userAgent = AppUserAgentManager.getUserAgent();          // 从 WebView 实际 UA 记录
recordUserAgent(url, ua); cookieHeader(url)              // WebViewCookieStoreProvider
// player/AndroidPlaybackHttpDataSource（自研 media3 DataSource）
persistSetCookies(url, headers) → AppWebViewCookieStore.saveSetCookieHeaders(url, list)
// 还有 gatewayRequest / recovery 两条恢复路径
// ui/detail/online/OnlinePlaybackProviderKt: Av01CdnCredentialKey = "cdn-access-token"
//   + av01RefreshingCredentialProvider（token 过期自动续）
```

⇒ **播放器发出的请求与 WebView 会话完全同构**（同 UA、同 Referer、同 Cookie），并且播放器收到的 `Set-Cookie` 会**回写 WebView cookie store**，形成闭环；CDN token 有专门的刷新 provider。

---

## 5. 栏目与权限

### 5.1 分区（实测）

导航路由与 ui 子包：`home`（推荐）、`latest`、`ranking`、`category`、`search`、`follow`（追）、`favorites`、`actor`/`actorDetail`、`detail`、`list`/`userlist`、`account`、`profile`、`settings`、`diagnostic`（诊断页）、`web`（自定义网页源）、`webview_media_probe`。

内容分区靠**源类型**而非「JAV/普通影视」两套 UI：
- JAV 类：javdb / javlibrary / missav / memojav / xchina / xcili / btdigg / whatslink / avdb / javmenu / javgg / javguru；
- 普通影视：`huangguo`（黄果，REST + 账号 + topics + ranks）、`sgpi`（影库/图文：homePage/filmDetails/libraryDetail/tagDetail/articleSearch/columnistDetail）；
- `AppConst.SHOW_XCHINA = false` 编译期整块隐藏某源。

### 5.2 成员 / 家长控制（实测未见）

全库未见 PIN、家长锁、成人内容开关、多用户 profile 的实现（`grep` adult/teen/kids/pin/lock/nsfw/safe 在 model/store/ui.category 无命中）。权限相关只有三件事：**源站账号登录**、**Cloudflare 过签**、**API token 管理**。

⇒ **推断**：AvPlay 是单机单用户产品，「成员/家长控制」这一层它没做，正好是我们相对 Jellyfin 要补的部分。

---

## 6. 服务端形态（能推断的都标了）

抓到的域名/接口清单（实测，按角色分组）：

| 角色 | 域名/接口 | 判定 |
|---|---|---|
| 配置与发布 | `www.javrocket.top`、`/avplayground_config.json`、`dl.javrocket.top/v2.3.1/*` | 实测：静态托管配置 JSON + 安装包 |
| 自有内容后端 | `api.b7f3192.com` / `api.b3d530f.com` / `api.7d87e17.com` / `api.6b18726.com`（随机取一），`IMG_BASE_URL=jmtp731.zbx999.com`；AES/CBC + RSA/PKCS1 | 实测：哈希化域名池 + 加密载荷 |
| 源站自身 API | `huangguoai.com`（`/api/home`、`/api/search*`、`/api/videos*`、`/api/topics*`、`/api/ranks/`、`/api/site/config`、`/api/account/*`）、`customers.iw01.xyz/api/v1/videos`、`www.av01.media`、`avdbapi.com` | 实测 |
| CDN/风控 | `c0.jdbstatic.com`、`jdforrepam.com`、`tp.spfcas.com/rhe951l4q`、`surrit.com`、`pics.dmm.co.jp`、`/cdn-access`、`/api/stream` | 实测 |
| 埋点 | Firebase（crashlytics/analytics/app-measurement）、Mixpanel（`api.mixpanel.com`） | 实测 |

**架构推断**（标推断）：AvPlay **没有统一媒体后端**——服务端只做三件事：下发配置 JSON（版本+域名+广告位）、提供自有内容 API（sgpi/huangguo）、托管安装包。目录、搜索、解析、选路、播放、记录**全在客户端**；跨设备一致性靠用户自己的 WebDAV。这是典型的「重客户端、轻服务端、抗封锁」形态：域名可换、源可增可减、服务器几乎不承担带宽。

---

## 7. 可借鉴清单（映射到我们 MVP 的模块）

| # | AvPlay 的做法 | 对应我们的模块 | 具体落地建议 |
|---|---|---|---|
| 1 | **源地址三层优先级**：用户自定义 > 远程 Config > 内置默认，且是 Flow 热更新（`websiteUrlConfiguration(local, server, customEnabled)`） | **源注册表** | 源注册表存三层：内置默认（代码）+ 远端下发（`/sources.json`）+ 用户覆盖（带开关）。运行时按优先级合成，换域名/镜像**不发版** |
| 2 | **源 = 适配器 + 能力声明**：`JavDbCapabilitySupport(API_AND_HTML/API_ONLY/HTML_ONLY)` + `JavDbTransportPolicy(API_PREFERRED_FALLBACK_HTML/HTML_ONLY)` + `OperationKind(READ/WRITE)` | **源注册表 / 选路** | 源注册表每条记录带 `capabilities` 与 `transport_policy` 字段；调用方按「读还是写」选通道，API 挂了自动降级 HTML 爬虫 |
| 3 | **每源熔断器**：`FAILURE_THRESHOLD=3`、`COOLDOWN=600000ms`、半开单探针（`probeInFlight`），按通道 key 存 Map | **选路** | 源池健康度直接抄：连续 3 败 → 摘除 10 分钟 → 半开放一个探针。比「测速打分」实现成本低、效果稳 |
| 4 | **播放地址并发竞速**：`resolveTargets(list, concurrency=3, targetTimeout=15s, totalTimeout=30s, maxDepth=4, maxPages=12)`，候选自带 `referrer` | **选路 / 播放** | 「302 到最快源」的实现口径：不是先测速再选，而是**并发解析 + 首个可用即返回 + 超时淘汰**；候选结构里必须带 `referrer`（否则换源后防盗链失效） |
| 5 | **WebView 取址 + 原生播放器直连**：注入 JS hook fetch/XHR/`video.src`/`Hls.loadSource`/`performance` 资源计时，回传原生交给 ExoPlayer | **播放** | 遇到 JS 加密/风控源（我们迟早会碰），别硬解算法：内嵌 WebView 跑源站 JS，嗅探真实 m3u8 交原生播放器；保留 `performance` 兜底（iOS/WebKit 时序坑它已踩过） |
| 6 | **防盗链三件套 + Cookie 回写闭环**：`WebViewHttpIdentity` 出 UA/Referer/Cookie，播放器 `Set-Cookie` 回写 WebView store，CDN token 有刷新 provider | **播放** | 自研 media3 `DataSource`，请求头与取址会话同构；把 `Set-Cookie` 写回共享 cookie store；CDN token 单独做 refresh provider（`cdn-access-token` 模式） |
| 7 | **记录本地优先 + WebDAV 加密备份（含墓碑）**：`AvPlayWebDavBackup` + Manifest + `EncryptedPayload` + `DeletedFollowSyncItem`，`WebDavAutoBackupScheduler` 定时 | **记录 / 权限** | 我们记录放 Jellyfin，但**源站账号凭据与自定义源列表**该走这条路：清单+加密载荷+删除墓碑，用户自带 WebDAV/网盘，不建自己的云账号 |
| 8 | **源站账号保管 + WebView 自动填表**：`AccountStore`（多账号+API token+导出导入）、`AutoFillChecker`/`LoginStateChecker` JS | **权限** | 「成员登录源站」不要试图做协议对接（源站没 API）：保管凭据 + WebView 自动填表 + DOM 判登录态，是现实可落地的权限方案 |
| 9 | **观看记录主键 (source,itemType,itemId) + `lastEpisode`/`isFinished`** | **记录** | 跨源同一部片必须靠归一 ID 合并（AvPlay 用 itemId）；反面教训：**它没存单集内播放点位**，我们要存（Jellyfin 本来就有 `PlaybackPosition`） |
| 10 | **抗封锁三件套**：哈希化 API 域名池随机取一 + 载荷加密（RSA+AES）+ 应用内更新提示（`Config.version` + `UpdatePromptDialog`） | **源注册表 / 运维** | 我们开源后域名同样会被封：API 域名池 + 配置 JSON 里带最新版本与下载地址，是低成本抗封锁基线 |

---

## 8. 移交段（不算本单活，仅列改动点）

本单**未做**改名/重打包/签名/装机（按任务书边界）。若后续要基于 AvPlay 做二次分发，改动点：

1. 应用名 `AvPlay` 在 `assets/composeResources`（Compose 资源）+ `AndroidManifest` label，改名需同时处理多语言 label（`application-label-*` 全为 AvPlay）。
2. 包名 `com.av.playground` 与 `AppConst.URL_JAVROCKET`、Telegram 群链接、`/avplayground_config.json` 路径都是产品身份，换皮要一并改。
3. 埋点（Firebase + Mixpanel）需在换皮时关掉或换成自建统计，否则数据回流原作者。
4. 重签名后 `SGPiRequestConfig` 的 RSA 公私钥不受影响（不绑签名），但**服务端可能按 UA/版本灰度**，需实测 `updateConfig` 是否返回旧版本导致弹窗。
5. 装机验证需真机（含 Cloudflare 过签与 HLS 播放），模拟器不具代表性。

---

## 9. 静态分析的边界（哪些没答到）

- `PlaybackTargetResolver.resolveAll`、`SGPiService.createEncryptedBody`、`JavDbChannelRouter.execute` 三个方法 jadx 反编译失败（协程/大方法），**判定依据是构造参数、字段、调用点与 dex 字串**，不是方法体逐行；结论方向可靠，细节参数（如熔断半开时长）以字段默认值为准。
- 未运行 App（本单静态为主，任务书要求不装模拟器抓包），所以「竞速实际耗时」「熔断真实触发」属**推断**，已逐条标注。
- `sgpi` 后端真实响应体未取（需带加密握手），接口清单来自 dex 字串与方法名。

---

## 附：本次用到的关键命令

```bash
# 取包（GitHub 被封 → 官网直链，直连不挂代理）
curl -sL https://javrocket.top | grep -oE 'href="[^"]*\.(apk|ipa)"'
curl -fL --noproxy '*' --retry 3 -o AvPlay-2.3.1.apk https://dl.javrocket.top/v2.3.1/AvPlay-2.3.1.apk
md5 -q AvPlay-2.3.1.apk; shasum -a 256 AvPlay-2.3.1.apk

# 壳判定 + 包信息
unzip -l AvPlay-2.3.1.apk | grep -iE "libjiagu|libSecShell|libDexHelper|ijiami"   # 空 = 无壳
aapt dump badging AvPlay-2.3.1.apk | grep -E "^package|application-label:|launchable"

# 反编译与检索
jadx --no-res -j 4 -d jadx_out AvPlay-2.3.1.apk
grep -rn "websiteUrlConfiguration" jadx_out/sources/com/javrocket/playground/service/
grep -rhoE '"/api/[a-zA-Z0-9/_.{}$-]{1,50}"' jadx_out/sources --include=*.java | sort -u
strings -a dex/classes*.dex | grep -oE "(RSA[/A-Za-z0-9]+|AES[/A-Za-z0-9]+|PKCS1|HmacSHA[0-9]+)" | sort -u
grep -oE "CREATE TABLE [^;]*" jadx_out/sources/com/javrocket/playground/database/AppDatabase_Impl.java
```
