#!/usr/bin/env python3
"""
浮光建议通道轻量服务端（Python 3 标准库，零外部依赖）
支持「一人一密」私密一对一回复：每个设备自动持有随机 clientToken，仅能查询自己的反馈与开发者私密回复。

提供接口：
  POST /v1/feedback          App（手机/平板/电视）提交 JSON 建议
  GET  /v1/feedback/mine     仅凭 X-Feedback-Token 查询该设备自己的建议与开发者私密回复
  GET  /v1/feedback/form     电视端二维码扫码后打开的手机网页建议表单（带 ?t=token 可同步看私密回复）
  POST /v1/feedback/form     网页表单提交
  GET  /admin/feedback       带密码的网页管理后台（查看、筛选、一对一私密回复、标记已处理、导出 JSON）
  POST /admin/feedback/reply 后台给某条建议发送/修改私密回复
  GET  /healthz              健康检查

环境变量（可选）：
  FEEDBACK_HOST        监听地址，默认 127.0.0.1（配 Nginx 反代；直连可设为 0.0.0.0）
  FEEDBACK_PORT        监听端口，默认 18080
  FEEDBACK_DB          SQLite 路径，默认 ./feedback.db
  FEEDBACK_ADMIN_PASS  后台查看密码，默认 fuguang-admin（上线务必修改！）
  FEEDBACK_REPORT_KEY  可选共享密钥，若设置则校验 X-Report-Key 请求头
"""

from __future__ import annotations

import base64
import html
import json
import os
import sqlite3
import time
import urllib.parse
import uuid
from collections import defaultdict
from datetime import datetime
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOST = os.environ.get("FEEDBACK_HOST", "127.0.0.1")
PORT = int(os.environ.get("FEEDBACK_PORT", "18080"))
DB_PATH = os.environ.get("FEEDBACK_DB", os.path.join(os.path.dirname(os.path.abspath(__file__)), "feedback.db"))
ADMIN_PASS = os.environ.get("FEEDBACK_ADMIN_PASS", "fuguang-admin")
REPORT_KEY = os.environ.get("FEEDBACK_REPORT_KEY", "").strip()

CATEGORY_LABELS = {
    "suggestion": "功能建议",
    "playback": "播放卡顿",
    "missing_content": "片源缺失",
    "ui_bug": "界面/操作问题",
    "other": "其他意见",
}

_IP_HITS: dict[str, list[float]] = defaultdict(list)
RATE_WINDOW_SEC = 300.0
RATE_MAX_HITS = 10


