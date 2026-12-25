# 浮光建议通道服务端部署指南

`feedback_server.py` 只依赖 Python 3 标准库（无需 `pip install`），自带 SQLite 存储、电视扫码手机表单页、以及带密码的网页管理后台。

## 1. 上传到你的服务器

```bash
scp server/feedback_server.py root@your-server:/opt/fuguang-feedback/feedback_server.py
```

## 2. 启动服务（建议修改默认密码）

```bash
ssh root@your-server
mkdir -p /opt/fuguang-feedback
FEEDBACK_ADMIN_PASS="你的后台密码" python3 /opt/fuguang-feedback/feedback_server.py
```

如需开机常驻，可创建 `/etc/systemd/system/fuguang-feedback.service`：

```ini
[Unit]
Description=Fuguang Feedback Server
After=network.target

[Service]
Type=simple
WorkingDirectory=/opt/fuguang-feedback
Environment=FEEDBACK_HOST=127.0.0.1
Environment=FEEDBACK_PORT=18080
Environment=FEEDBACK_ADMIN_PASS=替换成你的密码
ExecStart=/usr/bin/python3 /opt/fuguang-feedback/feedback_server.py
Restart=always

[Install]
WantedBy=multi-user.target
```

然后执行：
```bash
systemctl daemon-reload && systemctl enable --now fuguang-feedback
```

## 3. Nginx 反向代理配置

在现有 Nginx `server { ... }` 块里加入以下两段：

```nginx
location /v1/feedback {
    proxy_pass http://127.0.0.1:18080;
    proxy_set_header X-Forwarded-For $remote_addr;
}

location /admin/feedback {
    proxy_pass http://127.0.0.1:18080;
    proxy_set_header X-Forwarded-For $remote_addr;
}
```

重载 Nginx：`nginx -t && systemctl reload nginx`

## 4. 查看并一对一私密回复用户建议

浏览器打开：`https://api.example.com/admin/feedback`
- 用户名任意填（如 `admin`），密码填你设置的 `FEEDBACK_ADMIN_PASS`。
- 每条建议下方都有「私密回复」输入框：填完点「发送私密回复」，**只有提交这条建议的那一台设备**在 App 的「设置 → 建议与反馈 → 我的记录与回复」里能看到你的回复（其他人完全看不到），且手机设置页还会提示「有新回复」。
- 支持按「未处理 / 已处理」筛选、标记状态以及一键导出 JSON。
