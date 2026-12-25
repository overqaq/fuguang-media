/**
 * 洛雪脚本宿主（Node 版）—— 定向检测员的引擎。
 *
 * 契约必须跟手机端 `music/lx/LxRuntime.kt` 逐条对齐，否则「检测员说能用、
 * 用户手机上不能用」：
 *   - resp.body 是解析好的 JSON 对象（聚合接口读 resp.body.code）
 *   - lx.request 同时支持 promise 与 (err, resp, body) 回调
 *   - 音质放 info.type，同时给 info.quality
 *   - 平台内 id 放 info.musicInfo.id
 *   - 结果两条路：处理器 resolve(url) 或 send(EVENT_NAMES.musicUrl, ...)
 *
 * 用法：node harness.mjs <脚本文件> <平台> <音质> <歌名> <歌手> [歌曲id]
 * 输出一行 JSON：{ok, url, err, init, platforms, ms}
 */
import fs from 'node:fs';
import crypto from 'node:crypto';

const EVENT_NAMES = {
  inited: 'inited', log: 'log', updateAlert: 'updateAlert',
  request: 'request', musicUrl: 'musicUrl', search: 'search',
  lyric: 'lyric', pic: 'pic', musicSearch: 'musicSearch',
  showConfigView: 'showConfigView', importScript: 'importScript',
};

const out = { ok: 0, url: '', err: '', init: 0, platforms: [], ms: 0 };
const started = Date.now();
const handlers = {};
let initedPayload = null;
let resolveInited = null;
const initedGate = new Promise((r) => { resolveInited = r; });

function b64(buf) { return Buffer.from(buf).toString('base64'); }

/** 手机端用 android.util.Base64，Node 用 Buffer；编码集合必须一致。 */
function decodeBytes(text, encoding) {
  const enc = String(encoding || 'utf8').toLowerCase();
  if (enc === 'base64') return Buffer.from(text, 'base64');
  if (enc === 'hex') return Buffer.from(text, 'hex');
  if (enc === 'binary' || enc === 'latin1' || enc === 'latin-1') return Buffer.from(text, 'binary');
  if (enc === 'bytes') return Buffer.from(String(text).split(',').map((n) => Number(n) | 0));
  return Buffer.from(String(text), 'utf8');
}

function encodeBytes(value, encoding) {
  const buf = Buffer.isBuffer(value) ? value : Buffer.from(String(value), 'utf8');
  const enc = String(encoding || 'utf8').toLowerCase();
  if (enc === 'base64') return buf.toString('base64');
  if (enc === 'hex') return buf.toString('hex');
  if (enc === 'binary' || enc === 'latin1' || enc === 'latin-1') return buf.toString('binary');
  return buf.toString('utf8');
}

/** AES 模式名跟手机端 Cipher 映射一致（aes-128/192/256-cbc/ecb，key 补齐方式一致）。 */
function aesEncrypt(data, mode, key, iv) {
  const m = String(mode || 'aes-128-cbc').toLowerCase();
  const size = m.includes('256') ? 32 : m.includes('192') ? 24 : 16;
  const keyBuf = Buffer.alloc(size);
  Buffer.from(String(key || ''), 'utf8').copy(keyBuf);
  const algo = m.startsWith('aes-256') ? 'aes-256' : m.startsWith('aes-192') ? 'aes-192' : 'aes-128';
  const cipher = m.includes('ecb')
    ? crypto.createCipheriv(`${algo}-ecb`, keyBuf, null)
    : crypto.createCipheriv(`${algo}-cbc`, keyBuf, decodeBytes(String(iv || ''), 'utf8'));
  return Buffer.concat([cipher.update(String(data), 'utf8'), cipher.final()]).toString('base64');
}

function rsaEncrypt(data, key) {
  try {
    const pem = String(key).includes('BEGIN')
      ? String(key)
      : `-----BEGIN PUBLIC KEY-----\n${String(key).replace(/.{1,64}/g, '$&\n')}\n-----END PUBLIC KEY-----`;
    return crypto.publicEncrypt({ key: pem, padding: crypto.constants.RSA_PKCS1_PADDING }, Buffer.from(String(data))).toString('base64');
  } catch (e) {
    return String(data);
  }
}

async function httpFetch(url, options) {
  const opts = options || {};
  const headers = { ...(opts.headers || {}) };
  const init = { method: String(opts.method || 'GET').toUpperCase(), headers, redirect: 'follow' };
  if (opts.body !== undefined && init.method !== 'GET') {
    init.body = typeof opts.body === 'string' ? opts.body : JSON.stringify(opts.body);
  }
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), Number(opts.timeout || 15000));
  init.signal = controller.signal;
  try {
    const resp = await fetch(url, init);
    const text = await resp.text();
    const hdrs = {};
    resp.headers.forEach((v, k) => { hdrs[k] = v; });
    return { status: resp.status, body: text, headers: hdrs };
  } catch (e) {
    return { status: 0, body: '', headers: {}, error: e.name + ':' + e.message };
  } finally {
    clearTimeout(timer);
  }
}

