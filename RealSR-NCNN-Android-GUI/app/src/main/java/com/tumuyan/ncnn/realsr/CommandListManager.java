package com.tumuyan.ncnn.realsr;

import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 管理命令列表和标签列表的生成，以及自定义标签的映射。
 * 被 MainActivity、SettingActivity、LabelEditorActivity 共用。
 */
public class CommandListManager {

    public static final String PROGRAM_REALSR = "realsr";
    public static final String PROGRAM_SRMD = "srmd";
    public static final String PROGRAM_REALCUGAN = "realcugan";
    public static final String PROGRAM_MNNSR = "mnnsr";
    public static final String PROGRAM_RESIZE = "resize";
    public static final String PROGRAM_MAGICK = "magick";
    public static final String PROGRAM_ANIME4K = "anime4k";

    public static final String[] ALL_PROGRAMS = {
            PROGRAM_REALSR, PROGRAM_SRMD, PROGRAM_REALCUGAN,
            PROGRAM_MNNSR, PROGRAM_RESIZE, PROGRAM_MAGICK, PROGRAM_ANIME4K
    };

    public static final String[] COMMAND_0 = new String[] {
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGAN-anime/x4.mnn -s 4 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGAN/x4.mnn -s 4 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGAN/x4.mnn -s 2 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGAN/x4.mnn -s 3 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-RealeSR-general-v3/x4.mnn -s 4 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-RealeSR-general-v3/x4.mnn -s 2 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-RealeSR-general-v3/x4.mnn -s 3 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGANv3-anime/x4.mnn -s 2 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGANv3-anime/x4.mnn -s 3 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGANv3-anime/x4.mnn -s 4 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGANv2-anime/x2.mnn -s 2 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGANv2-anime/x4.mnn -s 4 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-MNN/ESRGAN-MoeSR-jp_Illustration-x4.mnn -s 4",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-MNN/ESRGAN-MoeSR-jp_Illustration-x4.mnn -s 2",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-MNN/ESRGAN-MoeSR-jp_Illustration-x4.mnn -s 3",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-ESRGAN-Nomos8kSC/x4.mnn -s 4 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-ESRGAN-Nomos8kSC/x4.mnn -s 2 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-ESRGAN-Nomos8kSC/x4.mnn -s 3 -P 10",
            "./mnnsr-ncnn -i input.png -o output.png  -m models-Real-ESRGAN-SourceBook/x2.mnn -s 2 -P 10",
            "./realcugan-ncnn -i input.png -o output.png  -m models-nose -s 2  -n 0",
            "./realcugan-ncnn -i input.png -o output.png  -m models-se -s 2  -n -1",
            "./realcugan-ncnn -i input.png -o output.png  -m models-se -s 2  -n 0",
            "./realcugan-ncnn -i input.png -o output.png  -m models-se -s 2  -n 1",
            "./realcugan-ncnn -i input.png -o output.png  -m models-se -s 2  -n 2",
            "./realcugan-ncnn -i input.png -o output.png  -m models-se -s 2  -n 3",
            "./realcugan-ncnn -i input.png -o output.png  -m models-se -s 4  -n -1",
            "./realcugan-ncnn -i input.png -o output.png  -m models-se -s 4  -n 0",
            "./realcugan-ncnn -i input.png -o output.png  -m models-se -s 4  -n 3",
            "./realcugan-ncnn -i input.png -o output.png  -m models-pro -s 2  -n -1",
            "./realcugan-ncnn -i input.png -o output.png  -m models-pro -s 2  -n 0",
            "./realcugan-ncnn -i input.png -o output.png  -m models-pro -s 2  -n 3",
            "./realcugan-ncnn -i input.png -o output.png  -m models-pro -s 3  -n -1",
            "./realcugan-ncnn -i input.png -o output.png  -m models-pro -s 3  -n 0",
            "./realcugan-ncnn -i input.png -o output.png  -m models-pro -s 3  -n 3",
            "./Anime4k -i input.png -o output.png -m acnet-legacy-gan -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m acnet-legacy-gan -p auto -f 4",
            "./Anime4k -i input.png -o output.png -m acnet-f8b4 -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m acnet-f8b4 -p auto -f 4",
            "./Anime4k -i input.png -o output.png -m acnet-f8b8 -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m acnet-f8b8 -p auto -f 4",
            "./Anime4k -i input.png -o output.png -m acnet-f8b8-hdn -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m acnet-f8b8-hdn -p auto -f 4",
            "./Anime4k -i input.png -o output.png -m acnet-f8b8-box -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m acnet-f8b8-box -p auto -f 4",
            "./Anime4k -i input.png -o output.png -m arnet-f8b8 -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m arnet-f8b8 -p auto -f 4",
            "./Anime4k -i input.png -o output.png -m arnet-f8b16 -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m arnet-f8b16 -p auto -f 4",
            "./Anime4k -i input.png -o output.png -m artcnn-c4f32 -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m artcnn-c4f32 -p auto -f 4",
            "./Anime4k -i input.png -o output.png -m fsrcnnx-f8b4 -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m fsrcnnx-f8b4 -p auto -f 4",
            "./Anime4k -i input.png -o output.png -m fsrcnnx-f16b4 -p auto -f 2",
            "./Anime4k -i input.png -o output.png -m fsrcnnx-f16b4 -p auto -f 4",
    };

