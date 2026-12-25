package com.fanqie.media.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * vodwire 增补二（fontfix_ `a0462ff2…`）三条硬断言（并入 vodwire 判据面）：
 *
 * ① [nineTokenLadderIsPinnedToNewValues] — TvType 九档逐档等值断言（新值钉死）；
 * ② [tvSurfaceHasNoFontBelowThirteenSp] — **TV 面最小值断言**：ui/tv 全树不得出现 <13sp
 *    字号，含裸 sp 绕过 token 的写法 = FAIL（§24 token 优先口径同族）；
 * ③ [phoneTypographySurfaceUnchanged] — 手机面 Typography 区间零 diff（值钉死 + 文件未动）。
 *
 * 止损口径：字号面 ≤0.25 人日；截断实测 >5 处停手转计划员（本单实测 0 处，见报告）。
 */
class TvFontLadderVodwireTest {

    /** 硬断言①：九档钉死（Display/PageTitle/SectionTitle 不动；其余按增补二新值）。 */
    @Test
    fun nineTokenLadderIsPinnedToNewValues() {
        val ladder = listOf(
            "Display" to TvType.Display,
            "PageTitle" to TvType.PageTitle,
            "SectionTitle" to TvType.SectionTitle,
            "CardTitle" to TvType.CardTitle,
            "Body" to TvType.Body,
            "BodySecondary" to TvType.BodySecondary,
            "Label" to TvType.Label,
            "Aux" to TvType.Aux,
            "Badge" to TvType.Badge,
        )
        val expected = mapOf(
            "Display" to (36 to 44),
            "PageTitle" to (32 to 40),
            "SectionTitle" to (24 to 32),
            "CardTitle" to (18 to 26),
            "Body" to (18 to 26),
            "BodySecondary" to (16 to 22),
            "Label" to (16 to 22),
            "Aux" to (14 to 20),
            "Badge" to (13 to 18),
        )
        assertEquals(9, ladder.size)
        ladder.forEach { (name, style) ->
            val (size, line) = expected.getValue(name)
            assertEquals("$name fontSize", size, style.fontSize.value.roundToInt())
            assertEquals("$name lineHeight", line, style.lineHeight.value.roundToInt())
        }
        // TV 面绝对下限 13sp（11sp 档退役）：下限常量与九档最小值同源。
        assertEquals(13, TvSizeTokens.TV_MIN_FONT_SP)
        assertEquals(
            13f,
            ladder.minOf { it.second.fontSize.value },
            0f,
        )
    }

    /**
     * 硬断言②：ui/tv 全树（含 epg 子目录）源码里**任何** sp 字面量都不得 <13。
     * 裸 sp 绕过 token 的写法（如 `fontSize = 11.sp`、`Text(..., fontSize = 12.sp)`）一律 FAIL；
     * 注释里的 sp 提及不参与匹配（只匹配 `= <n>.sp` / `sp(` 这类构造位点）。
     */
    @Test
    fun tvSurfaceHasNoFontBelowThirteenSp() {
        val root = repoRoot()
        val tvDir = root.resolve("app/src/main/java/com/fanqie/media/ui/tv")
        assertTrue("ui/tv 目录不存在：$tvDir", tvDir.isDirectory)
        // 构造位点：`fontSize = 12.sp`、`fontSize=12.sp`、`fontSize(12.sp`、`12.sp` 直接进参数。
        val spLiteral = Regex("""(\d+(?:\.\d+)?)\s*\.sp\b""")
        val offenders = mutableListOf<String>()
        tvDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val lines = file.readText().lines()
            lines.forEachIndexed { index, line ->
                // 跳过纯注释行（判据管代码，不管文档口径）。
                val trimmed = line.trimStart()
                if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) return@forEachIndexed
                spLiteral.findAll(line).forEach { match ->
                    val value = match.groupValues[1].toFloatOrNull() ?: return@forEach
                    if (value < 13f) {
                        offenders.add("${file.name}:${index + 1}: ${value}sp < 13sp — ${line.trim()}")
                    }
                }
            }
        }
        assertEquals("ui/tv 出现 <13sp 字号（裸 sp 绕过 token = FAIL）", emptyList<String>(), offenders)

        // 反例自测（§12 脏样本）：本判据必须抓得住 11sp 裸写法——对内置脏样本行跑同一匹配。
        val dirty = "val fake = TextStyle(fontSize = 11.sp, lineHeight = 16.sp)"
        val hits = spLiteral.findAll(dirty).mapNotNull { it.groupValues[1].toFloatOrNull() }.toList()
        assertTrue("闸门失效：脏样本 11sp/16sp 未被命中", hits.contains(11f) && hits.contains(16f))
        assertTrue("闸门失效：脏样本 11sp 未判为 <13", hits.any { it < 13f })
    }

    /**
     * 硬断言③：手机面零 diff。手机 Typography 正典 = `FanqieTheme.kt` 的 `FanqieTypography`
     * （增补二只动 TV 面）。钉法：手机面**本表定义过的槽位**逐值钉死（12..32sp 区间），
     * 未定义槽位落 Material3 默认（displayLarge 57sp 等）不参与区间——增补二若碰了手机面，
     * 这些值立刻漂。git diff 证明未碰手机面文件由报告另证。
     */
    @Test
    fun phoneTypographySurfaceUnchanged() {
        // FanqieTypography 定义过的槽位（FanqieTheme.kt，BUG-P1 修复后口径）：区间 12..32sp。
        val defined = listOf(
            FanqieTypography.headlineMedium, FanqieTypography.headlineSmall,
            FanqieTypography.titleLarge, FanqieTypography.titleMedium, FanqieTypography.titleSmall,
            FanqieTypography.bodyLarge, FanqieTypography.bodyMedium, FanqieTypography.bodySmall,
            FanqieTypography.labelLarge, FanqieTypography.labelMedium, FanqieTypography.labelSmall,
        )
        val sizes = defined.map { it.fontSize.value.roundToInt() }
        assertEquals("手机面最小字号漂移", 12, sizes.min())
        assertEquals("手机面最大字号漂移", 32, sizes.max())
        // 钉死本表被消费过的槽位（BUG-P1 headlineMedium=32/40 等），防止顺手改动。
        assertEquals(32, FanqieTypography.headlineMedium.fontSize.value.roundToInt())
        assertEquals(40, FanqieTypography.headlineMedium.lineHeight.value.roundToInt())
        assertEquals(16, FanqieTypography.bodyLarge.fontSize.value.roundToInt())
        assertEquals(14, FanqieTypography.labelLarge.fontSize.value.roundToInt())
        // TV 面与手机面此刻在 16/22 等档位重合是**巧合值**，两文件互不引用（单一定义源：
        // TV 走 TvType，手机走 FanqieTypography），此处只钉手机值不受 TV 改动牵连。
        assertEquals(18, TvType.Body.fontSize.value.roundToInt())
    }

    private fun repoRoot(): java.io.File {
        var dir: java.io.File = java.io.File(System.getProperty("user.dir")).absoluteFile
        repeat(4) {
            if (dir.resolve("settings.gradle.kts").exists()) return dir
            val parent = dir.parentFile ?: return@repeat
            dir = parent
        }
        error("repo root not found from ${System.getProperty("user.dir")}")
    }
}
