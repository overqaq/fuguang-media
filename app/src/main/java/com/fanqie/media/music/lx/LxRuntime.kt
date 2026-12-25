package com.fanqie.media.music.lx
import android.util.Log
import com.fanqie.media.core.SharedHttpClient
import com.whl.quickjs.android.QuickJSLoader
import com.whl.quickjs.wrapper.JSCallFunction
import com.whl.quickjs.wrapper.QuickJSContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.*
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okhttp3.*
import org.json.JSONObject
import android.util.Base64
class LxRuntime(private val script: LxScript) {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LxRuntime-${script.id}").apply { isDaemon = true }
    }
    private var context: QuickJSContext? = null
    private var inited = false
    private var lastSendName: String? = null
    private var lastMusicUrlPayload: String? = null
    private var declaredSources: List<String> = emptyList()
    private val client = SharedHttpClient.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS)
        .build()
    fun init(): Result<LxRuntime> = call {
        runCatching {
            QuickJSLoader.init()
            val ctx = QuickJSContext.create()
            context = ctx
            ctx.setMemoryLimit(MEMORY_LIMIT_BYTES)
            QuickJSLoader.initConsoleLog(ctx, "FanqieLx")
            installHost(ctx)
            ctx.evaluate(SHIM, "lx-shim.js")
            ctx.evaluate(script.rawScript, "${script.id}.js")
            val deadline = System.currentTimeMillis() + INIT_TIMEOUT_MS
            while (!inited && System.currentTimeMillis() < deadline) { drainJobs(ctx); if (!inited) Thread.sleep(20L) }
            declaredSources = script.sources.ifEmpty { DEFAULT_SOURCES }
            Log.i(
                TAG,
                "MUSIC_LX_INIT script=${script.id} name=${script.name} version=${script.version} " + "inited=${if (inited) 1 else 0} sources=${declaredSources.joinToString(",")} " + "mem=${ctx.memoryUsedSize}"
            )
            check(inited || lastSendName != null) { "脚本没有 send(inited)" }
            this
        }
    }
    fun musicUrl(source: String, infoJson: String, timeoutMs: Long = URL_TIMEOUT_MS): Result<LxResult> = call {
        runCatching {
            val ctx = context ?: error("runtime 未 init")
            ctx.evaluate("globalThis.__lxStart(${JSONObject.quote("musicUrl")}, ${JSONObject.quote(source)}, ${JSONObject.quote(infoJson)})", "lx-invoke.js")
            val deadline = System.currentTimeMillis() + timeoutMs
            var payload: String? = null
            while (System.currentTimeMillis() < deadline) {
                drainJobs(ctx)
                val done = ctx.evaluate("globalThis.__lxDone()", "lx-done.js") as? Boolean ?: false
                if (done) { payload = ctx.evaluate("globalThis.__lxTake()", "lx-take.js") as? String; break }
                if (lastMusicUrlPayload != null) {
                    payload = lastMusicUrlPayload
                    lastMusicUrlPayload = null
                    break
                }
                Thread.sleep(15L)
            }
            val body = payload ?: error("取址超时 ${timeoutMs}ms")
            if (body.startsWith("ERR:")) error(body.removePrefix("ERR:"))
            Log.i(TAG, "MUSIC_LX_URL script=${script.id} source=$source payload=${body.take(160)}")
            LxResult("musicUrl", body)
        }
    }
    fun close() {
        runCatching { call { context?.destroy(); context = null; Unit } }
        executor.shutdownNow()
    }
    private fun installHost(ctx: QuickJSContext) {
        val global = ctx.globalObject
        global.setProperty("__lxHostSend", JSCallFunction { args -> val name = args.getOrNull(0) as? String ?: return@JSCallFunction null
            val json = args.getOrNull(1) as? String ?: "[]"
            lastSendName = name
            if (name == "musicUrl") lastMusicUrlPayload = json
            if (name == "inited") {
                inited = true
                Log.i(TAG, "MUSIC_LX_INITED script=${script.id} payload=${json.take(200)}")
            }
            null
        })
        global.setProperty("__lxHostRequest", JSCallFunction { args ->
            httpFetch(args.getOrNull(0) as? String ?: "", args.getOrNull(1) as? String ?: "{}")
        })
        global.setProperty("__lxHostMd5", JSCallFunction { args -> MessageDigest.getInstance("MD5").digest((args.getOrNull(0) as? String ?: "").toByteArray())
                .joinToString("") { "%02x".format(it) }
        })
        global.setProperty("__lxHostAes", JSCallFunction { args -> aesEncrypt(
            data = args.getOrNull(0) as? String ?: "", mode = args.getOrNull(1) as? String ?: "aes-128-cbc", key = args.getOrNull(2) as? String ?: "",
            iv = args.getOrNull(3) as? String ?: "")
        })
        global.setProperty("__lxHostRsa", JSCallFunction { args -> rsaEncrypt(args.getOrNull(0) as? String ?: "", args.getOrNull(1) as? String ?: "")
        })
        global.setProperty("__lxHostBufferSlice", JSCallFunction { args ->
            val bytes = (args.getOrNull(0) as? List<*>)?.map { (it as Number).toInt().toByte() }?.toByteArray() ?: ByteArray(0)
            val from = (args.getOrNull(1) as? Number)?.toInt() ?: 0
            val to = (args.getOrNull(2) as? Number)?.toInt() ?: bytes.size
            bytes.copyOfRange(from, minOf(to, bytes.size)).toList()
        })
        global.setProperty("__lxHostRandomBytes", JSCallFunction { args -> val n = (args.getOrNull(0) as? Number)?.toInt() ?: 16
            ByteArray(n).also { SecureRandom().nextBytes(it) }
        })
        global.setProperty("__lxHostBufferFrom", JSCallFunction { args -> decodeBytes(args.getOrNull(0) as? String ?: "", args.getOrNull(1) as? String ?: "utf8")
        })
        global.setProperty("__lxHostBufToString", JSCallFunction { args -> encodeBytes(args.getOrNull(0), args.getOrNull(1) as? String ?: "utf8")
        })
        global.setProperty("__lxHostBufferToString", JSCallFunction { args -> encodeBytes(args.getOrNull(0), args.getOrNull(1) as? String ?: "utf8")
        })
        global.setProperty(
            "__lxHostInfo",
            JSONObject().put("name", script.name).put("version", script.version).put("description", script.description).put("homepage", script.homepage).put("rawScript", script.rawScript).put("tokens", JSONObject(script.tokens)).toString()
        )
    }
    private fun httpFetch(url: String, optionsJson: String): String = runCatching {
        val options = runCatching { JSONObject(optionsJson) }.getOrElse { JSONObject() }
        val method = options.optString("method", "GET").uppercase()
        val builder = Request.Builder().url(url)
        val headers = options.optJSONObject("headers")
        val headerMap = mutableMapOf<String, String>()
        if (headers != null) {
            val keys = headers.keys()
            while (keys.hasNext()) { val key = keys.next(); headerMap[key] = headers.optString(key) }
        }
        headerMap.forEach { (name, value) -> builder.header(name, value) }
        val bodyJson = options.optString("body").takeIf { it.isNotBlank() }
        val contentType = headerMap["Content-Type"]?.takeIf { it.isNotBlank() }
            ?: if (options.has("form")) "application/x-www-form-urlencoded" else "application/json"
        val requestBody = bodyJson?.toRequestBodyCompat(contentType) ?: options.optJSONObject("form")?.let { form -> val pairs = mutableListOf<String>()
                val keys = form.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    pairs += "$key=${form.optString(key)}"
                }
                pairs.joinToString("&").toRequestBodyCompat("application/x-www-form-urlencoded")
            }
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete(requestBody)
            else -> builder.method(method, requestBody)
        }
        client.newCall(builder.build()).execute().use { response -> val text = response.body?.string().orEmpty()
            Log.i(TAG, "MUSIC_LX_REQ script=${script.id} http=${response.code} ${url.take(110)} " + "body=${text.take(90)}")
            JSONObject().put("status", response.code).put("headers", JSONObject(response.headers.toMultimap().mapValues { it.value.joinToString(",") }))
                .put("body", text).toString()
        }
    }.getOrElse { error ->
        Log.i(TAG, "MUSIC_LX_REQ script=${script.id} 失败 ${error.javaClass.simpleName} ${url.take(110)}")
        JSONObject().put("status", 0).put("body", "").put("error", error.javaClass.simpleName + ":" + error.message).toString()
    }
    private fun aesEncrypt(data: String, mode: String, key: String, iv: String): String {
        val spec = AES_MODES[mode.lowercase()] ?: AES_MODES["aes-128-cbc"]!!
        val keyBytes = fitKey(key.toByteArray(), spec.keyBytes)
        val cipher = Cipher.getInstance(spec.transformation)
        val keySpec = SecretKeySpec(keyBytes, "AES")
        if (spec.ivBytes > 0) {
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(fitKey(iv.toByteArray(), spec.ivBytes)))
        } else { cipher.init(Cipher.ENCRYPT_MODE, keySpec) }
        return Base64.encodeToString(cipher.doFinal(data.toByteArray()), Base64.NO_WRAP)
    }
    private fun rsaEncrypt(data: String, key: String): String = runCatching {
        val der = key.replace("-----BEGIN PUBLIC KEY-----", "").replace("-----END PUBLIC KEY-----", "").replace(Regex("\\s"), "")
        val spec = java.security.spec.X509EncodedKeySpec(Base64.decode(der, Base64.DEFAULT))
        val publicKey = java.security.KeyFactory.getInstance("RSA").generatePublic(spec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        Base64.encodeToString(cipher.doFinal(data.toByteArray()), Base64.NO_WRAP)
    }.getOrElse { error ->
        Log.w(TAG, "MUSIC_LX_RSA 失败 ${error.message}")
        data
    }
    private fun fitKey(bytes: ByteArray, size: Int): ByteArray = when {
        bytes.size == size -> bytes
        bytes.size > size -> bytes.copyOf(size)
        else -> bytes.copyOf(size)
    }
    private fun decodeBytes(text: String, encoding: String): ByteArray = when (encoding.lowercase()) {
        "base64" -> runCatching { Base64.decode(text, Base64.DEFAULT) }.getOrDefault(ByteArray(0))
        "hex" -> runCatching {
            ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }.getOrDefault(ByteArray(0))
        "bytes" -> text.split(",").mapNotNull { it.trim().toIntOrNull()?.toByte() }?.toByteArray() ?: ByteArray(0)
        "binary", "latin1", "latin-1" -> ByteArray(text.length) { text[it].code.toByte() } else -> text.toByteArray()
    }
    private fun encodeBytes(value: Any?, encoding: String): String {
        val bytes: ByteArray = when (value) {
            is ByteArray -> value
            is String -> value.toByteArray()
            null -> ByteArray(0)
            else -> value.toString().toByteArray()
        }
        return when (encoding.lowercase()) {
            "base64" -> Base64.encodeToString(bytes, Base64.NO_WRAP)
            "hex" -> bytes.joinToString("") { "%02x".format(it) }
            "binary", "latin1", "latin-1" -> String(bytes, Charsets.ISO_8859_1)
            else -> String(bytes)
        }
    }
    private fun drainJobs(ctx: QuickJSContext) {
        runCatching { ctx.evaluate("1", "lx-drain.js") }
        runCatching { ctx.evaluate("globalThis.__lxRunTimers()", "lx-timers.js") }
    }
    private fun <T> call(block: () -> T): T {
        val future = executor.submit(Callable { block() })
        return try {
            future.get(TOTAL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (error: Exception) {
            future.cancel(true)
            throw IllegalStateException("LX 调用失败: ${error.message}", error)
        }
    }
    private fun String.toRequestBodyCompat(contentType: String): okhttp3.RequestBody = okhttp3.RequestBody.create(contentType.toMediaTypeCompat(), this)
    @Suppress("DEPRECATION_ERROR")
    private fun String.toMediaTypeCompat(): okhttp3.MediaType = okhttp3.MediaType.parse(this)!!
    private companion object {
        const val TAG = "FanqieRoute"
        const val MEMORY_LIMIT_BYTES = 32 * 1024 * 1024
        const val INIT_TIMEOUT_MS = 10_000L
        const val URL_TIMEOUT_MS = 20_000L
        const val TOTAL_TIMEOUT_MS = 40_000L
        val DEFAULT_SOURCES = listOf("kw", "kg", "tx", "wy", "mg")
        val AES_MODES = mapOf(
            "aes-128-cbc" to AesSpec(16, 16, "AES/CBC/PKCS5Padding"), "aes-192-cbc" to AesSpec(24, 16, "AES/CBC/PKCS5Padding"),
            "aes-256-cbc" to AesSpec(32, 16, "AES/CBC/PKCS5Padding"), "aes-128-ecb" to AesSpec(16, 0, "AES/ECB/PKCS5Padding"),
            "aes-192-ecb" to AesSpec(24, 0, "AES/ECB/PKCS5Padding"), "aes-256-ecb" to AesSpec(32, 0, "AES/ECB/PKCS5Padding"),
            "aes-128-cbc-pkcs7" to AesSpec(16, 16, "AES/CBC/PKCS5Padding"))
    }
    private data class AesSpec(val keyBytes: Int, val ivBytes: Int, val transformation: String)
}
private const val TAG = "FanqieRoute"
private const val SHIM = """
(function(){
  var EVENT_NAMES = {
    inited: 'inited', log: 'log', updateAlert: 'updateAlert',
    request: 'request', musicUrl: 'musicUrl', search: 'search',
    lyric: 'lyric', pic: 'pic', musicSearch: 'musicSearch',
    showConfigView: 'showConfigView', importScript: 'importScript'
  };
  // Buffer / btoa / atob：洛雪自带，QuickJS 没有。脚本签名、转码全靠它们，
  // 缺一个就是「后端全失败」这种看不出原因的错（星海、星澜都踩过）。
  if (typeof globalThis.Buffer === 'undefined') {
    var Buf = function (bytes) {
      this._bytes = bytes;
      this.length = bytes.length;
    };
    Buf.prototype.toString = function (enc) { return globalThis.__lxHostBufferToString(this._bytes, enc || 'utf8'); };
    Buf.prototype.slice = function (a, b) {
      return new Buf(globalThis.__lxHostBufferSlice(this._bytes, a || 0, typeof b === 'number' ? b : this._bytes.length));
    };
    Buf.prototype.subarray = Buf.prototype.slice;
    Buf.from = function (input, enc) {
      if (Array.isArray(input) || input instanceof Uint8Array) {
        return new Buf(globalThis.__lxHostBufferFrom(input.join(','), 'bytes'));
      }
      if (input && input._bytes) return new Buf(input._bytes.slice());
      return new Buf(globalThis.__lxHostBufferFrom(String(input), enc || 'utf8'));
    };
    Buf.alloc = function (n) { return new Buf(new Array(n).fill(0)); };
    Buf.isBuffer = function (v) { return v instanceof Buf; };
    Buf.concat = function (list) {
      var all = [];
      list.forEach(function (b) { all = all.concat(b && b._bytes ? b._bytes : []); });
      return new Buf(all);
    };
    globalThis.Buffer = Buf;
  }
  if (typeof globalThis.btoa === 'undefined') {
    globalThis.btoa = function (s) {
      return globalThis.__lxHostBufferToString(globalThis.__lxHostBufferFrom(String(s), 'binary'), 'base64');
    };
    globalThis.atob = function (s) {
      return globalThis.__lxHostBufferToString(globalThis.__lxHostBufferFrom(String(s), 'base64'), 'binary');
    };
  }
  var handlers = {};
  var slot = { done: false, value: null };
  function takeBuffer(v, enc) { return v; }
  function on(name, fn) { (handlers[name] = handlers[name] || []).push(fn); }
  function send(name) {
    var args = Array.prototype.slice.call(arguments, 1);
    var json;
    try { json = JSON.stringify(args.length === 1 ? args[0] : args); } catch (e) { json = String(args); }
    try { globalThis.__lxHostSend(name, json); } catch (e) {}
  }
  function request(url, options, cb) {
    var raw = globalThis.__lxHostRequest(String(url), options ? JSON.stringify(options) : '{}');
    var parsed = {};
    try { parsed = JSON.parse(raw); } catch (e) { parsed = { status: 0, body: '', error: String(e) }; }
    var err = parsed.error ? new Error(parsed.error) : (parsed.status >= 400 ? new Error('HTTP ' + parsed.status) : null);
    var body = parsed.body;
    // 真脚本三种写法都有，必须同时满足：
    //   JSON.parse(await request(url))        —— 把响应当字符串
    //   resp.body.code === 200                —— 把 body 当解析好的 JSON（聚合接口主流写法）
    //   request(url, opts, (err, resp, body)) —— 回调第三参拿原始文本
    // 所以用 String 包装对象：强转还是原文，同时挂上 statusCode / 解析后的 body。
    var resp = new String(body);
    resp.rawBody = body;
    resp.statusCode = parsed.status;
    resp.status = parsed.status;
    resp.statusMessage = '';
    resp.headers = parsed.headers || {};
    resp.body = body;
    var ct = String(resp.headers['content-type'] || resp.headers['Content-Type'] || '');
    if (typeof body === 'string' && body.length && (ct.indexOf('json') >= 0 || body.charAt(0) === '{' || body.charAt(0) === '[')) {
      try { resp.body = JSON.parse(body); } catch (e) {}
    }
    if (typeof cb === 'function') { try { cb(err, resp, body); } catch (e) {} return undefined; }
    if (err) return Promise.reject(err);
    return Promise.resolve(resp);
  }
  // setTimeout / setInterval：洛雪运行时自带，脚本用它做重试、节流、超时竞速。
  var timers = [];
  var timerSeq = 1;
  function setTimeout(fn, ms) { timers.push({ id: timerSeq, fn: fn, at: Date.now() + (ms || 0), every: 0 }); return timerSeq++; }
  function setInterval(fn, ms) { timers.push({ id: timerSeq, fn: fn, at: Date.now() + (ms || 0), every: ms || 1 }); return timerSeq++; }
  function clearTimeout(id) { for (var i = 0; i < timers.length; i++) { if (timers[i].id === id) { timers.splice(i, 1); return; } } }
  function runTimers() {
    var now = Date.now();
    for (var i = 0; i < timers.length; i++) {
      var t = timers[i];
      if (t.at > now) continue;
      if (t.every) { t.at = now + t.every; } else { timers.splice(i, 1); }
      try { t.fn(); } catch (e) {}
    }
    return timers.length;
  }
  globalThis.setTimeout = setTimeout;
  globalThis.setInterval = setInterval;
  globalThis.clearTimeout = clearTimeout;
  globalThis.clearInterval = clearTimeout;
  globalThis.__lxRunTimers = runTimers;
  var utils = {
    crypto: {
      md5: function(s) { return globalThis.__lxHostMd5(String(s)); },
      aesEncrypt: function(data, mode, key, iv) {
        return globalThis.__lxHostAes(String(data), String(mode || 'aes-128-cbc'), key ? String(key) : '', iv ? String(iv) : '');
      },
      randomBytes: function(n) { return globalThis.__lxHostRandomBytes(n || 16); },
      rsaEncrypt: function(data, key) { return globalThis.__lxHostRsa(String(data), String(key)); }
    },
    buffer: {
      from: function(str, enc) { return globalThis.__lxHostBufferFrom(String(str), enc ? String(enc) : 'utf8'); },
      bufToString: function(buf, enc) { return globalThis.__lxHostBufToString(buf, enc ? String(enc) : 'utf8'); }
    }
  };
  globalThis.lx = {
    EVENT_NAMES: EVENT_NAMES,
    env: { arch: 'arm64-v8a', os: 'android', appName: 'fanqie', appVersion: '0.4.3', lxVersion: '0.25.0', lxAppVersion: '0.25.0', lang: 'zh-CN' },
    version: '0.25.0',
    currentScriptInfo: { name: '', version: '', rawScript: '', importId: '', fileName: '' },
    on: on,
    send: send,
    request: request,
    utils: utils,
    log: function() {},
    fs: { readFile: function() { return ''; }, writeFile: function() {}, exists: function() { return false; }, mkdirSync: function() {} },
    http: request
  };
  try {
    var info = JSON.parse(globalThis.__lxHostInfo);
    globalThis.lx.currentScriptInfo = {
      name: info.name, version: info.version, description: info.description,
      homepage: info.homepage, rawScript: info.rawScript || '', importId: 'fanqie', fileName: info.name + '.js',
      tokens: info.tokens
    };
  } catch (e) {}
  globalThis.__lxStart = function(action, source, infoJson) {
    slot.done = false; slot.value = null;
    var arg = { action: action, source: source, type: action, info: JSON.parse(infoJson || '{}') };
    var list = handlers[EVENT_NAMES.request] || [];
    (function step(i) {
      if (i >= list.length) { if (!slot.done) { slot.done = true; slot.value = 'ERR:no-handler'; } return; }
      var out;
      try { out = list[i](arg); } catch (e) { slot.done = true; slot.value = 'ERR:' + (e && e.message ? e.message : String(e)); return; }
      if (out && typeof out.then === 'function') {
        out.then(function(v) {
          if (slot.done && slot.value && slot.value.indexOf('http') === 0) return;
          slot.done = true;
          slot.value = (typeof v === 'string') ? v : JSON.stringify(v);
        }, function(e) { slot.done = true; slot.value = 'ERR:' + (e && e.message ? e.message : String(e)); });
      } else {
        slot.done = true;
        slot.value = (typeof out === 'string') ? out : JSON.stringify(out);
      }
    })(0);
  };
  globalThis.__lxDone = function() { return slot.done; };
  globalThis.__lxTake = function() { return slot.value; };
  globalThis.__lxPendingTimers = function() { return timers.length; };
})();
"""