def init_db() -> None:
    conn = sqlite3.connect(DB_PATH)
    try:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS feedback (
                id TEXT PRIMARY KEY,
                created_at TEXT NOT NULL,
                category TEXT NOT NULL,
                category_label TEXT NOT NULL,
                content TEXT NOT NULL,
                contact TEXT NOT NULL DEFAULT '',
                app_version TEXT NOT NULL DEFAULT '',
                version_code INTEGER NOT NULL DEFAULT 0,
                platform TEXT NOT NULL DEFAULT '',
                device_model TEXT NOT NULL DEFAULT '',
                android_sdk INTEGER NOT NULL DEFAULT 0,
                client_ip TEXT NOT NULL DEFAULT '',
                client_token TEXT NOT NULL DEFAULT '',
                reply_text TEXT NOT NULL DEFAULT '',
                replied_at TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'open'
            )
            """
        )
        # Safe migration for existing databases created before private-reply columns existed.
        existing_cols = {row[1] for row in conn.execute("PRAGMA table_info(feedback)").fetchall()}
        for col, ddl in (
            ("client_token", "TEXT NOT NULL DEFAULT ''"),
            ("reply_text", "TEXT NOT NULL DEFAULT ''"),
            ("replied_at", "TEXT NOT NULL DEFAULT ''"),
        ):
            if col not in existing_cols:
                conn.execute(f"ALTER TABLE feedback ADD COLUMN {col} {ddl}")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_feedback_token ON feedback(client_token, created_at DESC)")
        conn.commit()
    finally:
        conn.close()


def insert_feedback(record: dict) -> str:
    fid = uuid.uuid4().hex[:10]
    created_at = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    conn = sqlite3.connect(DB_PATH)
    try:
        conn.execute(
            """
            INSERT INTO feedback (
                id, created_at, category, category_label, content, contact,
                app_version, version_code, platform, device_model, android_sdk,
                client_ip, client_token, reply_text, replied_at, status
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '', '', 'open')
            """,
            (
                fid,
                created_at,
                record["category"],
                record["categoryLabel"],
                record["content"],
                record["contact"],
                record["appVersion"],
                int(record["versionCode"]),
                record["platform"],
                record["deviceModel"],
                int(record["androidSdk"]),
                record["clientIp"],
                record.get("clientToken", ""),
            ),
        )
        conn.commit()
    finally:
        conn.close()
    return fid


def list_feedback(status_filter: str = "", category_filter: str = "", limit: int = 200) -> list[dict]:
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    try:
        clauses = []
        params: list = []
        if status_filter in ("open", "done"):
            clauses.append("status = ?")
            params.append(status_filter)
        if category_filter in CATEGORY_LABELS:
            clauses.append("category = ?")
            params.append(category_filter)
        where = ("WHERE " + " AND ".join(clauses)) if clauses else ""
        params.append(limit)
        rows = conn.execute(
            f"SELECT * FROM feedback {where} ORDER BY created_at DESC LIMIT ?",
            params,
        ).fetchall()
        return [dict(r) for r in rows]
    finally:
        conn.close()


def list_feedback_by_token(token: str, limit: int = 50) -> list[dict]:
    clean = token.strip()
    if len(clean) < 16:
        return []
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    try:
        rows = conn.execute(
            """
            SELECT id, created_at, category, category_label, content, reply_text, replied_at, status
            FROM feedback
            WHERE client_token = ?
            ORDER BY created_at DESC
            LIMIT ?
            """,
            (clean, limit),
        ).fetchall()
        return [
            {
                "id": r["id"],
                "createdAt": r["created_at"],
                "category": r["category"],
                "categoryLabel": r["category_label"],
                "content": r["content"],
                "replyText": r["reply_text"],
                "repliedAt": r["replied_at"],
                "status": r["status"],
            }
            for r in rows
        ]
    finally:
        conn.close()


def save_reply(fid: str, reply_text: str) -> None:
    clean = reply_text.strip()[:1000]
    replied_at = datetime.now().strftime("%Y-%m-%d %H:%M:%S") if clean else ""
    conn = sqlite3.connect(DB_PATH)
    try:
        if clean:
            conn.execute(
                "UPDATE feedback SET reply_text = ?, replied_at = ?, status = 'done' WHERE id = ?",
                (clean, replied_at, fid),
            )
        else:
            conn.execute(
                "UPDATE feedback SET reply_text = '', replied_at = '' WHERE id = ?",
                (fid,),
            )
        conn.commit()
    finally:
        conn.close()


def update_status(fid: str, status: str) -> None:
    if status not in ("open", "done"):
        return
    conn = sqlite3.connect(DB_PATH)
    try:
        conn.execute("UPDATE feedback SET status = ? WHERE id = ?", (status, fid))
        conn.commit()
    finally:
        conn.close()


def allow_ip(ip: str) -> bool:
    now = time.time()
    recent = [t for t in _IP_HITS[ip] if now - t < RATE_WINDOW_SEC]
    _IP_HITS[ip] = recent
    if len(recent) >= RATE_MAX_HITS:
        return False
    recent.append(now)
    return True


def render_mobile_form(platform: str, version: str, token: str = "", message: str = "", is_error: bool = False) -> str:
    options = "\n".join(
        f'<option value="{html.escape(k)}">{html.escape(v)}</option>'
        for k, v in CATEGORY_LABELS.items()
    )
    banner = ""
    if message:
        bg = "#3b1e1e" if is_error else "#1d3326"
        fg = "#f4b4b4" if is_error else "#9fe0b6"
        banner = f'<div style="background:{bg};color:{fg};padding:12px 14px;border-radius:12px;margin-bottom:16px;">{html.escape(message)}</div>'

    mine_html = ""
    if len(token.strip()) >= 16:
        mine = list_feedback_by_token(token)
        if mine:
            items_html = []
            for item in mine:
                reply_block = ""
                if item["replyText"]:
                    reply_block = (
                        f'<div style="margin-top:10px;padding:10px 12px;border-radius:10px;background:#2a1d15;border:1px solid #e6b08c;">'
                        f'<div style="font-size:12px;color:#e6b08c;margin-bottom:4px;">开发者私密回复 · {html.escape(item["repliedAt"])}</div>'
                        f'<div style="font-size:14px;color:#f6ebe2;white-space:pre-wrap;">{html.escape(item["replyText"])}</div>'
                        f'</div>'
                    )
                else:
                    reply_block = '<div style="margin-top:8px;font-size:12px;color:#8f9cad;">等待开发者查看回复…</div>'
                items_html.append(
                    f'<div style="background:#151922;border:1px solid #252e3d;border-radius:12px;padding:12px;margin-bottom:10px;">'
                    f'<div style="font-size:12px;color:#98a4b3;margin-bottom:6px;">[{html.escape(item["categoryLabel"])}] · {html.escape(item["createdAt"])}</div>'
                    f'<div style="font-size:14px;color:#f1f4f8;white-space:pre-wrap;">{html.escape(item["content"])}</div>'
                    f'{reply_block}</div>'
                )
            mine_html = '<h2 style="font-size:17px;margin:28px 0 12px;">我的反馈与私密回复（仅你可见）</h2>' + "".join(items_html)

    return f"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>浮光 · 建议与反馈</title>
<style>
  body {{ margin:0; background:#0b0d12; color:#f1f4f8; font-family:-apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif; }}
  .wrap {{ max-width:520px; margin:0 auto; padding:24px 18px 40px; }}
  h1 {{ font-size:22px; margin:0 0 6px; }}
  .sub {{ color:#98a4b3; font-size:13px; margin-bottom:20px; }}
  label {{ display:block; font-size:14px; color:#d6dee7; margin:14px 0 6px; }}
  select, textarea, input {{ width:100%; box-sizing:border-box; background:#151922; color:#f1f4f8; border:1px solid #2b3444; border-radius:12px; padding:12px; font-size:15px; }}
  textarea {{ min-height:130px; resize:vertical; }}
  button {{ width:100%; margin-top:20px; padding:13px; border:0; border-radius:999px; background:#e6b08c; color:#2b160c; font-size:16px; font-weight:600; }}
</style>
</head>
<body>
<div class="wrap">
  <h1>浮光 · 建议与反馈</h1>
  <div class="sub">你的建议仅发送给开发者本人，回复也只会私密推送给你。</div>
  {banner}
  <form method="post" action="/v1/feedback/form">
    <input type="hidden" name="platform" value="{html.escape(platform)}">
    <input type="hidden" name="version" value="{html.escape(version)}">
    <input type="hidden" name="t" value="{html.escape(token)}">
    <label>反馈类型</label>
    <select name="category">{options}</select>
    <label>建议或问题描述</label>
    <textarea name="content" maxlength="800" required placeholder="请写下你的建议、遇到的问题，或想看的内容…"></textarea>
    <label>联系方式（选填）</label>
    <input name="contact" maxlength="120" placeholder="微信号 / 邮箱 / 称呼">
    <button type="submit">提交建议</button>
  </form>
  {mine_html}
</div>
</body>
</html>"""


