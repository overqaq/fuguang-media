#!/usr/bin/env python3
"""抓取层：``curl --noproxy '*' -L`` 直连、逐源记录、截断/缩水护栏、失败回落。

口径（任务书约束 8 / R1）：

* **一律** ``curl --noproxy '*'``（雷556：本机 fake-ip 代理会把国内源带进隧道，
  换到 VPS 上这条同样是硬要求）；
* ``-L`` 跟随 302（-L 口径统一，GSLB 源 strict 会被误判死）；
* GitHub 系走 ``raw.githubusercontent.com`` / ``ghfast`` 之外的公开 raw（雷554：
  匿名 API 60/h 限流，本脚本不碰 API）；
* 响应恰好落在 **~6KB** 窗口视为静默截断（雷589），判失败；
* 比上一次成功快照 **缩水到 60% 以下** 也判失败（防半截页面覆盖好数据）。

每个源按 ``主 url -> 回落 url -> 上次快照`` 的顺序取数；三者都拿不到才算
该源失败。**失败不抛异常、不中断其它源**，由 pipeline 汇总成退出码。
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import tempfile
import time
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Dict, List, Optional, Sequence

from . import parse as parse_mod

USER_AGENT = "FuguangSourceIntake/1.0 (+https://github.com/fuguang)"
#: 雷589：页面返回恰好 ~6KB 就是静默截断。
TRUNCATION_WINDOW = (5600, 6400)
#: 雷：新快照不得低于上次成功字节数的 60%。
SHRINK_RATIO = 0.60

STATUS_LINE_RE = re.compile(r"^HTTP/\S+\s+(\d{3})")


def utcnow_iso() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


@dataclass
class Attempt:
    url: str
    http_code: int = 0
    nbytes: int = 0
    error: str = ""
    ok: bool = False
    curl_cmd: str = ""

    def as_dict(self) -> Dict[str, object]:
        return {
            "url": self.url,
            "http_code": self.http_code,
            "bytes": self.nbytes,
            "ok": self.ok,
            "error": self.error,
            "curl_cmd": self.curl_cmd,
        }


@dataclass
class FetchOutcome:
    source_id: str
    role: str
    primary_url: str = ""
    used_url: str = ""
    http_code: int = 0
    nbytes: int = 0
    sha256: str = ""
    last_modified: str = ""
    etag: str = ""
    content_type: str = ""
    fetched_at: str = ""
    text: str = ""
    ok: bool = False
    degraded: bool = False  # 主 url 失败、回落 url 成功
    stale: bool = False  # 网络全失败，用了上次快照
    truncated: bool = False
    replay: bool = False
    error: str = ""
    curl_cmd: str = ""
    attempts: List[Attempt] = field(default_factory=list)

    @property
    def status(self) -> str:
        if self.stale:
            return "stale"
        if not self.ok:
            return "failed"
        if self.degraded:
            return "degraded"
        return "ok"


class SourceSpec:
    """一个抓取源的静态配置（来自 config/sources.json）。"""

    __slots__ = (
        "source_id", "name", "role", "urls", "fmt", "min_bytes",
        "stale_warn_days", "enabled", "notes",
    )

    def __init__(
        self,
        source_id: str,
        name: str,
        role: str,
        urls: Sequence[str],
        fmt: str = "",
        min_bytes: int = 2000,
        stale_warn_days: int = 0,
        enabled: bool = True,
        notes: Sequence[str] = (),
    ) -> None:
        self.source_id = source_id
        self.name = name
        self.role = role
        self.urls = [u for u in urls if u]
        self.fmt = fmt
        self.min_bytes = int(min_bytes)
        self.stale_warn_days = int(stale_warn_days)
        self.enabled = bool(enabled)
        self.notes = list(notes)

    @property
    def primary_url(self) -> str:
        return self.urls[0] if self.urls else ""


def _curl_once(
    url: str,
    body_path: str,
    header_path: str,
    timeout: int,
) -> "tuple[int, str, str, str]":
    """跑一次 curl；返回 (returncode, stdout, stderr, 命令行)。"""
    cmd = [
        "curl", "-sS", "--noproxy", "*", "-L",
        "-m", str(timeout),
        "-A", USER_AGENT,
        "-D", header_path,
        "-o", body_path,
        "-w", "%{http_code}\t%{size_download}\t%{content_type}\t%{url_effective}",
        url,
    ]
    env = {
        k: v
        for k, v in os.environ.items()
        if k.lower() not in ("http_proxy", "https_proxy", "all_proxy", "no_proxy")
    }
    try:
        proc = subprocess.run(
            cmd, capture_output=True, text=True, env=env, timeout=timeout + 15
        )
    except subprocess.TimeoutExpired:
        return 124, "", "curl timeout", " ".join(cmd)
    except OSError as exc:  # curl 不存在等环境问题
        return 127, "", f"curl not runnable: {exc}", " ".join(cmd)
    return proc.returncode, proc.stdout, proc.stderr, " ".join(cmd)


def _parse_headers(path: str) -> Dict[str, str]:
    """取最后一组 HTTP 响应的头（curl -D 会把每一跳都写进来）。"""
    try:
        raw = Path(path).read_text(encoding="latin-1", errors="replace")
    except OSError:
        return {}
    blocks: List[List[str]] = [[]]
    for line in raw.splitlines():
        if STATUS_LINE_RE.match(line.strip()):
            blocks.append([line.strip()])
        elif blocks[-1] is not None:
            blocks[-1].append(line)
    merged: Dict[str, str] = {}
    for block in blocks:
        for line in block[1:]:
            if ":" not in line:
                continue
            key, value = line.split(":", 1)
            merged[key.strip().lower()] = value.strip()
    return merged


def _declared_length(headers: Dict[str, str]) -> int:
    """从响应头里取 Content-Length（chunked / 拿不到时返回 0）。"""
    if (headers.get("transfer-encoding") or "").lower() == "chunked":
        return 0
    raw = (headers.get("content-length") or "").strip()
    try:
        return int(raw)
    except ValueError:
        return 0


class Fetcher:
    """带缓存回落的抓取器（可注入 runner，便于离线单测）。"""

    def __init__(
        self,
        cache_dir: Path,
        timeout: int = 25,
        runner=_curl_once,
        clock=utcnow_iso,
        replay_dir: Optional[Path] = None,
        retries: int = 1,
        retry_sleep: float = 2.0,
    ) -> None:
        self.cache_dir = Path(cache_dir)
        self.timeout = int(timeout)
        self._runner = runner
        self._clock = clock
        self.replay_dir = Path(replay_dir) if replay_dir else None
        self.retries = max(0, int(retries))
        self.retry_sleep = float(retry_sleep)

    # ------------------------------------------------------------ 缓存

    def _last_body(self, source_id: str):
        for ext in ("m3u", "txt"):
            path = self.cache_dir / "last" / f"{source_id}.{ext}"
            if path.is_file():
                return path
        return None

    def _last_meta(self, source_id: str) -> Dict[str, object]:
        path = self.cache_dir / "last" / f"{source_id}.meta.json"
        if not path.is_file():
            return {}
        try:
            return json.loads(path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return {}

    def _remember(
        self,
        source_id: str,
        data: bytes,
        meta: Dict[str, object],
        ext: str,
    ) -> None:
        last_dir = self.cache_dir / "last"
        snap_dir = self.cache_dir / "snapshots"
        last_dir.mkdir(parents=True, exist_ok=True)
        snap_dir.mkdir(parents=True, exist_ok=True)
        digest = hashlib.sha256(data).hexdigest()
        body = last_dir / f"{source_id}.{ext}"
        _atomic_write_bytes(body, data)
        _atomic_write_text(
            last_dir / f"{source_id}.meta.json",
            json.dumps(meta, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
        )
        snapshot = snap_dir / f"{source_id}-{digest[:16]}.{ext}"
        _atomic_write_bytes(snapshot, data)
        keep = sorted(
            snap_dir.glob(f"{source_id}-*.{ext}"),
            key=lambda item: item.stat().st_mtime,
            reverse=True,
        )
        for stale in keep[12:]:
            try:
                stale.unlink()
            except OSError:
                pass

    # ------------------------------------------------------------ 抓取

    def fetch(self, spec: SourceSpec) -> FetchOutcome:
        outcome = FetchOutcome(
            source_id=spec.source_id,
            role=spec.role,
            primary_url=spec.primary_url,
            fetched_at=self._clock(),
        )
        if self.replay_dir is not None:
            replayed = self._replay(spec)
            if replayed is not None:
                return replayed
        meta = self._last_meta(spec.source_id)
        last_size = int(meta.get("bytes") or 0)
        ext = "txt" if (spec.fmt in ("tvbox", "txt")) else "m3u"

        workdir = Path(tempfile.mkdtemp(prefix=f"intake-{spec.source_id}-"))
        try:
            for idx, url in enumerate(spec.urls):
                for attempt_no in range(self.retries + 1):
                    attempt = self._attempt(url, spec, workdir, last_size)
                    outcome.attempts.append(attempt)
                    if attempt.ok or not _is_transient(attempt) or attempt_no >= self.retries:
                        break
                    time.sleep(self.retry_sleep)
                if not attempt.ok:
                    continue
                body_path = workdir / "body"
                data = body_path.read_bytes()
                headers = _parse_headers(str(workdir / "headers"))
                outcome.ok = True
                outcome.used_url = url
                outcome.http_code = attempt.http_code
                outcome.nbytes = len(data)
                outcome.sha256 = sha256_bytes(data)
                outcome.last_modified = headers.get("last-modified", "")
                outcome.etag = headers.get("etag", "")
                outcome.content_type = headers.get("content-type", "")
                outcome.text = data.decode("utf-8", errors="replace")
                outcome.curl_cmd = attempt.curl_cmd
                outcome.degraded = idx > 0
                if outcome.degraded:
                    failures = "; ".join(
                        f"{a.url} -> {a.error}" for a in outcome.attempts[:-1] if a.error
                    )
                    outcome.error = f"主地址失败（{failures}），已回落备用地址"
                self._remember(
                    spec.source_id,
                    data,
                    {
                        "source_id": spec.source_id,
                        "url": url,
                        "http_code": attempt.http_code,
                        "bytes": len(data),
                        "sha256": outcome.sha256,
                        "last_modified": outcome.last_modified,
                        "etag": outcome.etag,
                        "fetched_at": outcome.fetched_at,
                    },
                    ext,
                )
                return outcome
        finally:
            _rmtree(workdir)

        # ---- 网络全失败：回落上次快照 ----
        cached = self._last_body(spec.source_id)
        if cached is not None:
            data = cached.read_bytes()
            outcome.ok = True
            outcome.stale = True
            outcome.used_url = str(cached)
            outcome.nbytes = len(data)
            outcome.sha256 = sha256_bytes(data)
            outcome.last_modified = str(meta.get("last_modified") or "")
            outcome.content_type = "cache/" + cached.suffix.lstrip(".")
            outcome.text = data.decode("utf-8", errors="replace")
            attempted = "; ".join(a.error for a in outcome.attempts if a.error)
            outcome.error = (
                f"网络失败，使用上次快照（{attempted}）" if attempted else "离线模式，使用上次快照"
            )
            return outcome

        outcome.ok = False
        outcome.error = "; ".join(a.error for a in outcome.attempts if a.error) or "all urls failed"
        return outcome

    def _replay(self, spec: SourceSpec) -> Optional[FetchOutcome]:
        """重放模式：直接吃本地冻结的输入快照（同一批输入两次跑的可复现路径）。

        文件命名 ``<source_id>.m3u`` / ``<source_id>.txt``；找不到就退回正常抓取。
        """
        assert self.replay_dir is not None
        for ext in ("m3u", "txt"):
            path = self.replay_dir / f"{spec.source_id}.{ext}"
            if not path.is_file():
                continue
            data = path.read_bytes()
            return FetchOutcome(
                source_id=spec.source_id,
                role=spec.role,
                primary_url=spec.primary_url,
                used_url=str(path),
                http_code=200,
                nbytes=len(data),
                sha256=sha256_bytes(data),
                content_type="replay/" + ext,
                fetched_at=self._clock(),
                text=data.decode("utf-8", errors="replace"),
                ok=True,
                replay=True,
                curl_cmd="",
            )
        return None

    def _attempt(
        self, url: str, spec: SourceSpec, workdir: Path, last_size: int
    ) -> Attempt:
        body_path = workdir / "body"
        header_path = workdir / "headers"
        for path in (body_path, header_path):
            if path.exists():
                path.unlink()
        rc, stdout, stderr, cmd = self._runner(url, str(body_path), str(header_path), self.timeout)
        attempt = Attempt(url=url)
        attempt.curl_cmd = cmd
        parts = (stdout or "").strip().split("\t")
        if len(parts) >= 2 and parts[0].isdigit():
            attempt.http_code = int(parts[0])
        if rc != 0:
            attempt.error = f"curl rc={rc} {stderr.strip()[:200]}".strip()
            return attempt
        if attempt.http_code != 200:
            attempt.error = f"http {attempt.http_code}"
            return attempt
        try:
            data = body_path.read_bytes()
        except OSError as exc:
            attempt.error = f"body unreadable: {exc}"
            return attempt
        attempt.nbytes = len(data)
        if not data:
            attempt.error = "empty body"
            return attempt
        if len(data) < spec.min_bytes:
            attempt.error = f"body {len(data)}B < min_bytes {spec.min_bytes}"
            return attempt
        lo, hi = TRUNCATION_WINDOW
        if lo <= len(data) <= hi:
            # 雷589：curl 有时 HTTP 200 只回 ~6KB 就完事（代理截断），清单少一大截还不报错。
            # 但 iptv-org 台湾这种小清单（5.8KB）本来就在窗口里，属于误杀：
            # Content-Length 与实收字节一致 = 传输完整，不判截断（拿不到 Content-Length 时保留原护栏）。
            declared = _declared_length(_parse_headers(str(header_path)))
            if declared != len(data):
                attempt.error = (
                    "silent truncation suspected: body %dB in ~6KB window, "
                    "Content-Length=%s (雷589)" % (len(data), declared if declared else "unknown")
                )
                return attempt
        if last_size and len(data) < last_size * SHRINK_RATIO:
            attempt.error = (
                f"body shrink {len(data)}B < {SHRINK_RATIO:.0%} of last {last_size}B"
            )
            return attempt
        if parse_mod.count_entries(data.decode("utf-8", errors="replace")) < 1:
            attempt.error = "no playlist entries parsed"
            return attempt
        attempt.ok = True
        return attempt


#: 可重试的瞬时故障：连不上 / 超时 / TLS 抖动 / 空回包 / 服务端 5xx / 限流。
_TRANSIENT_CURL_RC = ("curl rc=7", "curl rc=28", "curl rc=35", "curl rc=52", "curl rc=56")


def _is_transient(attempt: Attempt) -> bool:
    if attempt.http_code in (429, 500, 502, 503, 504):
        return True
    return any(token in (attempt.error or "") for token in _TRANSIENT_CURL_RC)


# ---------------------------------------------------------------- 小工具


def _atomic_write_bytes(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=path.name + ".", dir=str(path.parent))
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(tmp, path)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)


def _atomic_write_text(path: Path, text: str) -> None:
    _atomic_write_bytes(path, text.encode("utf-8"))


def _rmtree(path: Path) -> None:
    if not path.exists():
        return
    for child in sorted(path.rglob("*"), reverse=True):
        try:
            child.unlink()
        except OSError:
            pass
    try:
        path.rmdir()
    except OSError:
        pass


__all__ = [
    "Attempt",
    "Fetcher",
    "FetchOutcome",
    "SHRINK_RATIO",
    "SourceSpec",
    "TRUNCATION_WINDOW",
    "sha256_bytes",
    "utcnow_iso",
]
