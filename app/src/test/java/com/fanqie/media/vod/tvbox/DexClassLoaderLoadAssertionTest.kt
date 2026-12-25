package com.fanqie.media.vod.tvbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * D2-S2 — [DexClassLoaderLoadAssertion] 纯 JVM 侧单测：classes.dex 类名枚举
 * （真加载本体 `DexClassLoader` 是 Android API，设备侧判据见 AVD 证据
 * `outputs/evidence/d2_s2a/device_result.txt` 与本次 `outputs/evidence/d2_s2/`）。
 */
class DexClassLoaderLoadAssertionTest {

    /** 手搓最小合法 dex：header + string_ids + type_ids + string_data（真实 d8 布局）。 */
    private fun fakeDexWithTypes(vararg typeDescriptors: String): ByteArray {
        val strings = typeDescriptors.toList()
        val headerSize = 0x70
        val stringIdsOff = headerSize
        val typeIdsOff = stringIdsOff + strings.size * 4
        val dataOff = typeIdsOff + typeDescriptors.size * 4
        val dataOffsets = IntArray(strings.size)
        var rel = 0
        for ((i, s) in strings.withIndex()) {
            dataOffsets[i] = dataOff + rel
            // uleb128 长度（<128 时 1 字节）+ 正文 + 0x00 终止
            val bytes = s.toByteArray(Charsets.UTF_8)
            rel += 1 + bytes.size + 1
        }
        val dex = ByteArray(dataOff + rel)
        "dex\n035\u0000".toByteArray().copyInto(dex, 0)
        fun putU32(off: Int, v: Int) {
            dex[off] = (v and 0xFF).toByte()
            dex[off + 1] = ((v shr 8) and 0xFF).toByte()
            dex[off + 2] = ((v shr 16) and 0xFF).toByte()
            dex[off + 3] = ((v shr 24) and 0xFF).toByte()
        }
        putU32(0x38, strings.size)
        putU32(0x3C, stringIdsOff)
        putU32(0x40, typeDescriptors.size)
        putU32(0x44, typeIdsOff)
        for (i in strings.indices) putU32(stringIdsOff + i * 4, dataOffsets[i])
        for (i in typeDescriptors.indices) putU32(typeIdsOff + i * 4, i)
        var p = dataOff
        for (s in strings) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            dex[p] = bytes.size.toByte() // uleb128（<128）
            p++
            bytes.copyInto(dex, p)
            p += bytes.size
            dex[p] = 0
            p++
        }
        return dex
    }

    @Test
    fun enumeratesClassDescriptorsFromDex() {
        val dex = fakeDexWithTypes(
            "Lcom/github/catvod/crawler/D2S2aLocalSpider;",
            "Lcom/github/catvod/crawler/Spider;",
            "I", // 非类 descriptor，须被过滤
        )
        val names = DexClassLoaderLoadAssertion.dexClassNames(dex)
        assertTrue(
            "应枚举出两个 spider 类: $names",
            names.containsAll(
                listOf(
                    "com.github.catvod.crawler.D2S2aLocalSpider",
                    "com.github.catvod.crawler.Spider",
                ),
            ),
        )
        assertEquals(2, names.size)
    }

    @Test
    fun garbageBytesYieldEmptyList() {
        assertEquals(emptyList<String>(), DexClassLoaderLoadAssertion.dexClassNames(ByteArray(8)))
        assertEquals(emptyList<String>(), DexClassLoaderLoadAssertion.dexClassNames(ByteArray(0x80)))
    }

    @Test
    fun jarWithoutClassesDexYieldsEmptyList() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("other.txt"))
            z.write("hi".toByteArray())
            z.closeEntry()
        }
        val tmp = File.createTempFile("d2s2_nodex_", ".jar").apply { deleteOnExit() }
        tmp.writeBytes(out.toByteArray())
        assertEquals(emptyList<String>(), DexClassLoaderLoadAssertion.dexClassNames(tmp))
    }

    @Test
    fun realD2S2aJarClassesEnumerateWhenPresent() {
        // 回归夹具（D2-S2a 产物）在仓库里时，端到端验证枚举器吃真实 d8 dex。
        // gradle 单测工作目录 = app/，故先试 app 相对路径再试仓库根。
        val jar = listOf(
            File("outputs/evidence/d2_s2a/d2_s2a_spider.jar"),
            File("../outputs/evidence/d2_s2a/d2_s2a_spider.jar"),
        ).firstOrNull { it.isFile } ?: return
        val names = DexClassLoaderLoadAssertion.dexClassNames(jar)
        assertTrue(
            "真实夹具 jar 应枚举出 D2S2aLocalSpider，实际: $names",
            names.contains("com.github.catvod.crawler.D2S2aLocalSpider"),
        )
    }
}