def render_admin_html(rows: list[dict], status_filter: str, category_filter: str) -> str:
    open_count = sum(1 for r in rows if r["status"] == "open")
    cards = []
    for r in rows:
        is_done = r["status"] == "done"
        has_reply = bool(r.get("reply_text"))
        badge = '<span class="badge done">已处理</span>' if is_done else '<span class="badge open">未处理</span>'
        reply_badge = '<span class="badge replied">已私密回复</span>' if has_reply else ""
        can_private = len((r.get("client_token") or "").strip()) >= 16
        token_tag = f'设备ID:{r["client_token"][:8]}' if can_private else '网页匿名'
        next_status = "open" if is_done else "done"
        btn_label = "标为未处理" if is_done else "标为已处理"
        meta = " · ".join(
            p for p in [
                r["created_at"],
                r["platform"] or "unknown",
                f'v{r["app_version"]}' if r["app_version"] else "",
                r["device_model"],
                token_tag,
                f'联系：{r["contact"]}' if r["contact"] else "",
            ] if p
        )
        replied_info = f'<div class="meta" style="margin-bottom:6px;color:#e6b08c;">上次回复：{html.escape(r["replied_at"])}（仅该用户设备可见）</div>' if has_reply else ""
        reply_form = f"""
          <form method="post" action="/admin/feedback/reply" class="reply-box">
            <input type="hidden" name="id" value="{html.escape(r['id'])}">
            {replied_info}
            <textarea name="reply_text" rows="2" maxlength="1000" placeholder="输入私密回复内容（仅这条建议的发送者能在 App 里看到）…">{html.escape(r.get('reply_text', ''))}</textarea>
            <div style="display:flex;justify-content:flex-end;margin-top:8px;">
              <button class="reply-btn" type="submit">{'更新私密回复' if has_reply else '发送私密回复'}</button>
            </div>
          </form>
        """
        cards.append(
            f"""<div class="card {'muted' if is_done and not has_reply else ''}">
              <div class="row">
                <strong>[{html.escape(r['category_label'])}]</strong> {badge} {reply_badge}
                <span class="meta">{html.escape(meta)}</span>
                <form method="post" action="/admin/feedback/status" style="margin-left:auto;">
                  <input type="hidden" name="id" value="{html.escape(r['id'])}">
                  <input type="hidden" name="status" value="{next_status}">
                  <button class="mini" type="submit">{btn_label}</button>
                </form>
              </div>
              <div class="body">{html.escape(r['content'])}</div>
              {reply_form}
            </div>"""
        )
    cards_html = "\n".join(cards) if cards else '<div class="empty">暂时还没有收到用户建议。</div>'
    return f"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>浮光 · 建议管理后台</title>