/** 手机端同款：String 包装 + 解析好的 body + statusCode，三种写法都吃得住。 */
function makeResponse(parsed) {
  const raw = parsed.body;
  const resp = new String(raw);
  resp.rawBody = raw;
  resp.statusCode = parsed.status;
  resp.status = parsed.status;
  resp.statusMessage = '';
  resp.headers = parsed.headers || {};
  resp.body = raw;
  const ct = String(resp.headers['content-type'] || '');
  if (typeof raw === 'string' && raw.length && (ct.includes('json') || raw.startsWith('{') || raw.startsWith('['))) {
    try { resp.body = JSON.parse(raw); } catch (e) { /* 保持原文 */ }
  }
  return resp;
}

async function request(url, options, cb) {
  const parsed = await httpFetch(url, options);
  const err = parsed.error ? new Error(parsed.error) : (parsed.status >= 400 ? new Error('HTTP ' + parsed.status) : null);
  const resp = makeResponse(parsed);
  if (typeof cb === 'function') { try { cb(err, resp, parsed.body); } catch (e) {} return undefined; }
  if (err) throw err;
  return resp;
}

globalThis.lx = {
  EVENT_NAMES,
  env: { arch: 'x64', os: 'linux', appName: 'fanqie-probe', appVersion: '0.4.3', lxVersion: '0.25.0', lxAppVersion: '0.25.0', lang: 'zh-CN' },
  version: '0.25.0',
  currentScriptInfo: { name: '', version: '', rawScript: '', importId: 'probe', fileName: '' },
  on: (name, fn) => { (handlers[name] = handlers[name] || []).push(fn); },
  send: (name, payload) => {
    if (name === EVENT_NAMES.inited) {
      initedPayload = payload;
      resolveInited(payload);
    }
  },
  request,
  utils: {
    crypto: {
      md5: (s) => crypto.createHash('md5').update(String(s)).digest('hex'),
      aesEncrypt,
      randomBytes: (n) => crypto.randomBytes(Number(n) || 16),
      rsaEncrypt,
    },
    buffer: {
      from: (s, enc) => decodeBytes(String(s), enc),
      bufToString: (buf, enc) => encodeBytes(buf, enc),
    },
  },
  log: () => {},
  fs: { readFile: () => '', writeFile: () => {}, exists: () => false, mkdirSync: () => {} },
  http: request,
};

const [scriptPath, platform, quality, title, artist, songId] = process.argv.slice(2);
const raw = fs.readFileSync(scriptPath, 'utf8');
globalThis.lx.currentScriptInfo = {
  name: scriptPath, version: '', description: '', homepage: '',
  rawScript: raw, importId: 'probe', fileName: scriptPath, tokens: {},
};

try {
  // 脚本是 IIFE，用 Function 包一层模拟洛雪的加载方式。
  new Function(raw)();
} catch (e) {
  out.err = '装载失败: ' + (e && e.message ? e.message : String(e));
  console.log(JSON.stringify(out));
  process.exit(0);
}

const initTimer = setTimeout(() => resolveInited(null), 15000);
const inited = await initedGate;
clearTimeout(initTimer);
if (!inited || inited.status === false) {
  // 有的脚本（溯音）send(inited) 不带 status，洛雪也认。手机端就是“收到 inited 就算”，
  // 检测员必须同口径，不然会出现“检测员判死、用户手机上能用”。只拒显式 status:false。
  out.err = inited ? 'send(inited) 显式 status:false' : '没有 send(inited)';
  console.log(JSON.stringify(out));
  process.exit(0);
}
out.init = 1;
out.platforms = Object.keys(inited.sources || {});

const list = handlers[EVENT_NAMES.request] || [];
if (!list.length) {
  out.err = '没有 request 处理器';
  console.log(JSON.stringify(out));
  process.exit(0);
}

const info = {
  type: quality,
  quality,
  source: platform,
  musicInfo: { name: title, singer: artist, albumName: '', source: platform, id: songId || '', mid: '' },
};

try {
  const results = await Promise.race([
    Promise.allSettled(list.map((fn) => fn({ action: 'musicUrl', source: platform, type: 'musicUrl', info }))),
    new Promise((_, rej) => setTimeout(() => rej(new Error('取址超时 25s')), 25000)),
  ]);
  for (const r of results) {
    if (r.status !== 'fulfilled') continue;
    const v = r.value;
    const url = typeof v === 'string' ? v : (v && v.url) || '';
    if (url.startsWith('http')) { out.ok = 1; out.url = url; break; }
  }
  if (!out.ok) {
    const first = results.find((r) => r.status === 'rejected');
    out.err = out.err || (first ? String(first.reason && first.reason.message ? first.reason.message : first.reason) : '没给出直链');
  }
} catch (e) {
  out.err = String(e && e.message ? e.message : e);
}
out.ms = Date.now() - started;
console.log(JSON.stringify(out));
process.exit(0);
