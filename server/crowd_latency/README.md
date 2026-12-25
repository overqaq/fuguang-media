# 片源速度众包上报服务（crowd_latency）

浮光 App 客户端把用户侧实测播放延迟上报到自建服务端，按「省份 + 运营商」聚合成本地榜单；
App 冷启动拉取本地区榜单作为排序先验，本地实测仍是最终修正。

- 栈：Python 3.10 + FastAPI + uvicorn（单 worker）+ SQLite（WAL）
- 入口：`nginx :80` → `127.0.0.1:8000`
- 线上主机：自建 Linux VPS（Ubuntu 22.04+，轻量配置即可运行）
- 地区：客户端显式 `province/carrier` > 请求 IP 的 GeoIP 推断 > `unknown`
- 隐私：SQLite 只落 5 个上报字段；不存 IP / 用户标识；nginx vhost `access_log off`；30 天保留

## 接口（只有这三个）

### `POST /v1/reports`

请求体是 JSON **数组**，单批最多 100 条，超过返回 `413`。每条只接受这 5 个字段：

```json
[{"province":"江苏","carrier":"telecom","sourceId":"src-1","latencyMs":138,"ts":1700000000}]
```

- 多余字段直接丢弃（不落库、不报错）
- `latencyMs` 必须是 `1..60000` 的整数，否则该条丢弃
- `sourceId` 必填、非空、≤128 字符，否则该条丢弃
- `ts` 为 epoch 秒；非法或超前服务器时间 24h 以上的条目丢弃
- `province` / `carrier` 可省略（或传 `unknown`）：服务端用请求 IP 做 GeoIP 推断
- 客户端显式值优先于 GeoIP；两者都没有时落 `unknown` 桶
- `carrier` 统一归一化为 `mobile` / `telecom` / `union` / `unknown`
- 返回 `{"accepted": n, "rejected": m}`

### `GET /v1/ranking?province=<p>&carrier=<c>`

```json
{
  "region": {"province": "江苏", "carrier": "telecom"},
  "generatedAt": 1700000000,
  "items": [{"sourceId": "src-1", "medianMs": 138, "sampleCount": 17}]
}
```

聚合规则：

1. 只取该地区**最近 7 天**样本（`ts >= now - 7d`）
2. 每个 `sourceId` 取**中位数**（偶数样本取中间两数平均；整数值给 int，`.5` 给小数）
3. 样本数 `< 5` → 不进榜
4. 最新样本距今 `> 72h` → 不进榜
5. 按 `medianMs` 升序，其次样本数降序，最后 `sourceId`
6. 空榜返回 `items: []`（客户端回退纯本地实测）
7. `province` / `carrier` 可省略：服务端用请求 IP 推断；显式值优先
8. 显式传 `unknown` 等同于省略（会尝试 GeoIP，失败才落 `unknown` 桶）

### `GET /healthz`

返回纯文本 `ok`。

## 地区推断（GeoIP）

- 数据库：纯真 QQWry 免费库（GitHub `metowolf/qqwry.dat` 镜像），版本固定 `20261202`
- VPS 路径：`/var/lib/crowd-latency/qqwry.dat`（不进 git）
- 下载与校验：`deploy/install.sh` 内固定 URL + `sha256`（`238c818b...cbdb`），校验失败即中止；文件已存在且校验和一致时跳过下载
- 加载：服务启动时读入内存；文件缺失或损坏时自动退化为 `unknown`，不影响 `/healthz`
- 查询：`python -m app.geoip <ip>` 可打印原始 QQWry 结果与归一化结果
- 省份：QQWry 大陆记录形如 `中国–江苏–南京`，取第二段作为省名（`江苏`、`北京`、`香港`）；海外记录取国家名（`美国`、`澳大利亚`）。客户端显式省名请与之一致，或直接省略交给 GeoIP
- 运营商：`移动/铁通/cmcc → mobile`，`联通/网通/unicom → union`，`电信/telecom → telecom`，其余（含海外 ISP）→ `unknown`
- 真实 IP：nginx 用 `proxy_set_header X-Forwarded-For $remote_addr` **覆盖**客户端自带头，防止伪造；应用只读第一个地址，IPv4-mapped IPv6 自动转换，私网/环回地址直接放弃推断
- 隐私：IP 只在当前请求的内存中参与一次查询，不落 SQLite、不写 access log、不写应用日志

## 目录

```
app/main.py        FastAPI 路由、字段校验、GeoIP 优先级
app/geoip.py       QQWry 加载、IP 提取、省份/运营商归一化
app/store.py       SQLite schema / 写入重试 / 查询 / 清理
app/aggregate.py   中位数聚合规则（纯函数）
app/cleanup.py     30 天保留清理任务
deploy/install.sh  幂等部署脚本（含 GeoIP 下载校验）
deploy/*.service   systemd 服务（MemoryMax=200M）
deploy/*.timer     每日 03:30 清理
deploy/nginx-*.conf 反代 + XFF 覆盖 + 每 IP 60 req/min 限流
tests/             pytest（聚合规则/字段校验/GeoIP 归一化与优先级）
```

## 本地测试

```sh
cd server/crowd_latency
python3 -m venv .venv
.venv/bin/pip install -r requirements-dev.txt
.venv/bin/python -m pytest
```

## 部署

在仓库根目录执行：

