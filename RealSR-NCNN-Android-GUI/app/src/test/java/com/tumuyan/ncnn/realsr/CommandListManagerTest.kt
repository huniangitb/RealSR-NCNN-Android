package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * extraCommand(设置页"在命令列表中添加命令")的回归测试。
 *
 * 历史缺陷(审查 crosscut.md P1-1): buildExtraCommands 只把每行写进**标签**数组, 从不写进
 * **命令**数组, 于是 ① 命令永远不出现在下拉里, 多出的标签还会被 getFilteredLabels 按
 * commandList.length 截断丢弃; ② 即使出现, 下标也已错位(选中 A 执行 B)。
 * 这里直接构造 CommandListManager, 断言"命令与标签成对出现, 且能取到命令原文"。
 *
 * 注: extraPath 与两个滤镜数组都传空, 构造过程就不会触碰 android.util.Log
 * (本项目单测没有 returnDefaultValues, 调 Log 会抛 "not mocked")。
 */
class CommandListManagerTest {

    /** 与 StyleArrayConsistencyTest 相同: Gradle 单测的工作目录是模块目录(app/)。 */
    private val stringsXml = File("src/main/res/values/strings.xml")

    private fun presetLabels(): Array<String> {
        assertTrue("找不到 $stringsXml (cwd=${File(".").absolutePath})", stringsXml.isFile)
        val xml = stringsXml.readText()
        val block = Regex(
            "<string-array name=\"style_array\">(.*?)</string-array>",
            RegexOption.DOT_MATCHES_ALL,
        ).find(xml)?.groupValues?.get(1) ?: error("strings.xml 里没有 style_array")
        return Regex("<item>(.*?)</item>").findAll(block).map { it.groupValues[1] }.toList().toTypedArray()
    }

    private fun manager(extraCommand: String): CommandListManager =
        CommandListManager(presetLabels(), "", extraCommand, emptyArray(), emptyArray())

    /** 自定义命令用 -s 2(不触发降采样派生), 便于断言"两行 → 恰好两条"。 */
    private val customMnnsr = "./mnnsr-ncnn -i input.png -o output.png  -m models-MNN/custom-x2.mnn -s 2"
    private val customResize = "./resize-ncnn -i input.png -o output.png  -m nearest -s 8"
    private val extraTwoLines = "$customMnnsr\n$customResize"

    @Test
    fun labelsAndCommandsStayPaired() {
        val mgr = manager(extraTwoLines)
        assertEquals(
            "标签数与命令数必须相等(否则 getFilteredLabels 会截断/错位)",
            mgr.commandList.size,
            mgr.defaultLabels.size,
        )
        assertTrue("不应出现空标签", mgr.defaultLabels.none { it.isBlank() })
        assertTrue("不应出现空命令", mgr.commandList.none { it.isBlank() })
    }

    @Test
    fun extraCommandLinesBecomeRealCommands() {
        val mgr = manager(extraTwoLines)
        val cmds = mgr.commandList.toList()

        assertTrue("第一行 extraCommand 应成为可执行命令: $cmds", cmds.contains(customMnnsr))
        assertTrue("第二行 extraCommand 应成为可执行命令: $cmds", cmds.contains(customResize))

        // 三条取命令的入口都必须能拿到它
        val idx = mgr.commandList.indexOf(customResize)
        assertTrue("下标应有效", idx >= 0)
        assertEquals(customResize, mgr.getCommandAt(idx))
        assertTrue(mgr.getFilteredCommands(emptySet<String>()).toList().contains(customResize))

        // 标签是指纹(去掉 -i/-o), 不是整串命令
        val label = mgr.defaultLabels[idx]
        assertEquals(CommandListManager.commandFingerprint(customResize), label)
        assertFalse("标签不应再带输入输出路径: $label", label.contains("input.png"))
    }

    @Test
    fun blankLinesAreSkipped() {
        val messy = "\n  \n\t$customMnnsr\r\n\n$customResize\n   \n"
        val mgr = manager(messy)
        val clean = manager(extraTwoLines)
        assertEquals(
            "空行/缩进/CRLF 不应产生多余命令",
            clean.commandList.size,
            mgr.commandList.size,
        )
        assertTrue("不应出现空命令", mgr.commandList.none { it.isBlank() })
        assertTrue("不应出现空标签", mgr.defaultLabels.none { it.isBlank() })
        assertTrue(mgr.commandList.toList().contains(customMnnsr))
        assertTrue(mgr.commandList.toList().contains(customResize))
    }

    @Test
    fun emptyOrWhitespaceExtraCommandAddsNothing() {
        val none = manager("").commandList.size
        assertEquals("纯空白 extraCommand 不应增加命令", none, manager("   ").commandList.size)
        assertEquals("纯换行 extraCommand 不应增加命令", none, manager("\n\n  \n").commandList.size)
        assertEquals(
            "两行 extraCommand 应恰好增加两条(-s 2 不触发降采样派生)",
            none + 2,
            manager(extraTwoLines).commandList.size,
        )
    }

    @Test
    fun extraCommandSurvivesDownsampleExpansion() {
        // -s 4 的自定义命令会派生 -s 2/-s 3 变体, 原始命令必须仍在且下标不错位
        val x4 = "./mnnsr-ncnn -i input.png -o output.png  -m models-MNN/custom-x4.mnn -s 4"
        val mgr = manager(x4)
        val cmds = mgr.commandList.toList()
        assertEquals("派生后标签与命令仍须成对", mgr.commandList.size, mgr.defaultLabels.size)
        assertTrue("原始自定义命令必须保留: $cmds", cmds.contains(x4))
        assertTrue(
            "应派生 -s 2 变体(降采样补齐): $cmds",
            cmds.any { it.contains("models-MNN/custom-x4.mnn") && it.contains(" -s 2") },
        )
        val idx = mgr.commandList.indexOf(x4)
        assertEquals(CommandListManager.commandFingerprint(x4), mgr.defaultLabels[idx])
    }

    @Test
    fun programDetectionUsesLocaleIndependentCaseFolding() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(
                CommandListManager.PROGRAM_ANIME4K,
                CommandListManager.getProgramType("./Anime4k -i input.png -o output.png"),
            )
        } finally {
            Locale.setDefault(previousLocale)
        }
    }
}
