package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * mnnsr 公共参数注入的回归测试: 重点覆盖 -a 自动择优与 -A 探测余量的透传规则,
 * 以及"命令中已存在的参数不覆盖、不剥离"的自定义参数优先语义。
 */
class CommandParamsTest {

    private fun build(cmd: String, auto: Boolean, margin: Int): String =
        CommandParams.buildMnnsrCommand(
            cmd,
            CommandParams.MnnsrOptions(autoTile = auto, autoTileMargin = margin),
        )

    private val base = "./mnnsr-ncnn -i input.png -o output.png -m models-Real-ESRGAN/x4.mnn -s 4"

    /** 手动固定切块: 不注入 -a, 也不注入 -A。 */
    @Test
    fun manualTileInjectsNoProbeFlags() {
        val c = build(base, auto = false, margin = -1)
        assertFalse("manual mode must not inject -a: $c", Regex("\\s-a(\\s|$)").containsMatchIn(c))
        assertFalse("manual mode must not inject -A: $c", Regex("\\s-A(\\s|$)").containsMatchIn(c))
    }

    /** 自动择优 + 自适应余量(默认): 只注入 -a, 余量交给 CLI 默认(自适应)。 */
    @Test
    fun autoTileAdaptiveInjectsOnlyA() {
        val c = build(base, auto = true, margin = -1)
        assertTrue("auto mode must inject -a: $c", Regex("\\s-a(\\s|$)").containsMatchIn(c))
        assertFalse("adaptive margin must not inject -A: $c", Regex("\\s-A(\\s|$)").containsMatchIn(c))
    }

    /** 自动择优 + 固定余量档: -a 与 -A N 同时注入。 */
    @Test
    fun autoTileFixedMarginInjectsBoth() {
        for (m in 0..2) {
            val c = build(base, auto = true, margin = m)
            assertTrue("margin $m must inject -a: $c", Regex("\\s-a(\\s|$)").containsMatchIn(c))
            assertTrue("margin $m must inject -A $m: $c", c.contains(" -A $m"))
        }
    }

    /** 余量档在手动模式下无意义, 即使设置了也不注入。 */
    @Test
    fun marginIgnoredWithoutAutoTile() {
        val c = build(base, auto = false, margin = 2)
        assertFalse("margin without -a must be dropped: $c", Regex("\\s-A(\\s|$)").containsMatchIn(c))
    }

    /** 自定义参数优先: 命令里已有的 -a/-A 不重复注入、不覆盖。 */
    @Test
    fun customProbeFlagsAreNotOverridden() {
        val c = build("$base -a -A 2", auto = true, margin = 1)
        assertEquals("exactly one -a expected: $c", 1, Regex("\\s-a(\\s|$)").findAll(c).count())
        assertEquals("exactly one -A expected: $c", 1, Regex("\\s-A(\\s|$)").findAll(c).count())
        assertTrue("custom -A 2 must win: $c", c.contains(" -A 2"))
        assertFalse("custom -A 2 must not be overridden: $c", c.contains(" -A 1"))
    }

    /** 调优档位: OpenCL(3) 注入 -T/-u, Vulkan(7) 跳过; 不影响 -a/-A 透传。 */
    @Test
    fun tuneModeIsOpenClOnlyAndIndependentOfProbeFlags() {
        val opencl = CommandParams.buildMnnsrCommand(
            base,
            CommandParams.MnnsrOptions(
                mnnBackend = 3, tuneMode = CommandParams.TUNE_NORMAL, autoTile = true, autoTileMargin = 0,
            ),
        )
        assertTrue("NORMAL tuning must inject -T: $opencl", opencl.contains(" -T"))
        assertTrue("NORMAL tuning must inject -u 1: $opencl", opencl.contains(" -u 1"))
        assertTrue("probe flags must survive: $opencl", opencl.contains(" -a -A 0"))

        val vulkan = CommandParams.buildMnnsrCommand(
            base,
            CommandParams.MnnsrOptions(
                mnnBackend = 7, tuneMode = CommandParams.TUNE_WIDE, autoTile = true, autoTileMargin = 0,
            ),
        )
        assertFalse("Vulkan must not inject -T: $vulkan", Regex("\\s-T(\\s|$)").containsMatchIn(vulkan))
        assertTrue("probe flags must survive on Vulkan: $vulkan", vulkan.contains(" -a -A 0"))
    }

    /**
     * 产品默认档位 = FAST: 数据类默认值、字段默认值、重置逻辑都引用同一个常量,
     * 且默认构造的命令串必须真的带上 -T -u 2(默认关闭会让调优后的稳态收益白丢;
     * FAST 而不是 NORMAL 是因为首跑调优成本只有 1/5, 稳态只慢 2%)。
     */
    @Test
    fun defaultTuneModeIsFast() {
        assertEquals("product default must be FAST", 1, CommandParams.DEFAULT_TUNE_MODE)
        assertEquals(
            "MnnsrOptions must default to the shared constant",
            CommandParams.DEFAULT_TUNE_MODE,
            CommandParams.MnnsrOptions().tuneMode,
        )
        val c = CommandParams.buildMnnsrCommand(base, CommandParams.MnnsrOptions())
        assertTrue("default build must inject -T: $c", Regex("\\s-T(\\s|$)").containsMatchIn(c))
        assertTrue("default build must inject -u 2: $c", c.contains(" -u 2"))
    }

