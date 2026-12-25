package com.fanqie.media.vod.tvbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * D2-R1 — 准入返工单测（依据 `work/taskbook_d2.md` v3 风险 1）。
 *
 * 三条判据的 JVM 侧覆盖：
 *  ① 037 jar 准入 PASS（版本记录 = 037、无拒绝）；
 *  ② 损坏 jar（坏 magic / 无 classes.dex / 非 zip）FAIL；
 *  ③ 判定逻辑里不存在"仅凭版本号拒绝"的分支（本文件用多版本参数化断言全部 PASS 佐证，
 *    源码级证据见交卷 grep）。
 * 另加：sha256 白名单照旧硬判；实加载断言（注入式）为准入主判——断言失败即拒。
 *
 * 纯 JVM 单测，不碰设备不碰 d8。真机 DexClassLoader 路径见
 * `spider-d2s2a/host/D2S2aHost.java`（判据 4 已实测 OK）。
 */
class SpiderJarAdmissionTest {

    /** 构造真实形态 dex 头：magic "dex\n" + ASCII 版本 "037" + NUL（同 d8 产物字节布局）。 */
    private fun fakeDex(version: Int): ByteArray {
        val b = ByteArray(112)
        "dex\n".toByteArray().copyInto(b, 0)
        version.toString().padStart(3, '0').toByteArray().copyInto(b, 4)
        b[7] = 0
        return b
    }