<style>
  body {{ margin:0; background:#0b0d12; color:#f1f4f8; font-family:-apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif; }}
  .wrap {{ max-width:980px; margin:0 auto; padding:24px 18px 48px; }}
  .top {{ display:flex; flex-wrap:wrap; align-items:center; gap:12px; margin-bottom:20px; }}
  .top h1 {{ margin:0; font-size:22px; }}
  .tabs a {{ color:#aeb9c6; text-decoration:none; padding:6px 12px; border-radius:999px; background:#151922; font-size:13px; margin-right:6px; }}
  .tabs a.active {{ background:#3a2418; color:#e6b08c; }}
  .card {{ background:#151922; border:1px solid #252e3d; border-radius:14px; padding:16px; margin-bottom:14px; }}
  .card.muted {{ opacity:0.68; }}
  .row {{ display:flex; flex-wrap:wrap; align-items:center; gap:8px; margin-bottom:10px; }}
  .meta {{ color:#8f9cad; font-size:12px; }}
  .body {{ white-space:pre-wrap; line-height:1.6; font-size:15px; color:#eef2f7; }}
  .badge {{ font-size:12px; padding:2px 8px; border-radius:999px; }}
  .badge.open {{ background:#3a2418; color:#e6b08c; }}
  .badge.done {{ background:#1d3326; color:#8fc7a8; }}
  .badge.replied {{ background:#223044; color:#8ec5ff; }}
  .mini {{ background:#222a38; color:#f1f4f8; border:1px solid #354154; border-radius:8px; padding:5px 10px; cursor:pointer; font-size:12px; }}
  .reply-box {{ margin-top:12px; padding-top:12px; border-top:1px solid #232c3b; }}
  .reply-box textarea {{ width:100%; box-sizing:border-box; background:#0f131b; color:#f1f4f8; border:1px solid #2b3444; border-radius:10px; padding:10px 12px; font-size:14px; resize:vertical; }}
  .reply-btn {{ background:#e6b08c; color:#2b160c; border:0; border-radius:999px; padding:7px 16px; font-size:13px; font-weight:600; cursor:pointer; }}
  .empty {{ color:#8f9cad; padding:48px 0; text-align:center; }}
</style>
</head>
<body>
<div class="wrap">
  <div class="top">
    <h1>浮光 · 用户建议后台（私密一对一回复）</h1>
    <span class="meta">当前显示 {len(rows)} 条（未处理 {open_count} 条）</span>
    <div class="tabs" style="margin-left:auto;">
      <a href="/admin/feedback" class="{'active' if not status_filter else ''}">全部</a>
      <a href="/admin/feedback?status=open" class="{'active' if status_filter == 'open' else ''}">未处理</a>
      <a href="/admin/feedback?status=done" class="{'active' if status_filter == 'done' else ''}">已处理</a>
      <a href="/admin/feedback?format=json">导出 JSON</a>
    </div>
  </div>
  {cards_html}
</div>
</body>
</html>"""


class FeedbackHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt: str, *args) -> None:
        ts = datetime.now().strftime("%H:%M:%S")
        print(f"[{ts}] {self.client_address[0]} {fmt % args}", flush=True)

    def _client_ip(self) -> str:
        fwd = self.headers.get("X-Forwarded-For", "").split(",")[0].strip()
        return fwd or self.client_address[0]

    def _send(self, code: int, body: bytes, content_type: str, extra_headers: dict[str, str] | None = None) -> None:
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def _send_json(self, code: int, obj: dict) -> None:
        self._send(code, json.dumps(obj, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8")

    def _check_admin_auth(self) -> bool:
        auth = self.headers.get("Authorization", "")
        if auth.startswith("Basic "):
            try:
                decoded = base64.b64decode(auth[6:]).decode("utf-8")
                _, password = decoded.split(":", 1)
                if password == ADMIN_PASS:
                    return True
            except Exception:
                pass
        self._send(
            HTTPStatus.UNAUTHORIZED,
            b"Authentication required",
            "text/plain; charset=utf-8",
            {"WWW-Authenticate": 'Basic realm="Fuguang Feedback Admin"'},
        )
        return False

    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        qs = urllib.parse.parse_qs(parsed.query)
        if parsed.path == "/healthz":
            self._send_json(200, {"ok": True})
            return
        if parsed.path == "/v1/feedback/mine":
            if REPORT_KEY and self.headers.get("X-Report-Key", "").strip() != REPORT_KEY:
                self._send_json(403, {"error": "invalid report key"})
                return
            token = self.headers.get("X-Feedback-Token", "").strip()
            if len(token) < 16:
                self._send_json(400, {"error": "missing private token"})
                return
            items = list_feedback_by_token(token)
            self._send_json(200, {"items": items, "count": len(items)})
            return
        if parsed.path == "/v1/feedback/form":
            platform = (qs.get("p", ["web"])[0] or "web")[:24]
            version = (qs.get("v", [""])[0] or "")[:24]
            token = (qs.get("t", [""])[0] or "").strip()[:64]
            page = render_mobile_form(platform, version, token=token)
            self._send(200, page.encode("utf-8"), "text/html; charset=utf-8")
            return
        if parsed.path == "/admin/feedback":
            if not self._check_admin_auth():
                return
            status_f = qs.get("status", [""])[0]
            cat_f = qs.get("category", [""])[0]
            rows = list_feedback(status_filter=status_f, category_filter=cat_f)
            if qs.get("format", [""])[0] == "json":
                self._send_json(200, {"items": rows, "count": len(rows)})
                return
            page = render_admin_html(rows, status_f, cat_f)
            self._send(200, page.encode("utf-8"), "text/html; charset=utf-8")
            return
        self._send_json(404, {"error": "not found"})

    def do_POST(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        length = min(int(self.headers.get("Content-Length", "0") or 0), 32_768)
        raw = self.rfile.read(length)

        if parsed.path == "/admin/feedback/status":
            if not self._check_admin_auth():
                return
            form = urllib.parse.parse_qs(raw.decode("utf-8", errors="ignore"))
            fid = form.get("id", [""])[0].strip()
            status = form.get("status", [""])[0].strip()
            if fid:
                update_status(fid, status)
            self._send(303, b"", "text/plain", {"Location": "/admin/feedback"})
            return

        if parsed.path == "/admin/feedback/reply":
            if not self._check_admin_auth():
                return
            form = urllib.parse.parse_qs(raw.decode("utf-8", errors="ignore"))
            fid = form.get("id", [""])[0].strip()
            reply_text = form.get("reply_text", [""])[0]
            if fid:
                save_reply(fid, reply_text)
            self._send(303, b"", "text/plain", {"Location": "/admin/feedback"})
            return

        if parsed.path == "/v1/feedback":
            if REPORT_KEY and self.headers.get("X-Report-Key", "").strip() != REPORT_KEY:
                self._send_json(403, {"error": "invalid report key"})
                return
            ip = self._client_ip()
            if not allow_ip(ip):
                self._send_json(429, {"error": "提交过于频繁，请稍后再试"})
                return
            try:
                data = json.loads(raw.decode("utf-8"))
            except Exception:
                self._send_json(400, {"error": "JSON 格式错误"})
                return
            content = str(data.get("content", "")).strip()
            if len(content) < 2 or len(content) > 800:
                self._send_json(400, {"error": "建议内容长度需在 2-800 字之间"})
                return
            category = str(data.get("category", "other")).strip()
            if category not in CATEGORY_LABELS:
                category = "other"
            token = (
                str(data.get("clientToken", "")).strip()
                or self.headers.get("X-Feedback-Token", "").strip()
            )[:64]
            fid = insert_feedback(
                {
                    "category": category,
                    "categoryLabel": CATEGORY_LABELS[category],
                    "content": content,
                    "contact": str(data.get("contact", "")).strip()[:120],
                    "appVersion": str(data.get("appVersion", "")).strip()[:32],
                    "versionCode": int(data.get("versionCode", 0) or 0),
                    "platform": str(data.get("platform", "")).strip()[:24],
                    "deviceModel": str(data.get("deviceModel", "")).strip()[:80],
                    "androidSdk": int(data.get("androidSdk", 0) or 0),
                    "clientIp": ip,
                    "clientToken": token,
                }
            )
            self._send_json(200, {"ok": True, "id": fid})
            return

        if parsed.path == "/v1/feedback/form":
            form = urllib.parse.parse_qs(raw.decode("utf-8", errors="ignore"))
            platform = (form.get("platform", ["web"])[0] or "web")[:24]
            version = (form.get("version", [""])[0] or "")[:24]
            token = (form.get("t", [""])[0] or "").strip()[:64]
            content = form.get("content", [""])[0].strip()
            category = form.get("category", ["suggestion"])[0].strip()
            contact = form.get("contact", [""])[0].strip()[:120]
            ip = self._client_ip()
            if not allow_ip(ip):
                page = render_mobile_form(platform, version, token=token, message="提交过于频繁，请几分钟后再试。", is_error=True)
                self._send(429, page.encode("utf-8"), "text/html; charset=utf-8")
                return
            if len(content) < 2 or len(content) > 800:
                page = render_mobile_form(platform, version, token=token, message="请填写 2-800 字的建议内容。", is_error=True)
                self._send(400, page.encode("utf-8"), "text/html; charset=utf-8")
                return
            if category not in CATEGORY_LABELS:
                category = "other"
            insert_feedback(
                {
                    "category": category,
                    "categoryLabel": CATEGORY_LABELS[category],
                    "content": content,
                    "contact": contact,
                    "appVersion": version,
                    "versionCode": 0,
                    "platform": f"{platform}-qr",
                    "deviceModel": "MobileWeb",
                    "androidSdk": 0,
                    "clientIp": ip,
                    "clientToken": token,
                }
            )
            page = render_mobile_form(platform, version, token=token, message="已收到你的建议！开发者回复后会私密显示在下方及你的设备里。")
            self._send(200, page.encode("utf-8"), "text/html; charset=utf-8")
            return

        self._send_json(404, {"error": "not found"})


def main() -> None:
    init_db()
    server = ThreadingHTTPServer((HOST, PORT), FeedbackHandler)
    print(f"Fuguang Feedback Server listening on http://{HOST}:{PORT} (db={DB_PATH})", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