    @Test
    fun defaultTileModeUsesAutomaticProbe() {
        val options = CommandParams.MnnsrOptions()
        assertTrue("automatic tile selection must be the default", options.autoTile)
        val command = CommandParams.buildMnnsrCommand(base, options)
        assertTrue("default build must enable tile probe: $command", command.contains(" -a"))
    }

    /** 三个正档必须各自映射到不同的 -T/-u 组合(FAST/NORMAL/WIDE 不能互相吞掉)。 */
    @Test
    fun tuneLevelsMapToDistinctFlags() {
        fun build(mode: Int) =
            CommandParams.buildMnnsrCommand(base, CommandParams.MnnsrOptions(mnnBackend = 3, tuneMode = mode))
        assertTrue(build(CommandParams.TUNE_FAST).contains(" -T -u 2"))
        assertTrue(build(CommandParams.TUNE_NORMAL).contains(" -T -u 1"))
        val wide = build(CommandParams.TUNE_WIDE)
        assertTrue("WIDE is the CLI default: $wide", Regex("\\s-T(\\s|$)").containsMatchIn(wide))
        assertFalse("WIDE must not pin a level: $wide", Regex("\\s-u(\\s|$)").containsMatchIn(wide))
        val off = build(CommandParams.TUNE_OFF)
        assertFalse("OFF must not inject -T: $off", Regex("\\s-T(\\s|$)").containsMatchIn(off))
    }

    /**
     * 调优 flag 的可用性跟**命令里实际的 -b** 走, 不跟设置项:
     * 自定义命令自带 -b 7(Vulkan) 时设置项仍是 3, 旧逻辑会把 -T/-u 注入进 Vulkan 命令。
     */
    @Test
    fun tuneGateFollowsEffectiveBackend() {
        val customVulkan = CommandParams.buildMnnsrCommand(
            "$base -b 7",
            CommandParams.MnnsrOptions(mnnBackend = 3, tuneMode = CommandParams.TUNE_FAST),
        )
        assertFalse("custom -b 7 must not get -T: $customVulkan", Regex("\\s-T(\\s|$)").containsMatchIn(customVulkan))
        assertFalse("custom -b 7 must not get -u: $customVulkan", Regex("\\s-u(\\s|$)").containsMatchIn(customVulkan))

        val customOpencl = CommandParams.buildMnnsrCommand(
            "$base -b 3",
            CommandParams.MnnsrOptions(mnnBackend = 7, tuneMode = CommandParams.TUNE_FAST),
        )
        assertTrue("custom -b 3 must get -T: $customOpencl", Regex("\\s-T(\\s|$)").containsMatchIn(customOpencl))
        assertTrue("custom -b 3 must get -u 2: $customOpencl", customOpencl.contains(" -u 2"))

        // 粘连写法("-b7", getopt 合法)也必须解析出后端: hasFlag 已认粘连, 若取值解析不认,
        // 就会回落设置项(3) 而把 -T/-u 注进实际是 Vulkan 的命令。
        val gluedVulkan = CommandParams.buildMnnsrCommand(
            "$base -b7",
            CommandParams.MnnsrOptions(mnnBackend = 3, tuneMode = CommandParams.TUNE_FAST),
        )
        assertFalse("custom -b7 must not get -T: $gluedVulkan", Regex("\\s-T(\\s|$)").containsMatchIn(gluedVulkan))
        assertFalse("custom -b7 must not get -u: $gluedVulkan", Regex("\\s-u(\\s|$)").containsMatchIn(gluedVulkan))
    }

    /**
     * "已写"判定要认粘连写法: 用户手写 `-t128`(getopt 合法)时不能再追加 ` -t 256`,
     * 否则 getopt 后者胜出, 用户设置被静默丢弃。旧正则只认 `-t 128`。
     */
    @Test
    fun gluedFlagCountsAsCustom() {
        val c = CommandParams.buildMnnsrCommand(
            "$base -t128",
            CommandParams.MnnsrOptions(maxTileSize = 256),
        )
        assertEquals("must not append a second -t: $c", 1, Regex("(?:^|\\s)-t\\S*").findAll(c).count())
        assertTrue("user -t128 must survive: $c", c.contains("-t128"))
    }

