package com.fanqie.media.vod.tvbox
import android.content.Context
import android.util.Log
import com.fanqie.media.vod.tvbox.SpiderJarAdmission.LoadResult
import dalvik.system.DexClassLoader
import java.io.File
object DexClassLoaderLoadAssertion {
    private const val TAG = "DexClassLoaderLoad"
    const val LOG_OK_PREFIX = "ADMISSION DEXCLASSLOADER OK"
    private fun odexDirFor(context: Context, jar: File): File = File(context.codeCacheDir, "spider_odex/" + jar.nameWithoutExtension).apply { mkdirs() }
    fun wire(context: Context): (File) -> LoadResult {
        val assertion: (File) -> LoadResult = { jar -> assertLoadable(context, jar) }
        SpiderJarAdmission.loadAssertion = assertion
        return assertion
    }
    @Volatile var appContext: Context? = null
    fun forJar(jar: File): LoadResult {
        val ctx = appContext ?: return LoadResult(false, "DexClassLoaderLoadAssertion 未 wire（appContext=null）")
        return assertLoadable(ctx, jar)
    }
    fun assertLoadable(context: Context, jar: File): LoadResult {
        return try {
            val odex = odexDirFor(context, jar)
            val loader = DexClassLoader(jar.absolutePath, odex.absolutePath, null, javaClass.classLoader)
            val classNames = dexClassNames(jar)
            if (classNames.isEmpty()) return LoadResult(false, "classes.dex 内未解析出类名")
            var matched: String? = null
            var firstError: String? = null
            for (name in classNames) {
                val verdict = runCatching { assertSpiderContract(loader, name) }.fold(
                        onSuccess = { it },
                        onFailure = { t ->
                            val detail = "${t.javaClass.name}: ${t.message}"
                            if (firstError == null) firstError = "$name -> $detail"
                            null
                        },)
                if (verdict != null) { matched = verdict; break }
            }
            val ok = matched != null
            val detail = if (ok) {
                "$LOG_OK_PREFIX class=$matched jar=${jar.name} dexClasses=${classNames.size}"
            } else {
                "无类通过 spider 契约断言；首个失败: ${firstError ?: "（无）"}"
            }
            Log.i(TAG, detail)
            LoadResult(ok, detail)
        } catch (t: Throwable) {
            val detail = "DexClassLoader 加载失败: ${t.javaClass.name}: ${t.message}"
            Log.w(TAG, detail, t)
            LoadResult(false, detail)
        }
    }
    private fun assertSpiderContract(loader: DexClassLoader, name: String): String? {
        val cls = Class.forName(name, true, loader)
        val ctx = Class.forName("android.content.Context")
        cls.getMethod("init", ctx)
        cls.getMethod("init", ctx, String::class.java)
        cls.getMethod("homeContent", java.lang.Boolean.TYPE)
        cls.getMethod("detailContent", List::class.java)
        cls.getMethod("playerContent", String::class.java, String::class.java, List::class.java)
        cls.getDeclaredConstructor().newInstance()
        return name
    }
    fun dexClassNames(jar: File): List<String> = readClassesDexBytes(jar)?.let { dexClassNames(it) } ?: emptyList()
    fun dexClassNames(dex: ByteArray): List<String> {
        if (dex.size < 0x70) return emptyList()
        val stringIdsSize = readU32(dex, 0x38)
        val stringIdsOff = readU32(dex, 0x3C)
        val typeIdsSize = readU32(dex, 0x40)
        val typeIdsOff = readU32(dex, 0x44)
        if (stringIdsSize == 0 || typeIdsSize == 0 || stringIdsOff.toLong() + stringIdsSize.toLong() * 4 > dex.size ||
            typeIdsOff.toLong() + typeIdsSize.toLong() * 4 > dex.size
        ) return emptyList()
        val out = ArrayList<String>(typeIdsSize)
        for (i in 0 until typeIdsSize) {
            val stringIdx = readU32(dex, typeIdsOff + i * 4)
            if (stringIdx >= stringIdsSize) continue
            val dataOff = readU32(dex, stringIdsOff + stringIdx * 4)
            val s = readMutf8(dex, dataOff) ?: continue
            if (s.startsWith("L") && s.endsWith(";")) { out.add(s.substring(1, s.length - 1).replace('/', '.')) }
        }
        return out
    }
    private fun readClassesDexBytes(jar: File): ByteArray? = runCatching {
            java.util.zip.ZipFile(jar).use { zip -> val entry = zip.getEntry("classes.dex") ?: return null
                zip.getInputStream(entry).use { it.readBytes() }
            }
        }.getOrNull()
    private fun readU32(b: ByteArray, off: Int): Int = (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    private fun readMutf8(b: ByteArray, dataOff: Int): String? {
        if (dataOff < 0 || dataOff >= b.size) return null
        var p = dataOff
        var shift = 0
        while (shift <= 21) {
            if (p >= b.size) return null
            val byte = b[p].toInt() and 0xFF
            p++
            if (byte and 0x80 == 0) break
            shift += 7
        }
        var end = p
        while (end < b.size && b[end].toInt() != 0) end++
        if (end >= b.size) return null
        return String(b, p, end - p, Charsets.UTF_8)
    }
}