    private fun fakeJar(dexVersion: Int): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("classes.dex"))
            z.write(fakeDex(dexVersion))
            z.closeEntry()
        }
        return out.toByteArray()
    }

    private fun jarWith(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, bytes) ->
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun whitelisted(jar: ByteArray) =
        SpiderJarAdmission.checkBytes(jar, setOf(SpiderJarAdmission.sha256Hex(jar)))

    // ---------- 判据 ①：037 必须 PASS，版本只记录 ----------

    @Test
    fun dex037PassesAndVersionIsRecorded() {
        val jar = fakeJar(37)
        val v = whitelisted(jar)
        assertTrue("037 jar 应准入: ${v.reason}", v.accepted)
        assertEquals(37, v.dexVersion)
        assertEquals("037", v.dexVersionText)
        assertFalse("不得出现拒绝字样: ${v.reason}", v.reason.contains("拒"))
    }

    @Test
    fun realDexHeaderBytesFromD8AreAccepted() {
        // 真实 d8 产物头（outputs/evidence/spider_r8_dex.jar 的 classes.dex 前 8 字节）
        val header = byteArrayOf(
            0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x37, 0x00,
            0x2F, 0x1C, 0x8D.toByte(), 0x02, 0, 0, 0, 0,
        )
        val jar = jarWith("classes.dex" to header)
        val v = whitelisted(jar)
        assertTrue("真机实测可加载的 037 头必须准入: ${v.reason}", v.accepted)
        assertEquals("037", v.dexVersionText)
    }

    // ---------- 判据 ③：任意版本号都不得被拒（无"仅凭版本拒绝"分支） ----------

    @Test
    fun noDexVersionIsAReasonToReject() {
        for (version in listOf(35, 36, 37, 38, 39, 40)) {
            val v = whitelisted(fakeJar(version))
            assertTrue("dex %03d 不得被拒: ${v.reason}".format(version), v.accepted)
            assertEquals(version, v.dexVersion)
        }
    }

    @Test
    fun unverifiedVersionOnlyProducesNote() {
        val v = whitelisted(fakeJar(40))
        assertTrue(v.accepted)
        assertTrue("未实测版本须有提示: ${v.versionNote}", v.versionNote?.contains("不否决") == true)
        val verified = whitelisted(fakeJar(37))
        assertTrue(verified.versionNote?.contains("已在真机实测") == true)
    }

    // ---------- 判据 ②：损坏 jar 必须 FAIL ----------

    @Test
    fun badDexMagicFails() {
        val jar = jarWith("classes.dex" to ByteArray(112)) // 全 0：magic 非法
        val v = whitelisted(jar)
        assertFalse("坏 magic 必须被拒", v.accepted)
        assertTrue("报错须指向 dex 头: ${v.reason}", v.reason.contains("classes.dex 头非法"))
    }

    @Test
    fun dexHeaderWithoutNulTerminatorFails() {
        val b = fakeDex(37).also { it[7] = 'x'.code.toByte() }
        val v = whitelisted(jarWith("classes.dex" to b))
        assertFalse(v.accepted)
        assertTrue(v.reason.contains("classes.dex 头非法"))
    }

    @Test
    fun truncatedDexHeaderFails() {
        val v = whitelisted(jarWith("classes.dex" to ByteArray(4)))
        assertFalse("截断的 dex 头必须被拒", v.accepted)
        assertTrue(v.reason.contains("classes.dex 头非法"))
    }

    @Test
    fun jarWithoutClassesDexFails() {
        val v = whitelisted(jarWith("other.txt" to "hi".toByteArray()))
        assertFalse("无 classes.dex 必须被拒", v.accepted)
        assertTrue(v.reason.contains("classes.dex"))
    }

    @Test
    fun notAZipAtAllFails() {
        val junk = ByteArray(512) { (it % 251).toByte() }
        val v = whitelisted(junk)
        assertFalse("非 zip 字节流必须被拒", v.accepted)
        assertTrue(v.reason.contains("classes.dex"))
    }

    // ---------- sha256 白名单照旧硬判 ----------

    @Test
    fun shaNotInWhitelistRejected() {
        val jar = fakeJar(37)
        val v = SpiderJarAdmission.checkBytes(jar, setOf("0".repeat(64)))
        assertFalse(v.accepted)
        assertTrue(v.reason.contains("白名单"))
    }

    @Test
    fun tamperedOneByteRejected() {
        val jar = fakeJar(37)
        val sha = SpiderJarAdmission.sha256Hex(jar)
        val tampered = jar.copyOf().also { it[20] = (it[20].toInt() xor 0x01).toByte() }
        val v = SpiderJarAdmission.checkBytes(tampered, setOf(sha))
        assertFalse("篡改 1 字节必须被拒", v.accepted)
        assertTrue(v.reason.contains("白名单"))
    }

    // ---------- 实加载断言 = 准入主判（D2-S2：非空参数为主判入口，兜底槽留痕） ----------

    @Test
    fun admitFailsWhenLoadAssertionFails() {
        val jar = fakeJar(37)
        val tmp = java.io.File.createTempFile("d2r1_", ".jar").apply { deleteOnExit() }
        tmp.writeBytes(jar)
        val sha = SpiderJarAdmission.sha256Hex(jar)
        // D2-S2 非空主判入口：断言以非空参数显式传入（"忘了注入"= 编译不过）。
        val v = SpiderJarAdmission.admit(tmp, setOf(sha)) {
            SpiderJarAdmission.LoadResult(false, "dalvik.system.DexClassLoader: bad dex magic")
        }
        assertFalse("实加载失败必须拒", v.accepted)
        assertTrue("须带报错原句: ${v.reason}", v.reason.contains("bad dex magic"))
        // 版本仍被记录
        assertEquals("037", v.dexVersionText)

        val ok = SpiderJarAdmission.admit(tmp, setOf(sha)) {
            SpiderJarAdmission.LoadResult(true, "D2S2A DEXCLASSLOADER OK")
        }
        assertTrue("实加载通过必须准入: ${v.reason}", ok.accepted)
        assertEquals("037", ok.dexVersionText)
    }

    @Test
    fun admitWithoutInjectedAssertionStillReportsStructuralPass() {
        val jar = fakeJar(37)
        val tmp = java.io.File.createTempFile("d2r1_", ".jar").apply { deleteOnExit() }
        tmp.writeBytes(jar)
        val original = SpiderJarAdmission.loadAssertion
        val originalLogger = SpiderJarAdmission.warnLogger
        try {
            val logs = mutableListOf<String>()
            SpiderJarAdmission.warnLogger = { logs.add(it) }
            SpiderJarAdmission.loadAssertion = null
            val v = SpiderJarAdmission.admit(tmp, setOf(SpiderJarAdmission.sha256Hex(jar)))
            assertTrue(v.accepted)
            assertTrue("须标明未做设备侧断言: ${v.reason}", v.reason.contains("实加载断言未注入"))
            // D2-S2 / 通用条款 v2.5 §20：可空兜底槽未注入时 WARN 必须留痕（不再静默放行）。
            assertTrue(
                "未注入必须打 ${SpiderJarAdmission.WARN_NO_LOAD_ASSERTION} WARN，实际: $logs",
                logs.any { it.startsWith(SpiderJarAdmission.WARN_NO_LOAD_ASSERTION) },
            )
        } finally {
            SpiderJarAdmission.loadAssertion = original
            SpiderJarAdmission.warnLogger = originalLogger
        }
    }

    // ---------- 版本解析本身 ----------

    @Test
    fun dexVersionParsesHeaderBytes() {
        assertEquals(35, SpiderJarAdmission.dexVersionOf(fakeDex(35)))
        assertEquals(38, SpiderJarAdmission.dexVersionOf(fakeDex(38)))
        assertEquals("037", SpiderJarAdmission.dexVersionTextOf(fakeDex(37)))
        assertNull(SpiderJarAdmission.dexVersionOf(ByteArray(4)))
        assertNull(SpiderJarAdmission.dexVersionOf(ByteArray(8))) // bad magic
        assertNull(SpiderJarAdmission.dexVersionTextOf("dex\n03a".toByteArray()))
    }
}
