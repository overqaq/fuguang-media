/**
 * 浮光专属 GitHub Releases 免费加速 Worker（Cloudflare Workers）
 *
 * 特点：
 *   - 每天 10 万次免费请求，完全不消耗你的 VPS 流量
 *   - 白名单严格锁定为你的仓库 overqaq/fuguang-media 的 Releases 下载路径，防止外人盗刷
 *   - 绑定你的自有域名（如 https://dl.example.com）后，填入 update.json 的 mirrors 第一位即可
 *
 * 部署步骤：
 *   1. 登录 Cloudflare Dashboard -> Workers & Pages -> Create Worker
 *   2. 粘贴本文件内容并部署
 *   3. 在 Worker 的 Triggers -> Custom Domains 添加自定义域名，例如 dl.example.com
 *   4. 在 update.json 的 mirrors 数组中加入 "https://dl.example.com/"
 */

const ALLOWED_REPO = "overqaq/fuguang-media";
const ALLOWED_PREFIXES = [
  `https://github.com/${ALLOWED_REPO}/releases/download/`,
  `https://api.github.com/repos/${ALLOWED_REPO}/releases/latest`,
];

export default {
  async fetch(request) {
    const reqUrl = new URL(request.url);
    const target = reqUrl.pathname.replace(/^\/+/, "") + reqUrl.search;

    if (!target || !ALLOWED_PREFIXES.some((prefix) => target.startsWith(prefix))) {
      return new Response("Forbidden: only Fuguang release assets are allowed.", { status: 403 });
    }

    const upstream = await fetch(target, {
      method: request.method,
      headers: {
        "User-Agent": "Fuguang-Mirror-Worker/1.0",
        Accept: request.headers.get("Accept") || "*/*",
      },
      redirect: "follow",
    });

    const headers = new Headers(upstream.headers);
    headers.set("Cache-Control", "public, max-age=3600");
    return new Response(upstream.body, {
      status: upstream.status,
      statusText: upstream.statusText,
      headers,
    });
  },
};
