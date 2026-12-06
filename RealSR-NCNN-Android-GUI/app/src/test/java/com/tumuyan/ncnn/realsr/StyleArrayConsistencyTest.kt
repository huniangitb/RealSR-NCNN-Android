package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * COMMAND_0 与 style_array 的一致性回归测试。
 *
 * 二者是**按位置**一一对应的(见 CommandListManager 构造器: 第 i 个命令用
 * presetLabels[i] 作标签), 但一个在 Java 里、一个在 strings.xml 里, 编译期
 * 无法互相约束。历史上出过的两类问题:
 *  1. 加了命令忘记加标签 → 标签退化成命令指纹(commandFingerprint), 下拉里出现
 *     一长串命令文本; 或数组长度不一致导致后续标签整体错位。
 *  2. 模型换了原生倍率的文件、标签却留着 "(downsample)" → 主页倍率下拉把原生
 *     模型显示成降采样变体(本次 Real-ESRGAN 原生 x2 就是这一类)。
 *
 * 因此这里直接读源码文件校验, 而不是重复一遍数据:
 *  - 长度必须相等;
 *  - 若 `-m` 指向的文件名已内嵌该命令的 `-s N` 倍率(原生使用), 标签不得带
 *    "(downsample)"(那是只对"用更大倍率模型降采样得到小倍率"才成立的标注)。
 */
class StyleArrayConsistencyTest {

    /** Gradle 的 JVM 单测工作目录是模块目录(app/), 故用相对路径读源码。 */
    private val stringsXml = File("src/main/res/values/strings.xml")
    private val commandListJava =
        File("src/main/java/com/tumuyan/ncnn/realsr/CommandListManager.java")

    private fun styleArrayItems(): List<String> {
        assertTrue("找不到 $stringsXml (cwd=${File(".").absolutePath})", stringsXml.isFile)
        val xml = stringsXml.readText()
        val block = Regex(
            "<string-array name=\"style_array\">(.*?)</string-array>",
            RegexOption.DOT_MATCHES_ALL,
        ).find(xml)?.groupValues?.get(1) ?: error("strings.xml 里没有 style_array")
        return Regex("<item>(.*?)</item>").findAll(block).map { it.groupValues[1] }.toList()
    }

    private fun command0Entries(): List<String> {
        assertTrue("找不到 $commandListJava", commandListJava.isFile)
        val java = commandListJava.readText()
        val block = Regex(
            "COMMAND_0 = new String\\[\\] \\{(.*?)\\n    \\};",
            RegexOption.DOT_MATCHES_ALL,
        ).find(java)?.groupValues?.get(1) ?: error("CommandListManager.java 里没有 COMMAND_0")
        return Regex("\"(.*?)\",").findAll(block).map { it.groupValues[1] }.toList()
    }

    @Test
    fun styleArrayMatchesCommandCount() {
        val labels = styleArrayItems()
        val cmds = command0Entries()
        assertEquals(
            "COMMAND_0 有 ${cmds.size} 条, style_array 有 ${labels.size} 条; " +
                "两者必须等长, 否则标签会整体错位",
            cmds.size,
            labels.size,
        )
    }