    /** 所有命令（COMMAND_0 + 动态生成的命令） */
    public final String[] commandList;
    /** 所有默认标签（presetLabels + 动态生成的标签） */
    public final String[] defaultLabels;

    /** ImageMagick 支持的滤镜白名单(小写存储, 比较时大小写不敏感), 用于过滤设备上残留的无效滤镜名(如 anczos) */
    private static final Set<String> VALID_MAGICK_FILTERS = new HashSet<>(Arrays.asList(
            "box", "cubic", "catrom", "gaussian", "hamming", "hann", "hermite", "jinc",
            "lanczos", "lanczos2", "lanczos2sharp", "lanczosradius", "lanczoss harp".replace(" ", ""),
            "lagrange", "mitchell", "parzen", "point", "quadratic", "robidoux",
            "robidouxsharp", "sinc", "sincfast", "spline", "triangle", "blackman"
    ));

    private Map<String, String> customLabelMap = new HashMap<>();

    /**
     * 构建完整的命令列表和标签列表。
     *
     * @param presetLabels   内置命令的默认标签数组（来自 R.array.style_array），长度必须与 COMMAND_0 一致
     * @param extraPath      自定义模型路径
     * @param extraCommand   用户预设命令
     * @param classicalFilters 经典插值算法列表
     * @param magickFilters  Magick算法列表
     */
    public CommandListManager(String[] presetLabels, String extraPath, String extraCommand,
                              String[] classicalFilters, String[] magickFilters) {
        List<String> extraCmdList = new ArrayList<>();
        List<String> extraCmdLabels = buildExtraCommands(extraPath, extraCommand,
                classicalFilters, sanitizeMagickFilters(magickFilters), extraCmdList);

        int l = COMMAND_0.length;
        List<String> allCmds = new ArrayList<>(Arrays.asList(COMMAND_0));
        allCmds.addAll(extraCmdList);

        List<String> allLabels = new ArrayList<>(l + extraCmdLabels.size());
        // 安全处理：presetLabels 可能与 COMMAND_0 长度不一致（版本更新时）
        for (int i = 0; i < l; i++) {
            if (i < presetLabels.length) allLabels.add(presetLabels[i]);
            else allLabels.add(commandFingerprint(COMMAND_0[i]));
        }
        allLabels.addAll(extraCmdLabels);

        // 为所有 MNN 模型自动派生降采样变体(见 expandMnnsrDownsampleVariants)
        expandMnnsrDownsampleVariants(allCmds, allLabels);

        commandList = allCmds.toArray(new String[0]);
        defaultLabels = allLabels.toArray(new String[0]);
    }

