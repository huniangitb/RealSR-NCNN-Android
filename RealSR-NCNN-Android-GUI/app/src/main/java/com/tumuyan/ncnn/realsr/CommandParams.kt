package com.tumuyan.ncnn.realsr

/**
 * 命令参数注入的统一入口, 单图运行(MainActivity)与基准测试共用同一套规则,
 * 避免注入逻辑分散在多处导致行为不一致(历史上曾因拷贝分叉出现 -p/-P 混用)。
 */
object CommandParams {

    /**
     * 调优档位取值。**值即语义, 只能追加不能改序**: 旧版本 sp 里 1=NORMAL、2=WIDE,
     * 为让"显式选了 WIDE"的用户不被静默换档, WIDE 保持 2, 腾出 1 给新的默认档 FAST
     * (旧值 1=NORMAL 的用户变成 FAST, 与其本来就能接受的"调优已开"预期一致)。
     */
    const val TUNE_OFF = 0       // 不注入 -T/-u(CLI 侧跳过调优)
    const val TUNE_FAST = 1      // -T -u 2: 只调热算子, 首跑调优约 1/5 成本
    const val TUNE_WIDE = 2      // -T: CLI 默认档 WIDE(历史值, 首跑最慢)
    const val TUNE_NORMAL = 3    // -T -u 1: 有界搜索

    /**
     * GPU 算子调优档位的产品默认值(FAST)。真机 8 Gen 3 / Adreno 750, 800x600 输入 +
     * x4 模型 + -s 2 + tile 256, 每个档位跑 4 次(首跑含调优):
     *  - 关闭:    43.2 / 40.5 / 40.5 / 40.4(无调优, 每块 1.87s)
     *  - FAST:    30.4 / 27.8 / 28.0 / 28.2(首跑调优 3.2s, 稳态每块 1.28s)
     *  - NORMAL:  42.9 / 27.4 / 27.6 / 27.3(首跑调优 16.7s, 稳态最快)
     * FAST 相对 NORMAL: 首跑省 12.5s, 稳态只慢 0.6s(2%), 累计约 20 次以上才被反超 ——
     * 手机端单次/少量图片的场景下 FAST 明显更划算, 且输出与 NORMAL 逐字节相同。
     * 全局只有这一处定义, 其余 sp 默认值/字段默认/重置逻辑都引用它(避免六处硬编码漂移)。
     */
    const val DEFAULT_TUNE_MODE = TUNE_FAST

    /** mnnsr 参数注入所需的 GUI 设置快照(调用方从 SharedPreferences/界面状态填充) */
    data class MnnsrOptions(
        val mnnBackend: Int = 3,
        val maxTileSize: Int = 256,
        val decensor: Boolean = false,
        val loadOpt: Int = 0,
        /**
         * GPU 算子调优档位(全局设置, 对所有 mnnsr 模型生效), 取值见 TUNE_* 常量:
         *  [TUNE_OFF] 关闭 / [TUNE_FAST] -T -u 2(**默认**) / [TUNE_NORMAL] -T -u 1 /
         *  [TUNE_WIDE] -T(首跑调优时间远超 NORMAL, 收益不明显)。
         * 仅 OpenCL 有效; Vulkan 后端(-b 7)调优不可用, buildMnnsrCommand 直接跳过注入。
         * 默认值见 [DEFAULT_TUNE_MODE]。
         */
        val tuneMode: Int = DEFAULT_TUNE_MODE,
        /**
         * 最大切块自动择优(默认 false=手动固定用 maxTileSize, 保守)。
         * true 时注入 -a 自动探测最大可用 tile(结果缓存 <model>.tile<backend>, 首跑有探测成本)。
         * -t 仍同时注入作为探测失败/无缓存时的回落值。
         */
        val autoTile: Boolean = false,
        /**
         * 自动择优的显存余量档(仅 autoTile=true 时透传 CLI -A):
         *  -1 = 自适应(默认, 不注入 -A; 探测水位贴近单次分配上限 10% 内才扣 1 档);
         *   0 = 不扣余量(信任探测值, 注入 -A 0);
         *  N>0 = 固定扣 N 档(注入 -A N)。
         * 自适应默认已真机验收; 个别机型探测值不稳/偶发 CL 分配失败时加大档数换稳健性。
         */
        val autoTileMargin: Int = -1,
        /**
         * 缩小插值核(CLI `-I`), 仅在"模型输出倍率 > 目标倍率"(`interp_scale < 1`, 如 x4 模型
         * 配 `-s 2`)时生效, 放大恒用 CUBIC:
         *  0 = AREA(默认, 精确 2×2 面积平均, 混叠最小) / 1 = LANCZOS4(更锐, 高对比边缘易振铃)
         *  / 2 = CUBIC。
         * **只在非 0 时注入**, 保证默认路径的命令串与历史逐字节一致(输出 md5 不变)。
         */
        val downscaleInterp: Int = 0,
        /**
         * 接缝混合模式(CLI `-B`): 0 = 硬拼 / 1 = 交叉溶解(CLI 默认)。
         * 目前只保留参数位: GUI 暂无入口(避免影响已验证的接缝行为), 只有调用方显式传 0
         * 才会注入 `-B 0`; 传 1(默认)不注入, 命令串与历史一致。
         */
        val blendMode: Int = 1,
    )