    /** 原生使用(模型文件名内嵌的倍率 == -s)时, 标签不得标注为降采样。 */
    @Test
    fun nativeScaleUsesAreNotLabelledAsDownsample() {
        val labels = styleArrayItems()
        val cmds = command0Entries()
        val offenders = mutableListOf<String>()
        cmds.forEachIndexed { i, cmd ->
            val scale = Regex("\\s-s\\s+(\\d+)").find(cmd)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@forEachIndexed
            val model = Regex("-m\\s+(\\S+)").find(cmd)?.groupValues?.get(1) ?: return@forEachIndexed
            // 模型文件名里的 xN / Nx(如 x2.mnn / 4xNomos8kSC-x4.mnn)
            val fileScale = Regex("[xX](\\d+)").find(model)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@forEachIndexed
            if (fileScale == scale && labels.getOrNull(i)?.contains("(downsample)") == true) {
                offenders += "  [$i] ${labels[i]}  <-  $cmd"
            }
        }
        assertTrue(
            "以下命令用的是原生倍率模型, 标签却标成了降采样(主页倍率下拉会误显示):\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    /** 本次修复: real-esrgan 的 x2 必须走原生 x2plus 模型, x3 仍由 x4 降采样得到。 */
    @Test
    fun realEsrganX2UsesNativeModel() {
        val labels = styleArrayItems()
        val cmds = command0Entries()
        fun entry(label: String): Pair<String, String> {
            val i = labels.indexOf(label)
            assertTrue("style_array 里应有 $label", i >= 0)
            return label to cmds[i]
        }
        val (_, x2) = entry("real-esrgan-x2")
        assertTrue("x2 应使用原生 x2plus 模型: $x2", x2.contains("models-Real-ESRGAN/x2.mnn"))
        assertTrue("x2 的目标倍率应为 2: $x2", Regex("\\s-s\\s+2(\\s|$)").containsMatchIn(x2))

        val (_, x3) = entry("real-esrgan-x3(downsample)")
        assertTrue("x3 没有原生模型, 应由 x4 降采样: $x3", x3.contains("models-Real-ESRGAN/x4.mnn"))

        val (_, x4) = entry("real-esrgan-x4")
        assertTrue("x4 应使用原生 x4plus 模型: $x4", x4.contains("models-Real-ESRGAN/x4.mnn"))

        // 旧标签不应残留
        assertFalse(
            "real-esrgan-x2(downsample) 已被原生 x2 取代, 不应再出现",
            labels.contains("real-esrgan-x2(downsample)"),
        )
    }

    /**
     * 运行期验证: 用真实的 COMMAND_0 + style_array 造出 CommandListManager, 走一遍
     * `expandMnnsrDownsampleVariants` 的派生, 再看主页"放大倍率"下拉实际会拿到什么。
     * 期望 real-esrgan 恰好是 {x2, x3, x4}: x2 原生、x3 由 x4 降采样补齐、x4 原生。
     */
    @Test
    fun realEsrganScaleDropdownIsExactlyX2X3X4() {
        val labels = styleArrayItems().toTypedArray()
        // 空的自定义路径/命令/滤镜 => 构造过程不会触碰 android.util.Log
        val mgr = CommandListManager(labels, "", "", emptyArray(), emptyArray())
        val allLabels = mgr.getDisplayLabels(false)
        val allCmds = mgr.commandList
        val dims = allLabels.mapIndexed { i, l -> parseLabelDims(l, allCmds.getOrNull(i) ?: "") }

        val scales = dims.filter { it.first == "real-esrgan" }
            .map { it.second }.filter { it.isNotEmpty() }.distinct().sorted()
        assertEquals(
            "real-esrgan 的倍率下拉应恰好是 x2/x3/x4(派生后)",
            listOf("x2", "x3", "x4"),
            scales,
        )

        fun cmdFor(scale: String): String {
            val i = dims.indexOfFirst { it.first == "real-esrgan" && it.second == scale }
            assertTrue("real-esrgan 应有 $scale 档", i >= 0)
            return allCmds[i]
        }
        assertTrue("x2 应走原生 x2plus: ${cmdFor("x2")}", cmdFor("x2").contains("models-Real-ESRGAN/x2.mnn"))
        assertTrue("x3 无原生模型, 应走 x4 降采样: ${cmdFor("x3")}", cmdFor("x3").contains("models-Real-ESRGAN/x4.mnn"))
        assertTrue("x4 应走原生 x4plus: ${cmdFor("x4")}", cmdFor("x4").contains("models-Real-ESRGAN/x4.mnn"))

        // x2 必须是"原生"而非降采样(第三个维度为空), 否则主页会多出一个参数下拉
        val x2Params = dims.filter { it.first == "real-esrgan" && it.second == "x2" }.map { it.third }
        assertEquals("x2 不应带 (downsample) 参数", listOf(""), x2Params.distinct())
    }

    @Test
    fun anime4kPresetsExposeRepresentativeModelFamiliesAtBothScales() {
        val labels = styleArrayItems()
        val cmds = command0Entries()
        val animeEntries = cmds.mapIndexedNotNull { index, cmd ->
            if (!cmd.startsWith("./Anime4k ")) return@mapIndexedNotNull null
            val model = Regex("-m\\s+(\\S+)").find(cmd)?.groupValues?.get(1)
                ?: error("Anime4K command has no model: $cmd")
            val factor = Regex("-f\\s+(\\S+)").find(cmd)?.groupValues?.get(1)
                ?: error("Anime4K command has no factor: $cmd")
            Triple(model, factor, labels[index])
        }

        assertEquals(
            listOf(
                Triple("acnet-legacy-gan", "2", "Anime4k-x2-ACNet-Legacy-GAN"),
                Triple("acnet-legacy-gan", "4", "Anime4k-x4-ACNet-Legacy-GAN"),
                Triple("acnet-f8b8", "2", "Anime4k-x2-ACNet-F8B8"),
                Triple("acnet-f8b8", "4", "Anime4k-x4-ACNet-F8B8"),
                Triple("acnet-f8b8-hdn", "2", "Anime4k-x2-ACNet-F8B8-HDN"),
                Triple("acnet-f8b8-hdn", "4", "Anime4k-x4-ACNet-F8B8-HDN"),
                Triple("acnet-f8b8-box", "2", "Anime4k-x2-ACNet-F8B8-Box"),
                Triple("acnet-f8b8-box", "4", "Anime4k-x4-ACNet-F8B8-Box"),
                Triple("arnet-f8b8", "2", "Anime4k-x2-ARNet-F8B8"),
                Triple("arnet-f8b8", "4", "Anime4k-x4-ARNet-F8B8"),
                Triple("artcnn-c4f32", "2", "Anime4k-x2-ArtCNN-C4F32"),
                Triple("artcnn-c4f32", "4", "Anime4k-x4-ArtCNN-C4F32"),
                Triple("fsrcnnx-f8b4", "2", "Anime4k-x2-FSRCNNX-F8B4"),
                Triple("fsrcnnx-f8b4", "4", "Anime4k-x4-FSRCNNX-F8B4"),
            ),
            animeEntries,
        )
    }
}