    /**
     * 为所有 MNN 模型自动派生降采样命令: 原生 -s N (N>2) 的 mnnsr 命令,
     * 在其后追加 -s 2..N-1 变体(CLI 走 INTER_AREA 降采样并保持目标尺寸),
     * 标签记为 "<base>-xS(downsample)", 与 parseLabelDims 锚点规则对应,
     * 直接合并进放大倍率下拉(而不是在模型下拉另起条目)。
     * 同一模型原生已覆盖的倍率不再派生(原生永远优先, 降采样只填补空缺,
     * 如 v2-anime 有原生 x2/x4 时只补 x3); 已存在的相同命令去重跳过,
     * 因此对手写条目和用户自定义命令同样生效。
     */
    private static void expandMnnsrDownsampleVariants(List<String> cmds, List<String> labels) {
        // 第一遍: 按模型收集原生倍率(标签不带 (downsample) 的条目)
        Map<String, Set<Integer>> nativeScales = new HashMap<>();
        for (int i = 0; i < cmds.size(); i++) {
            if (!cmds.get(i).startsWith("./mnnsr-ncnn")) continue;
            if (labels.get(i).contains("(downsample)")) continue;
            String[] dims = labelModelScale(labels.get(i), cmds.get(i));
            if (dims[1].matches("x\\d+")) {
                try {
                    int s = Integer.parseInt(dims[1].substring(1));
                    if (!nativeScales.containsKey(dims[0]))
                        nativeScales.put(dims[0], new HashSet<Integer>());
                    nativeScales.get(dims[0]).add(s);
                } catch (NumberFormatException e) { /* ignore */ }
            }
        }
        // 第二遍: 派生空缺倍率
        for (int i = 0; i < cmds.size(); i++) {
            String cmd = cmds.get(i);
            if (!cmd.startsWith("./mnnsr-ncnn")) continue;
            java.util.regex.Matcher sm =
                    java.util.regex.Pattern.compile("\\s-s\\s+(\\d+)").matcher(cmd);
            if (!sm.find()) continue;
            int nativeScale;
            try {
                nativeScale = Integer.parseInt(sm.group(1));
            } catch (NumberFormatException e) {
                continue;
            }
            if (nativeScale <= 2) continue;
            String[] dims = labelModelScale(labels.get(i), cmd);
            Set<Integer> covered = nativeScales.get(dims[0]);
            String baseLabel = labels.get(i);
            int insertAt = i + 1;
            for (int s = 2; s < nativeScale; s++) {
                // 原生已覆盖该倍率: 永不显示降采样作为下位替代
                if (covered != null && covered.contains(s)) continue;
                String vcmd = cmd.replaceFirst("\\s-s\\s+\\d+", " -s " + s);
                if (cmds.contains(vcmd)) continue;
                String vlabel = baseLabel.matches(".*-x\\d+$")
                        ? baseLabel.replaceFirst("-x\\d+$", "-x" + s + "(downsample)")
                        : baseLabel + "-x" + s + "(downsample)";
                cmds.add(insertAt, vcmd);
                labels.add(insertAt, vlabel);
                insertAt++;
            }
            i = insertAt - 1;
        }
    }