    /** 从命令中提取人类可读的模型名(用于日志/完成摘要显示) */
    fun extractModelName(cmd: String): String {
        if (cmd.matches(".+\\s-m(\\s+)\\S*models-.+".toRegex())) {
            return cmd.replaceFirst(".+\\s-m(\\s+)\\S*models-(\\S+).*".toRegex(), "$2")
        } else if (cmd.startsWith("./Anime4k")) {
            val m = Regex(".+\\s-m\\s+(\\S+).*").find(cmd)?.groupValues?.get(1)
            return if (m != null) "Anime4k-$m" else "Anime4k"
        } else if (cmd.startsWith("./realcugan-ncnn")) {
            return "Real-CUGAN"
        } else if (cmd.matches(".+\\s-m(\\s+)(bicubic|bilinear|nearest|avir|de-nearest).*".toRegex())) {
            return cmd.replaceFirst(".+\\s-m(\\s+)(bicubic|bilinear|nearest|lancir|avir|de-nearest).*".toRegex(), "Classical-$2")
        } else if (cmd.startsWith("./magick input")) {
            return "Magick"
        } else if (cmd.startsWith("./resize-ncnn")) {
            return "Resize"
        }
        return ""
    }

    /**
     * 多图导出文件名里附加的"算法名称"(纯函数, 见 CommandParamsTest):
     *  - `-m` 指向模型文件(含 `/` 或 .mnn/.bin/.param/.onnx 后缀)时, 取 `models-<名>/` 约定的
     *    `<名>`(如 `models-Real-ESRGAN-anime/x4.mnn` → `Real-ESRGAN-anime`); 无该约定时取模型文件名;
     *  - 其余情况(经典插值的 `-m nearest`、Anime4k 的 `-m ACNet`、无 `-m` 的 magick 等)
     *    交给 [extractModelName], 拼成 `Classical-nearest` / `Anime4k-ACNet` / `Magick`;
     *  - 再兜底到命令标签。
     * 只替换文件名非法字符(路径分隔符、通配符、空白), 保留中文等 Unicode。
     */
    fun algorithmNameOf(cmd: String, label: String): String {
        // -m 的路径可能被 shellQuote 加了单引号(自定义模型目录含空格), 解析时先去掉
        val arg = (Regex("-m\\s+(\\S+)").find(cmd)?.groupValues?.get(1) ?: "")
            .removeSurrounding("'")
        val isModelPath = arg.contains('/') ||
            Regex("\\.(mnn|bin|param|onnx)$", RegexOption.IGNORE_CASE).containsMatchIn(arg)
        val raw = if (!isModelPath) {
            extractModelName(cmd).ifEmpty { label }
        } else {
            val dir = arg.trimEnd('/').substringBeforeLast('/', "")
            if (dir.contains("models-")) dir.substringAfterLast("models-")
            else arg.substringAfterLast('/').substringBeforeLast('.')
        }
        return raw.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_')
    }

    /**
     * 命令中是否已带某单字母 flag。自定义参数优先: 已存在一律不覆盖、不剥离。
     *
     * 左边界: 串首或空白(避免把 `--tune` 里的 `-t` 当 flag);
     * 右边界: 空白/串尾/= 或**紧跟取值**(`-t128`、`-b3`、`-A-1`)。旧实现只认 `-t 128`,
     * 于是用户手写的 `-t128` 会被判定为"没写", 又被追加一个 ` -t 256` —— getopt 后者胜出,
     * 用户的设置被静默丢弃。
     */
    private fun hasFlag(cmd: CharSequence, flag: String): Boolean =
        Regex("(?:^|\\s)" + Regex.escape(flag) + "(?:\\s|=|$|[0-9.+-])").containsMatchIn(cmd)

