package com.tumuyan.ncnn.realsr

/**
 * 命令参数注入的统一入口, 单图运行(MainActivity)与基准测试共用同一套规则,
 * 避免注入逻辑分散在多处导致行为不一致(历史上曾因拷贝分叉出现 -p/-P 混用)。
 */
object CommandParams {

    /** mnnsr 参数注入所需的 GUI 设置快照(调用方从 SharedPreferences/界面状态填充) */
    data class MnnsrOptions(
        val mnnBackend: Int = 3,
        val maxTileSize: Int = 256,
        val decensor: Boolean = false,
        val loadOpt: Int = 0,
        /**
         * GPU 算子调优档位(全局设置, 对所有 mnnsr 模型生效):
         *  0 = 关闭(默认, 跳过调优首跑快); 1 = 普通档(-T -u 1 NORMAL); 2 = 最高档(-T WIDE)。
         * 仅 OpenCL 有效; Vulkan 后端(-b 7)调优不可用, buildMnnsrCommand 直接跳过注入。
         */
        val tuneMode: Int = 0,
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
        val arg = Regex("-m\\s+(\\S+)").find(cmd)?.groupValues?.get(1) ?: ""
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

    /** 命令中是否已带某单字母 flag(右边界为空白或串尾, 避免 -T 误命中 -Txxx)。自定义参数优先: 已存在一律不覆盖、不剥离。 */
    private fun hasFlag(cmd: CharSequence, flag: String): Boolean =
        Regex("\\s$flag(\\s|$)").containsMatchIn(cmd)

    /**
     * 统一为 mnnsr 命令注入公共参数(与 CLI/JNI 解析对齐):
     *  -b 后端、-t 最大切块、-l 切块加载优化、-d 去马赛克、-T/-u GPU 调优档位、-a 自动择优、-A 探测余量、
     *  -I 缩小插值(非 0 才注入)、-B 接缝混合(非默认 1 才注入)。
     * 自定义参数优先: 命令中已存在的参数一律不覆盖、不剥离(例如 tuneMode=0 不剥离自定义 -T,
     * tuneMode=2 不剥离自定义 -u 1)。
     * tuneMode: 0=关闭(默认, 不注入调优参数); 1=普通档(-T -u 1 NORMAL);
     * 2=最高档(-T WIDE)。全局设置, 对所有 mnnsr 模型生效, 仅 OpenCL 下注入,
     * Vulkan 后端(-b 7)调优不可用, 直接跳过调优注入。
     * 所有 mnnsr 调用点统一走此函数。
     */
    fun buildMnnsrCommand(cmd: String, o: MnnsrOptions): String {
        val b = StringBuilder(cmd)
        if (!hasFlag(b, "-b")) b.append(" -b ").append(o.mnnBackend)
        if (o.decensor && !hasFlag(b, "-d")) b.append(" -d 0")
        if (o.maxTileSize > 0 && !hasFlag(b, "-t")) b.append(" -t ").append(o.maxTileSize)
        if (!hasFlag(b, "-l")) b.append(" -l ").append(o.loadOpt)
        // Vulkan 下调优不可用: 禁用该路径调用, 不注入 -T/-u(自定义参数不受影响, 见上)。
        if (o.mnnBackend != 7) {
            when (o.tuneMode) {
                1 -> {
                    if (!hasFlag(b, "-T")) b.append(" -T")
                    if (!hasFlag(b, "-u")) b.append(" -u 1")   // NORMAL 档
                }
                2 -> if (!hasFlag(b, "-T")) b.append(" -T")     // WIDE 档(CLI 默认级别)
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
            baseCommand.matches("./(realsr|srmd|realcugan|mnnsr)-ncnn.+".toRegex()) -> {
                if (baseCommand.startsWith("./mnnsr") && mnnsr != null) {
                    buildMnnsrCommand(baseCommand, mnnsr)
                } else {
                    buildString {
                        append(baseCommand)
                        if (tileSize > 0 && !hasFlag(baseCommand, "-t"))
                            append(" -t ").append(tileSize)
                        if (useCPU && !baseCommand.startsWith("./srmd") && !hasFlag(baseCommand, "-g"))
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