    /**
     * 与 MainActivityHome.parseLabelDims 同规则的模型/倍率提取
     * (Java 侧去重与原生覆盖判断用): 返回 {模型, 倍率}, 无锚点时倍率从 -s/-f 兜底。
     */
    private static String[] labelModelScale(String label, String cmd) {
        if (label == null) label = "";
        String[] parts = label.split("-");
        int anchor = -1;
        for (int k = 0; k < parts.length; k++) {
            if (parts[k].matches("x\\d+.*")) { anchor = k; break; }
        }
        if (anchor < 0) {
            String raw = "";
            java.util.regex.Matcher m =
                    java.util.regex.Pattern.compile("-s\\s+(\\S+)").matcher(cmd == null ? "" : cmd);
            if (m.find()) raw = m.group(1);
            else {
                m = java.util.regex.Pattern.compile("-f\\s+(\\S+)").matcher(cmd == null ? "" : cmd);
                if (m.find()) raw = m.group(1);
            }
            String scale = raw.matches("x\\d+") ? raw : (raw.matches("\\d+") ? "x" + raw : raw);
            return new String[] { label, scale };
        }
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(x\\d+)(.*)").matcher(parts[anchor]);
        String scale = m.matches() ? m.group(1) : parts[anchor];
        StringBuilder model = new StringBuilder();
        for (int k = 0; k < anchor; k++) {
            if (k > 0) model.append("-");
            model.append(parts[k]);
        }
        return new String[] { model.toString(), scale };
    }

    public int getCommandCount() {
        return commandList.length;
    }

    /** 过滤无效的 magick 滤镜名, 防止生成非法命令(如设备上残留的 anczos); 大小写不敏感 */
    public static String[] sanitizeMagickFilters(String[] magickFilters) {
        if (magickFilters == null) return new String[0];
        List<String> valid = new ArrayList<>();
        for (String f : magickFilters) {
            if (f == null) continue;
            String trimmed = f.trim();
            if (trimmed.isEmpty()) continue;
            if (VALID_MAGICK_FILTERS.contains(trimmed.toLowerCase(Locale.ROOT))) {
                valid.add(trimmed);
            } else {
                Log.w("CommandListManager", "忽略无效 magick 滤镜: " + f);
            }
        }
        return valid.toArray(new String[0]);
    }

    public String getCommandAt(int index) {
        if (index >= 0 && index < commandList.length)
            return commandList[index];
        return "";
    }

    /**
     * 判断命令是否支持目录批量处理模式。
     * 支持：realsr-ncnn, srmd-ncnn, realcugan-ncnn, mnnsr-ncnn, resize-ncnn
     * 不支持：magick（只能处理单文件）、Anime4k（v3.2.0 CLI 无目录模式，仅支持多输入文件列表）
     */
    public static boolean supportsDirectoryMode(String command) {
        if (command == null || command.isEmpty()) return false;
        String cmd = command.trim().toLowerCase();
        return cmd.startsWith("./realsr-ncnn") ||
               cmd.startsWith("./srmd-ncnn") ||
               cmd.startsWith("./realcugan-ncnn") ||
               cmd.startsWith("./mnnsr-ncnn") ||
               cmd.startsWith("./resize-ncnn");
    }

    /**
     * 获取支持目录批量处理的命令列表。
     */
    public String[] getDirectorySupportedCommands() {
        List<String> supported = new ArrayList<>();
        for (String cmd : commandList) {
            if (supportsDirectoryMode(cmd)) {
                supported.add(cmd);
            }
        }
        return supported.toArray(new String[0]);
    }

    /**
     * 获取支持目录批量处理的标签列表。
     * @param useCustomLabel 是否使用自定义标签
     */
    public String[] getDirectorySupportedLabels(boolean useCustomLabel) {
        return getDirectorySupportedLabels(useCustomLabel, null);
    }

    /**
     * 获取支持目录批量处理的命令列表（带隐藏程序筛选）。
     */
    public String[] getDirectorySupportedCommands(Set<String> hiddenPrograms) {
        int[] indices = getFilteredIndices(hiddenPrograms);
        List<String> supported = new ArrayList<>();
        for (int idx : indices) {
            if (supportsDirectoryMode(commandList[idx])) {
                supported.add(commandList[idx]);
            }
        }
        return supported.toArray(new String[0]);
    }