    /**
     * 统一为 mnnsr 命令注入公共参数(与 CLI/JNI 解析对齐):
     *  -b 后端、-t 最大切块、-l 切块加载优化、-d 去马赛克、-T/-u GPU 调优档位、-a 自动择优、-A 探测余量、
     *  -I 缩小插值(非 0 才注入)、-B 接缝混合(非默认 1 才注入)。
     * 自定义参数优先: 命令中已存在的参数一律不覆盖、不剥离(例如 tuneMode=0 不剥离自定义 -T,
     * tuneMode=2 不剥离自定义 -u 1)。
     * tuneMode 见 TUNE_* 常量: OFF 不注入 / FAST 注入 -T -u 2(默认) / NORMAL 注入 -T -u 1 /
     * WIDE 注入 -T。全局设置, 对所有 mnnsr 模型生效, 仅 OpenCL 下注入,
     * Vulkan 后端(-b 7)调优不可用, 直接跳过调优注入。
     * 所有 mnnsr 调用点统一走此函数。
     */
    fun buildMnnsrCommand(cmd: String, o: MnnsrOptions): String {
        val b = StringBuilder(cmd)
        if (!hasFlag(b, "-b")) b.append(" -b ").append(o.mnnBackend)
        if (o.decensor && !hasFlag(b, "-d")) b.append(" -d 0")
        if (o.maxTileSize > 0 && !hasFlag(b, "-t")) b.append(" -t ").append(o.maxTileSize)
        if (!hasFlag(b, "-l")) b.append(" -l ").append(o.loadOpt)
        // Vulkan 下调优不可用: 不注入 -T/-u(自定义参数不受影响, 见上)。
        // 判定用**命令里实际生效的 -b**(上面已保证存在), 而不是设置项: 自定义命令可能自带
        // -b 7 而与设置分叉, 按设置项判定会把调优参数注入进 Vulkan 命令。
        // 取值解析要同时认 "-b 7" 与粘连的 "-b7"(hasFlag 已认粘连写法, 两者必须一致,
        // 否则粘连命令会走到"含 -b 但解析不出值"的分支, 回落设置项又把调优注进 Vulkan)。
        val effectiveBackend = Regex("(?:^|\\s)-b\\s*(\\S+)").find(b)?.groupValues?.get(1)
            ?.toIntOrNull() ?: o.mnnBackend
        if (effectiveBackend != 7) {
            when (o.tuneMode) {
                TUNE_FAST -> {
                    if (!hasFlag(b, "-T")) b.append(" -T")
                    if (!hasFlag(b, "-u")) b.append(" -u 2")   // FAST: 只调热算子
                }
                TUNE_NORMAL -> {
                    if (!hasFlag(b, "-T")) b.append(" -T")
                    if (!hasFlag(b, "-u")) b.append(" -u 1")   // NORMAL: 有界搜索
                }
                TUNE_WIDE -> if (!hasFlag(b, "-T")) b.append(" -T")   // WIDE: CLI 默认级别
            }
        }
        if (o.autoTile && !hasFlag(b, "-a")) b.append(" -a")   // 自动择优(需用户手动开启)
        // 余量仅在自动择优下有意义: 默认 -1=自适应(不注入, 用 CLI 默认), >=0 固定档位透传
        if (o.autoTile && o.autoTileMargin >= 0 && !hasFlag(b, "-A"))
            b.append(" -A ").append(o.autoTileMargin)
        // 缩小插值 -I: 0=AREA 是 CLI 默认, 不注入以保持历史命令串/输出 md5 不变
        if (o.downscaleInterp in 1..2 && !hasFlag(b, "-I"))
            b.append(" -I ").append(o.downscaleInterp)
        // 接缝混合 -B: 1=交叉溶解是 CLI 默认, 不注入; 仅显式 0(硬拼)时注入
        if (o.blendMode == 0 && !hasFlag(b, "-B"))
            b.append(" -B 0")
        return b.toString()
    }

    /**
     * 通用参数注入: mnnsr → buildMnnsrCommand; 其他 ncnn CLI → -t 切块/-g 强制 CPU;
     * Anime4k → -p cpu/opencl 跟随 useCPU。其余命令原样返回。
     */
    fun injectParams(
        baseCommand: String,
        tileSize: Int,
        useCPU: Boolean,
        mnnsr: MnnsrOptions?,
    ): String {
        return when {
            baseCommand.matches("./(realcugan|mnnsr)-ncnn.+".toRegex()) -> {
                if (baseCommand.startsWith("./mnnsr") && mnnsr != null) {
                    buildMnnsrCommand(baseCommand, mnnsr)
                } else {
                    buildString {
                        append(baseCommand)
                        if (tileSize > 0 && !hasFlag(baseCommand, "-t"))
                            append(" -t ").append(tileSize)
                        if (useCPU && !hasFlag(baseCommand, "-g"))
                            append(" -g -1")
                    }
                }
            }
            baseCommand.startsWith("./Anime4k") -> {
                // Anime4KCPP v3.2.0：处理器由 -p 参数控制，跟随 GUI 的 useCPU 设置
                val proc = if (useCPU) "cpu" else "opencl"
                if (baseCommand.contains(" -p ")) {
                    baseCommand.replace(Regex("\\s-p\\s+\\S+"), " -p $proc")
                } else {
                    baseCommand + " -p " + proc
                }
            }
            else -> baseCommand
        }
    }
}