    /** 多图导出附加算法名: models-<名>/ 约定取 <名>; 无约定取模型文件名; 中文名保留。 */
    @Test
    fun algorithmNameFromModelPath() {
        assertEquals(
            "Real-ESRGAN-anime",
            CommandParams.algorithmNameOf(
                "./mnnsr-ncnn -i input.png -o output.png -m models-Real-ESRGAN-anime/x4.mnn -s 2", "lbl",
            ),
        )
        assertEquals(
            "Real-ESRGAN",
            CommandParams.algorithmNameOf(
                "./mnnsr-ncnn -i input.png -o output.png -m models-Real-ESRGAN/x4.mnn -s 4", "lbl",
            ),
        )
        assertEquals(
            "upconv_7_photo",
            CommandParams.algorithmNameOf(
                "./mnnsr-ncnn -i input.png -o output.png " +
                    "-m /sdcard/10086/models-upconv_7_photo/upconv_7_anime_style_art_rgb-x2.mnn", "lbl",
            ),
        )
        assertEquals(
            "foo",
            CommandParams.algorithmNameOf("./mnnsr-ncnn -i input.png -o output.png -m foo.mnn", "lbl"),
        )
        assertEquals(
            "中文模型",
            CommandParams.algorithmNameOf("./mnnsr-ncnn -i input.png -o output.png -m models-中文模型/x4.mnn", "lbl"),
        )
    }

    /** 非模型路径的 -m(方法名)/无 -m 的命令回落到类名; 标签里的非法字符被替换。 */
    @Test
    fun algorithmNameFallsBackAndSanitizes() {
        // -m nearest 是插值方法名而不是模型路径: 用类名而不是裸的 "nearest"
        assertEquals(
            "Classical-nearest",
            CommandParams.algorithmNameOf("./resize-ncnn -i input.png -o output.png -m nearest -s 4", "lbl"),
        )
        assertEquals(
            "Anime4k-ACNet",
            CommandParams.algorithmNameOf("./Anime4k -i input.png -o output.png -m ACNet", "lbl"),
        )
        assertEquals(
            "Magick",
            CommandParams.algorithmNameOf("./magick input.png -resize 50% output.png", "lbl"),
        )
        // 自定义命令: 类名与模型都取不到 -> 用标签, 空格与斜杠替换为下划线
        assertEquals("my_model_v2", CommandParams.algorithmNameOf("./custom-tool -i input.png", "my model/v2"))
    }

    /**
     * 缩小插值 -I: 0=AREA 是 CLI 默认, **必须不注入**(否则默认路径命令串变化, 输出 md5 可能变);
     * 1/2 显式注入; 命令里已写的 -I 不覆盖。
     */
    @Test
    fun downscaleInterpOnlyInjectedWhenNonDefault() {
        val area = CommandParams.buildMnnsrCommand(base, CommandParams.MnnsrOptions(downscaleInterp = 0))
        assertFalse("AREA(默认) 不得注入 -I: $area", Regex("\\s-I(\\s|$)").containsMatchIn(area))

        val lanczos = CommandParams.buildMnnsrCommand(base, CommandParams.MnnsrOptions(downscaleInterp = 1))
        assertTrue("LANCZOS4 应注入 -I 1: $lanczos", lanczos.contains(" -I 1"))

        val cubic = CommandParams.buildMnnsrCommand(base, CommandParams.MnnsrOptions(downscaleInterp = 2))
        assertTrue("CUBIC 应注入 -I 2: $cubic", cubic.contains(" -I 2"))

        // 越界值(3/-1)不注入, 避免把非法值传给 CLI
        val invalid = CommandParams.buildMnnsrCommand(base, CommandParams.MnnsrOptions(downscaleInterp = 3))
        assertFalse("越界值不得注入 -I: $invalid", Regex("\\s-I(\\s|$)").containsMatchIn(invalid))

        // 自定义参数优先: 命令里已有 -I 1 时, downscaleInterp=2 不覆盖
        val custom = CommandParams.buildMnnsrCommand(
            "$base -I 1",
            CommandParams.MnnsrOptions(downscaleInterp = 2),
        )
        assertEquals("只应有一个 -I: $custom", 1, Regex("\\s-I(\\s|$)").findAll(custom).count())
        assertTrue("自定义 -I 1 必须保留: $custom", custom.contains(" -I 1"))
        assertFalse("不得改写成 -I 2: $custom", custom.contains(" -I 2"))
    }

    /** 接缝混合 -B: 1=交叉溶解是 CLI 默认(不注入), 只有显式 0(硬拼)才注入。 */
    @Test
    fun blendModeOnlyInjectedForHardSeam() {
        val blend = CommandParams.buildMnnsrCommand(base, CommandParams.MnnsrOptions(blendMode = 1))
        assertFalse("默认混合不得注入 -B: $blend", Regex("\\s-B(\\s|$)").containsMatchIn(blend))

        val hard = CommandParams.buildMnnsrCommand(base, CommandParams.MnnsrOptions(blendMode = 0))
        assertTrue("硬拼应注入 -B 0: $hard", hard.contains(" -B 0"))

        // 自定义 -B 0 已存在时不重复注入
        val custom = CommandParams.buildMnnsrCommand("$base -B 0", CommandParams.MnnsrOptions(blendMode = 0))
        assertEquals("只应有一个 -B: $custom", 1, Regex("\\s-B(\\s|$)").findAll(custom).count())
    }
}