    /**
     * 获取支持目录批量处理的标签列表（带隐藏程序筛选）。
     * @param useCustomLabel 是否使用自定义标签
     * @param hiddenPrograms 要隐藏的程序类型集合，null 表示不隐藏
     */
    public String[] getDirectorySupportedLabels(boolean useCustomLabel, Set<String> hiddenPrograms) {
        int[] indices = getFilteredIndices(hiddenPrograms);
        String[] allLabels = getDisplayLabels(useCustomLabel);
        List<String> supported = new ArrayList<>();
        for (int idx : indices) {
            if (supportsDirectoryMode(commandList[idx])) {
                supported.add(allLabels[idx]);
            }
        }
        return supported.toArray(new String[0]);
    }

    /**
     * 获取显示用的标签列表。
     * 如果 useCustomLabel 为 true，则用自定义标签替换默认标签。
     */
    public String[] getDisplayLabels(boolean useCustomLabel) {
        if (!useCustomLabel || customLabelMap.isEmpty()) {
            return defaultLabels.clone();
        }
        String[] result = defaultLabels.clone();
        for (int i = 0; i < commandList.length; i++) {
            String fp = commandFingerprint(commandList[i]);
            String custom = customLabelMap.get(fp);
            if (custom != null && !custom.isEmpty()) {
                result[i] = custom;
            }
        }
        return result;
    }

