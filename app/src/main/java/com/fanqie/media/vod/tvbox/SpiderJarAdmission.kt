package com.fanqie.media.vod.tvbox
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
object SpiderJarAdmission {
    val DEVICE_VERIFIED_DEX_VERSIONS: Set<Int> = setOf(35, 37)
    data class Verdict(
        val accepted: Boolean, val reason: String, val sha256: String? = null, val dexVersion: Int? = null, val dexVersionText: String? = null,
        val versionNote: String? = null)
    fun dexVersionOf(dexHeader: ByteArray): Int? = dexVersionTextOf(dexHeader)?.toIntOrNull()
    fun dexVersionTextOf(dexHeader: ByteArray): String? {
        if (dexHeader.size < 8) return null
        if (dexHeader[0] != 'd'.code.toByte() || dexHeader[1] != 'e'.code.toByte() || dexHeader[2] != 'x'.code.toByte() || dexHeader[3] != '\n'.code.toByte()) return null
        val text = String(dexHeader, 4, 3, Charsets.US_ASCII)
        if (text.any { it !in '0'..'9' } || dexHeader[7] != 0.toByte()) return null
        return text
    }
    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun sha256Hex(file: File): String = sha256Hex(file.readBytes())
    fun check(jarFile: File, whitelist: Set<String>): Verdict {
        if (!jarFile.isFile) return Verdict(false, "jar 不存在或不是文件: ${jarFile.path}")
        val bytes = runCatching { jarFile.readBytes() }.getOrElse {
            return Verdict(false, "jar 读取失败: ${it.message}")
        }
        return checkBytes(bytes, whitelist)
    }
    fun checkBytes(jarBytes: ByteArray, whitelist: Set<String>): Verdict {
        val sha = sha256Hex(jarBytes)
        if (sha.lowercase() !in whitelist.map { it.lowercase() }) { return Verdict(false, "sha256 未命中白名单（越界即拒）", sha256 = sha) }
        val dexBytes = readClassesDex(jarBytes) ?: return Verdict(false, "zip 内无 classes.dex（非 dex-in-zip）", sha256 = sha)
        val versionText = dexVersionTextOf(dexBytes) ?: return Verdict(false, "classes.dex 头非法（magic/长度不符）", sha256 = sha)
        val version = versionText.toIntOrNull()
        val versionNote = if (version != null && version in DEVICE_VERIFIED_DEX_VERSIONS) {
            "dex $versionText 已在真机实测可加载"
        } else { "dex $versionText 未在真机实测过（仅记录，不否决；以实加载为准）" }
        return Verdict(accepted = true, reason = "OK", sha256 = sha, dexVersion = version, dexVersionText = versionText, versionNote = versionNote)
    }
    const val WARN_NO_LOAD_ASSERTION = "ADMISSION_NO_LOAD_ASSERTION"
    var warnLogger: (String) -> Unit = { line -> Log.w("SpiderJarAdmission", line) }
    var loadAssertion: ((File) -> LoadResult)? = null
    data class LoadResult(val loaded: Boolean, val detail: String)
    fun admit(jarFile: File, whitelist: Set<String>, loadAssertion: (File) -> LoadResult): Verdict {
        val structural = check(jarFile, whitelist)
        if (!structural.accepted) return structural
        val loaded = runCatching { loadAssertion(jarFile) }.getOrElse {
            return structural.copy(accepted = false, reason = "实加载断言异常: ${it.message}")
        }
        return if (loaded.loaded) {
            structural.copy(reason = "OK（实加载断言通过）")
        } else {
            structural.copy(accepted = false, reason = "实加载失败: ${loaded.detail}")
        }
    }
    fun admit(jarFile: File, whitelist: Set<String>): Verdict {
        val structural = check(jarFile, whitelist)
        if (!structural.accepted) return structural
        val assertion = loadAssertion ?: run {
                warnLogger("$WARN_NO_LOAD_ASSERTION: loadAssertion 未注入，实加载主判未执行" + "（结构+白名单通过即放行；生产路径请走非空 admit(jar, whitelist, loadAssertion)）")
                return structural.copy(reason = "OK（结构+白名单通过；实加载断言未注入，未做设备侧断言）")
            }
        return admit(jarFile, whitelist, assertion)
    }
    private fun readClassesDex(jarBytes: ByteArray): ByteArray? {
        val tmp = File.createTempFile("d1_admission_", ".jar")
        try {
            tmp.writeBytes(jarBytes)
            return readClassesDexFromZip(tmp)
        } catch (_: Exception) {
            return null
        } finally { tmp.delete() }
    }
    private fun readClassesDexFromZip(jarFile: File): ByteArray? = runCatching {
            ZipFile(jarFile).use { zip -> val entry = zip.getEntry("classes.dex") ?: return null
                zip.getInputStream(entry).use { it.readBytes() }
            }
        }.getOrNull()
}