```sh
ssh your-vps
# 先把仓库同步到 VPS 任意目录（例如 /root/fuguang-media），然后：
sudo bash server/crowd_latency/deploy/install.sh
```

`install.sh` 做的事（可重复执行）：

1. `apt-get update` 后只安装缺失的 `python3-venv python3-pip nginx sqlite3 curl`（`dpkg -s` 判断，已装则跳过）
2. 创建系统用户 `crowdlatency` 与数据目录 `/var/lib/crowd-latency`
3. 下载/校验 QQWry 数据库（已有且 sha256 一致则跳过）
4. 同步 `app/` 到 `/opt/crowd-latency/app`，venv 不存在才创建；`requirements.txt` 的 sha256 不变则跳过 pip
5. 安装 systemd unit / nginx 配置：若目标文件已存在且内容不同，先打印 `diff -u`，把旧文件备份为 `*.bak.<时间戳>` 再覆盖（不静默覆盖手工改动）
6. 禁用 nginx 自带 default site（`sites-available/default` 保留），启用本 vhost
7. `nginx -t`、reload；启动并 enable 服务与清理 timer；ufw 已启用时放行 `80/tcp`
8. 轮询 `/healthz` 直到返回 `ok`，打印服务 RSS

### 关键路径

| 内容 | 路径 |
| --- | --- |
| 代码 / venv | `/opt/crowd-latency/app`、`/opt/crowd-latency/venv` |
| SQLite | `/var/lib/crowd-latency/reports.db`（WAL） |
| GeoIP 库 | `/var/lib/crowd-latency/qqwry.dat` |
| systemd | `/etc/systemd/system/crowd-latency.service` |
| 清理 timer | `/etc/systemd/system/crowd-latency-cleanup.timer` |
| nginx site | `/etc/nginx/sites-available/crowd-latency.conf` |
| 限流 zone | `/etc/nginx/conf.d/crowd-latency-limit.conf` |

### 环境变量

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `CROWD_DB` | `/var/lib/crowd-latency/reports.db` | SQLite 路径 |
| `CROWD_GEOIP_DB` | `/var/lib/crowd-latency/qqwry.dat` | QQWry 数据文件 |
| `CROWD_RETENTION_DAYS` | `30` | 清理保留天数 |
| `CROWD_MAX_BATCH` | `100` | 单批上限 |

### 验证

```sh
curl https://api.example.com/healthz
curl -X POST https://api.example.com/v1/reports \
  -H 'Content-Type: application/json' \
  -d '[{"province":"guangdong","carrier":"mobile","sourceId":"s1","latencyMs":120,"ts":'"$(date +%s)"'}]'
curl 'https://api.example.com/v1/ranking?province=guangdong&carrier=mobile'
sudo -u crowdlatency /opt/crowd-latency/venv/bin/python -m app.geoip 120.196.0.1
systemctl status crowd-latency --no-pager
sqlite3 /var/lib/crowd-latency/reports.db '.schema reports'
```

## GeoIP 数据更新

1. 在 `deploy/install.sh` 修改 `QQWRY_VERSION`、`QQWRY_URL`、`QQWRY_SHA256`（sha256 取 release asset 的 digest）
2. 重跑 `install.sh`：校验和不一致会重新下载并重启服务；服务启动时重新载入
3. 更新后用 `python -m app.geoip <已知IP>` 抽查省份/运营商

## 回滚

```sh
sudo systemctl disable --now crowd-latency.service crowd-latency-cleanup.timer
sudo rm -f /etc/systemd/system/crowd-latency.service \
           /etc/systemd/system/crowd-latency-cleanup.service \
           /etc/systemd/system/crowd-latency-cleanup.timer
sudo rm -f /etc/nginx/sites-enabled/crowd-latency.conf \
           /etc/nginx/sites-available/crowd-latency.conf \
           /etc/nginx/conf.d/crowd-latency-limit.conf
sudo systemctl daemon-reload && sudo nginx -t && sudo systemctl reload nginx
sudo ufw delete allow 80/tcp        # 仅在需要收回公网 80 时
# 手工改过的配置从对应 *.bak.<时间戳> 恢复
```

数据如需彻底删除：`sudo rm -rf /var/lib/crowd-latency`（不可恢复，含 GeoIP 库）。

## 运维备注

- **隐私**：应用只在内存中使用 `X-Forwarded-For` 做一次 GeoIP 查询，不落库、不写日志；日志级别 `warning` 且 uvicorn `--no-access-log`；nginx 该 vhost `access_log off`。`sqlite3 .schema` 可核对只有 5 列。
- **GeoIP 内存**：QQWry 约 27MB，`loadindex=False` 不建额外索引，查询仍 >5 万次/秒，足够 60 req/min/IP。
- **写锁**：SQLite `busy_timeout=10000`，批量写入用 `BEGIN IMMEDIATE` + 最多 5 次重试。
- **内存**：systemd `MemoryMax=200M`；单 worker，目标 RSS <150MB。
- **限流**：`limit_req_zone ... rate=60r/m`，`burst=20 nodelay`，超出返回 `503`。做 1000 条容量压测时请直连 `127.0.0.1:8000`（绕开限流），限流另测。
- **清理**：`crowd-latency-cleanup.timer` 每日 03:30（VPS 本地时区）删除 `ts` 早于 30 天前的行。