    /** 加载自定义标签映射（从 JSON 字符串） */
    public void loadCustomLabels(String json) {
        customLabelMap.clear();
        if (json == null || json.trim().isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(json);
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                customLabelMap.put(key, obj.getString(key));
            }
        } catch (JSONException e) {
            Log.e("CommandListManager", "Failed to parse customLabels JSON", e);
            customLabelMap.clear();
        }
    }

    /** 设置自定义标签映射 */
    public void setCustomLabelMap(Map<String, String> map) {
        customLabelMap.clear();
        if (map != null) {
            customLabelMap.putAll(map);
        }
    }

    /** 获取当前自定义标签映射的副本 */
    public Map<String, String> getCustomLabelMap() {
        return new HashMap<>(customLabelMap);
    }

    /** 导出为 JSON 字符串 */
    public String toCustomLabelJson() {
        if (customLabelMap.isEmpty()) return "";
        return new JSONObject(customLabelMap).toString();
    }

    /**
     * 导出全部为 TSV 格式文本（用于复制全部）。
     * 格式：fingerprint\tcustomLabel，每行一条。
     * 没有自定义标签的项也输出（只有 fingerprint）。
     */
    public String exportAllText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < commandList.length; i++) {
            String fp = commandFingerprint(commandList[i]);
            String custom = customLabelMap.get(fp);
            sb.append(fp);
            if (custom != null && !custom.isEmpty()) {
                sb.append('\t').append(custom);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /**
     * 从 TSV 格式文本导入（用于粘贴全部）。
     * 格式：每行 fingerprint\tcustomLabel，自定义标签为空时可以只有 fingerprint。
     *
     * @return 成功导入的条数
     */
    public int importFromText(String text) {
        if (text == null || text.trim().isEmpty()) return 0;
        int count = 0;
        // 构建指纹到索引的查找表
        Map<String, Integer> fpIndexMap = new HashMap<>();
        for (int i = 0; i < commandList.length; i++) {
            fpIndexMap.put(commandFingerprint(commandList[i]), i);
        }
        String[] lines = text.split("\n");
        for (String line : lines) {
            line = line.trim();
            if (line.isEmpty()) continue;
            String[] parts = line.split("\t", 2);
            String fp = parts[0].trim();
            if (fpIndexMap.containsKey(fp)) {
                if (parts.length > 1 && !parts[1].trim().isEmpty()) {
                    customLabelMap.put(fp, parts[1].trim());
                } else {
                    customLabelMap.remove(fp);
                }
                count++;
            }
        }
        return count;
    }

    /**
     * 生成命令指纹：去掉 -i/-o 参数部分，保留命令核心。
     */
    public static String commandFingerprint(String cmd) {
        if (cmd == null) return "";
        return cmd.replaceAll("\\s+-i\\s+\\S+\\s+-o\\s+\\S+", "").trim();
    }

    /**
     * 从用户自定义模型路径和滤镜配置生成额外的命令和标签。
     * 逻辑从 MainActivity.getExtraCommands() 迁移。
     */
    private static List<String> buildExtraCommands(String extraPath, String extraCommand,
                                                   String[] classicalFilters, String[] magickFilters,
                                                   List<String> cmdList) {
        List<String> cmdLabel = new ArrayList<>();

        String[] classicalResize = { "2", "4", "10" };
        for (String f : classicalFilters) {
            for (String s : classicalResize) {
                cmdList.add("./resize-ncnn -i input.png -o output.png  -m " + f + " -s " + s);
                cmdLabel.add("Classical-" + f + "-x" + s);
            }
        }

        String[] magickResize = { "200%", "400%", "1000%" };
        for (String f : magickFilters) {
            for (String s : magickResize) {
                cmdList.add("./magick input.png -filter " + f + " -resize " + s + " output.png ");
                cmdLabel.add("Magick-" + f + "-x" + s.replaceFirst("(\\d+)00%", "$1"));
            }
        }

        if (!extraPath.isEmpty()) {
            File[] folders = new File(extraPath).listFiles();
            if (folders == null)
                Log.e("buildExtraCommands", "extraPath folders is null");
            else {
                Arrays.sort(folders, Comparator.comparing(File::getName));
                for (File folder : folders) {
                    String name = folder.getName();
                    if (folder.isDirectory()) {
                        // 全 MNN: 目录内扫描 .mnn 模型(ncnn 模型不再支持, 用户自定义
                        // SRMD 等目录放 .mnn 即可自动生成 mnnsr 命令)
                        File[] files = folder.listFiles();
                        if (files != null && files.length > 0) {
                            Arrays.sort(files, Comparator.comparing(File::getName));
                            for (File file : files) {
                                if (file.getName().endsWith(".mnn")) {
                                    String[] v = getNameFromModelPath(file.getAbsolutePath(), "MNNSR");
                                    cmdList.add("./mnnsr-ncnn -i input.png -o output.png  -m "
                                            + file.getAbsolutePath() + " -s " + v[1]);
                                    cmdLabel.add(v[0]);
                                }
                            }
                        }
                    } else if (name.endsWith(".mnn")) {
                        // 直接放在 extraPath 下的 .mnn 单文件
                        String[] v = getNameFromModelPath(folder.getAbsolutePath(), "MNNSR");
                        cmdList.add("./mnnsr-ncnn -i input.png -o output.png  -m " + folder.getAbsolutePath()
                                + " -s " + v[1]);
                        cmdLabel.add(v[0]);
                    }
                }
            }
        }

        if (!extraCommand.isEmpty()) {
            String[] cmds = extraCommand.split("\n");
            cmdLabel.addAll(Arrays.asList(cmds));
        }

        return cmdLabel;
    }

    /**
     * 从用户自定义模型路径加载文件，自动列出可用命令
     */
    private static List<String> genCmdFromModel(File folder, String scaleMatcher, String noiseMatcher) {
        List<String> list = new ArrayList<>();
        File[] files = folder.listFiles();

        List<String> names = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                String name = f.getName().toLowerCase(Locale.ROOT);
                if (name.endsWith("bin"))
                    names.add(name);
            }
        }
        String[] fileNames = names.toArray(new String[0]);
        Arrays.sort(fileNames);

        for (String name : fileNames) {
            String s;
            if (name.matches(scaleMatcher))
                s = (name.replaceFirst(scaleMatcher, "$1"));
            else
                s = "1";

            if (!noiseMatcher.isEmpty()) {
                String noise = name.replaceFirst(noiseMatcher, "$1");
                if (noise.matches("\\d+")) {
                    int n = Integer.parseInt(noise);
                    s = s + " -n " + n;
                }
            }
            if (!list.contains(s))
                list.add(s);
        }
        return list;
    }

    /**
     * 从模型文件路径提取名称和倍率
     */
    public static String[] getNameFromModelPath(String path, String type) {
        String scaleMatcher = "([xX]\\d+|\\d+[xX])";
        String s = "", name = "";
        String[] splitedPath = path.split("[/\\\\]+");

        if (splitedPath.length > 1) {
            if (splitedPath[splitedPath.length - 1].matches(scaleMatcher + "\\..+")) {
                // 提取 scale 串(如 "x4.mnn" → "x4"): 必须用 Matcher 取捕获组,
                // 不能用 replaceFirst(...,"$1")——它把匹配替换为自身, 结果仍是完整文件名,
                // 后续 parseInt 会把 ".mnn" 一起解析导致 NumberFormatException
                java.util.regex.Matcher mm = java.util.regex.Pattern.compile(scaleMatcher)
                        .matcher(splitedPath[splitedPath.length - 1]);
                if (mm.find()) s = mm.group(1);
                name = splitedPath[splitedPath.length - 2];
            } else {
                String m = "[-_.\\s]+";
                name = splitedPath[splitedPath.length - 1].replaceFirst("\\.(.{1,4})$", "");
                if (name.matches("(\\d+)[xX].+"))
                    s = name.replaceFirst("(\\d+[xX]).+", "$1");
                else {
                    String[] fileTags = name.split(m);
                    for (String tag : fileTags) {
                        if (tag.matches(scaleMatcher)) {
                            s = tag;
                            break;
                        }
                    }
                }
            }
        }
        int scale = s.isEmpty() ? 1 : Integer.parseInt((s.replaceFirst("[xX]", "")));
        if (scale < 1)
            scale = 1;
        if (!name.contains(s)) {
            name = name + "-x" + scale;
        }
        name = name.replaceFirst("(models-|model-)", "");
        if (!type.isEmpty()) {
            name = type + "-" + name;
        }

        return new String[] { name, "" + scale };
    }

    public static String getProgramType(String command) {
        if (command == null || command.isEmpty()) return "";
        String cmd = command.trim().toLowerCase();
        if (cmd.startsWith("./realsr-ncnn")) return PROGRAM_REALSR;
        if (cmd.startsWith("./srmd-ncnn")) return PROGRAM_SRMD;
        if (cmd.startsWith("./realcugan-ncnn")) return PROGRAM_REALCUGAN;
        if (cmd.startsWith("./mnnsr-ncnn")) return PROGRAM_MNNSR;
        if (cmd.startsWith("./resize-ncnn")) return PROGRAM_RESIZE;
        if (cmd.startsWith("./magick ")) return PROGRAM_MAGICK;
        if (cmd.startsWith("./anime4k") || cmd.startsWith("anime4k")) return PROGRAM_ANIME4K;
        return "";
    }

    public int[] getFilteredIndices(Set<String> hiddenPrograms) {
        if (hiddenPrograms == null || hiddenPrograms.isEmpty()) {
            int[] all = new int[commandList.length];
            for (int i = 0; i < all.length; i++) all[i] = i;
            return all;
        }
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < commandList.length; i++) {
            String programType = getProgramType(commandList[i]);
            if (programType.isEmpty() || !hiddenPrograms.contains(programType)) {
                indices.add(i);
            }
        }
        int[] result = new int[indices.size()];
        for (int i = 0; i < result.length; i++) result[i] = indices.get(i);
        return result;
    }

    public String[] getFilteredCommands(Set<String> hiddenPrograms) {
        int[] indices = getFilteredIndices(hiddenPrograms);
        String[] result = new String[indices.length];
        for (int i = 0; i < result.length; i++) result[i] = commandList[indices[i]];
        return result;
    }

    public String[] getFilteredLabels(Set<String> hiddenPrograms, boolean useCustomLabel) {
        int[] indices = getFilteredIndices(hiddenPrograms);
        String[] allLabels = getDisplayLabels(useCustomLabel);
        String[] result = new String[indices.length];
        for (int i = 0; i < result.length; i++) result[i] = allLabels[indices[i]];
        return result;
    }
}
