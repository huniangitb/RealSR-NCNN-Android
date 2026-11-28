@file:OptIn(ExperimentalScrollBarApi::class)

package com.tumuyan.ncnn.realsr

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.nestedscroll.nestedScroll
import java.io.File

/** mnnsr CLI -b 后端离散取值(下拉选择替代手填数字), 顺序按常用度 */
private val MNN_BACKEND_ITEMS = listOf(
    "OPENCL (3)", "VULKAN (7)", "AUTO (4)", "CPU (0)", "CUDA (2)", "NN (5)", "OPENGL (6)", "USER_0 (8)", "USER_1 (9)",
)
private val MNN_BACKEND_VALUES = listOf(3, 7, 4, 0, 2, 5, 6, 8, 9)

/** 设置页"隐藏程序"列表: (程序键, 标题资源), 数据驱动渲染避免逐项拷贝 */
private val HIDDEN_PROGRAM_ITEMS = listOf(
CommandListManager.PROGRAM_REALCUGAN to R.string.hide_realcugan,
CommandListManager.PROGRAM_MNNSR to R.string.hide_mnnsr,
CommandListManager.PROGRAM_RESIZE to R.string.hide_resize,
CommandListManager.PROGRAM_MAGICK to R.string.hide_magick,
CommandListManager.PROGRAM_ANIME4K to R.string.hide_anime4k,
)

@Composable
internal fun MainActivity.SettingsContent(isWideScreen: Boolean) {
    val activity = this
    val focusManager = LocalFocusManager.current
    val sp = getSharedPreferences("config", Activity.MODE_PRIVATE)

    // ---------- 读取已有配置 ----------
    var selectCommand by rememberSaveable { mutableIntStateOf(sp.getInt("selectCommand", 0)) }
    // 当前命令是主页与设置页共用的同一状态: 主页改过选择后再进设置页时, 以类级状态为准同步显示,
    // 否则本页本地 state 停留在首次进入设置页时的旧值。
    LaunchedEffect(this@SettingsContent.selectCommand) {
        selectCommand = this@SettingsContent.selectCommand
    }
    var tileSize by rememberSaveable { mutableStateOf(sp.getInt("tileSize", 0).toString()) }
    var maxTileSize by rememberSaveable { mutableStateOf(sp.getInt("maxTileSize", 256).let { ((it + 32) / 64) * 64 }.toString()) }
    var decensor by rememberSaveable { mutableStateOf(sp.getBoolean("decensor", false)) }
    var extraCommand by rememberSaveable { mutableStateOf(sp.getString("extraCommand", "") ?: "") }
    var classicalFilters by remember {
        mutableStateOf(sp.getString("classicalFilters", getString(R.string.default_classical_filters)) ?: "")
    }
    var magickFilters by remember {
        mutableStateOf(
            CommandListManager.sanitizeMagickFilters(
                (sp.getString("magickFilters", getString(R.string.default_magick_filters)) ?: "")
                    .split(Regex("\\s+")).toTypedArray()
            ).joinToString(" ")
        )
    }
    var extraPath by rememberSaveable { mutableStateOf(sp.getString("extraPath", "") ?: "") }
    var savePath by rememberSaveable { mutableStateOf(sp.getString("savePath", "") ?: "") }
    var mnnBackend by rememberSaveable { mutableStateOf(sp.getInt("mnnBackend", 3).toString()) }
    var mnnsrLoadOpt by rememberSaveable { mutableIntStateOf(sp.getInt("mnnsrLoadOpt", 0)) }
    // 缩小插值 -I: 0=AREA(默认)/1=LANCZOS4/2=CUBIC(仅"模型倍率 > 目标倍率"时生效)
    var mnnDownscaleInterp by rememberSaveable { mutableIntStateOf(sp.getInt("mnnsrDownscaleInterp", 0)) }
    // GPU 调优档位(全局): 取值见 CommandParams.TUNE_*(默认 FAST), 显示顺序与取值分离
    var mnnTuneMode by rememberSaveable {
        mutableIntStateOf(sp.getInt("mnnTuneMode", CommandParams.DEFAULT_TUNE_MODE))
    }
    // 最大切块: 0=手动固定(用 maxTileSize 滑杆值)/1=自动择优(-a 探测, 需用户手动开启)
    var mnnAutoTile by rememberSaveable { mutableIntStateOf(sp.getInt("mnnAutoTile", 0)) }
    // 自动择优的显存余量档(透传 -A): -1=自适应(默认)/0=不扣/1=扣1档/2=扣2档
    var mnnAutoTileMargin by rememberSaveable { mutableIntStateOf(sp.getInt("mnnAutoTileMargin", -1)) }

    var keepScreen by rememberSaveable { mutableStateOf(sp.getBoolean("keepScreen", false)) }
    var prePng by rememberSaveable { mutableStateOf(sp.getBoolean("PrePng", true)) }
    var preFrame by rememberSaveable { mutableStateOf(sp.getBoolean("PreFrame", true)) }
    var autoSave by rememberSaveable { mutableStateOf(sp.getBoolean("autoSave", false)) }
    var useCPU by rememberSaveable { mutableStateOf(sp.getBoolean("useCPU", false)) }
    var showFinalCommand by rememberSaveable { mutableStateOf(sp.getBoolean("showFinalCommand", false)) }
    var useCustomLabel by rememberSaveable { mutableStateOf(sp.getBoolean("useCustomLabel", false)) }

    var format by rememberSaveable { mutableIntStateOf(sp.getInt("format", 0)) }
    var dirOutputFormat by rememberSaveable { mutableIntStateOf(sp.getInt("dirOutputFormat", 0)) }
    var name by rememberSaveable { mutableIntStateOf(sp.getInt("name", 0)) }
    var name2 by rememberSaveable { mutableIntStateOf(sp.getInt("name2", 0)) }
    var orientation by rememberSaveable { mutableIntStateOf(sp.getInt("ORIENTATION", 0)) }
    var notify by rememberSaveable { mutableIntStateOf(sp.getInt("notify", 0)) }

    // 隐藏的程序(SnapshotStateList: 增删即时触发重组), 勾选变化即时持久化
    val hiddenPrograms = remember {
        sp.getStringSet("hiddenPrograms", emptySet())?.toMutableStateList() ?: mutableStateListOf()
    }

    val presetLabels = resources.getStringArray(R.array.style_array)
    val clm = remember(extraPath, extraCommand, classicalFilters, magickFilters) {
        CommandListManager(
            presetLabels,
            extraPath.trim(),
            extraCommand.trim(),
            classicalFilters.split(Regex("\\s+")).toTypedArray(),
            magickFilters.split(Regex("\\s+")).toTypedArray(),
        )
    }
    // 必须用**过滤后**的标签: 设置页"默认命令"下拉写入的是 selectCommand 下标, 而主页按
    // hiddenPrograms 过滤后的列表解释该下标。若这里用未过滤的 getDisplayLabels(), 隐藏任一
    // 程序后两页的下标空间就不一致 → 选 A 跑 B(审查 P1-1)。
    val displayLabels = remember(clm, useCustomLabel, hiddenPrograms.toList()) {
        clm.loadCustomLabels(sp.getString("customLabels", ""))
        clm.getFilteredLabels(hiddenPrograms.toSet(), useCustomLabel).toList()
    }

    val formatOptions = resources.getStringArray(R.array.format).toList()
    val dirFormatOptions = resources.getStringArray(R.array.dir_output_format).toList()
    val nameOptions = resources.getStringArray(R.array.name).toList()
    val name2Options = resources.getStringArray(R.array.name2).toList()
    val orientationOptions = resources.getStringArray(R.array.oriental_item).toList()
    val notifyOptions = resources.getStringArray(R.array.notify_item).toList()

    val listState = rememberLazyListState()
    Column(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        val topAppBarScrollBehavior = MiuixScrollBehavior()
        AdaptiveTopAppBar(
            title = getString(R.string.setting),
            isWideScreen = isWideScreen,
            scrollBehavior = topAppBarScrollBehavior,
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .overScrollVertical()
                    .nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                item(key = "command") {
                    SmallTitle("命令")
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    OverlayDropdownPreference(
                        items = displayLabels,
                        selectedIndex = if (selectCommand < displayLabels.size) selectCommand else 0,
                        title = getString(R.string.default_select_command),
                        onSelectedIndexChange = {
                            selectCommand = it
                            // 同步类级状态与 sp: 切回主页时主页下拉立即反映, 下次启动保持
                            this@SettingsContent.applySelectCommand(it)
                        },
                    )
                    TextField(
                        value = extraCommand,
                        onValueChange = { extraCommand = it },
                        label = getString(R.string.extra_command),
                        useLabelAsPlaceholder = true,
                        singleLine = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                    // 这里的命令是原样交给 sh 执行的(批次 2 起真正生效), 必须给出风险提示
                    Text(
                        text = getString(R.string.command_warn),
                        style = MiuixTheme.textStyles.button,
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                    )
                }

                }
                item(key = "general") {
                SmallTitle("通用")
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    TextField(
                        value = tileSize,
                        onValueChange = { tileSize = it },
                        label = getString(R.string.tile_size),
                        useLabelAsPlaceholder = true,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                    SwitchPreference(
                        title = getString(R.string.keep_screen),
                        checked = keepScreen,
                        onCheckedChange = {
                            keepScreen = it
                            sp.edit().putBoolean("keepScreen", it).apply()
                            // 同步类级字段: MainActivity 只在 onResume 重读 sp, 而设置页与主页
                            // 是同一 Activity 的两个分页(切页不触发 onResume) → 不同步则本次不生效
                            activity.keepScreen = it
                            activity.applyKeepScreen()
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.preprocess_to_png),
                        checked = prePng,
                        onCheckedChange = {
                            prePng = it
                            sp.edit().putBoolean("PrePng", it).apply()
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.preprocess_frames),
                        checked = preFrame,
                        onCheckedChange = {
                            preFrame = it
                            sp.edit().putBoolean("PreFrame", it).apply()
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.use_cpu),
                        checked = useCPU,
                        onCheckedChange = {
                            useCPU = it
                            sp.edit().putBoolean("useCPU", it).apply()
                            activity.useCPU = it   // 命令构建读类级字段, 切页不回 onResume
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.auto_save),
                        checked = autoSave,
                        onCheckedChange = {
                            autoSave = it
                            sp.edit().putBoolean("autoSave", it).apply()
                            activity.autoSave = it // 同上: run20 读类级字段决定是否导出
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.show_final_command),
                        checked = showFinalCommand,
                        onCheckedChange = {
                            showFinalCommand = it
                            sp.edit().putBoolean("showFinalCommand", it).apply()
                        },
                    )
                }

                }
                item(key = "mnn") {
                SmallTitle(getString(R.string.mnn_settings))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    SwitchPreference(
                        title = getString(R.string.decensor),
                        checked = decensor,
                        onCheckedChange = {
                            decensor = it
                            sp.edit().putBoolean("decensor", it).apply()
                            // 同步类级字段: 命令构建器读 this.decensor, 同前台会话内即时生效
                            activity.decensor = it
                        },
                    )
                    OverlayDropdownPreference(
                        items = MNN_BACKEND_ITEMS,
                        selectedIndex = MNN_BACKEND_VALUES.indexOf(mnnBackend.toIntOrNull() ?: 3)
                            .let { if (it >= 0) it else MNN_BACKEND_VALUES.indexOf(3) },
                        title = getString(R.string.mnn_backend),
                        onSelectedIndexChange = {
                            mnnBackend = MNN_BACKEND_VALUES[it].toString()
                            sp.edit().putInt("mnnBackend", MNN_BACKEND_VALUES[it]).apply()
                            // 同步类级字段: 命令构建器读 this.mnnBackend, 同前台会话内即时生效
                            activity.mnnBackend = MNN_BACKEND_VALUES[it]
                        },
                    )
                    // GPU 调优档位(全局单选, 所有 mnnsr 模型生效): 默认 FAST(见
                    // CommandParams.DEFAULT_TUNE_MODE), 首跑调优成本已在 CLI 侧修掉;
                    // 仅 OpenCL 有效, Vulkan 下不可用(buildMnnsrCommand 直接跳过注入, 自定义 -T/-u 不受影响)
                    val isVulkanBackend = (mnnBackend.toIntOrNull() ?: 3) == 7
                    // 下拉按"由快到最优"排列, 但持久化的值有历史包袱(见 TUNE_* 注释),
                    // 故显示顺序与取值分开管理, 绝不把列表下标直接写进 sp。
                    val tuneModeOrder = listOf(
                        CommandParams.TUNE_OFF,
                        CommandParams.TUNE_FAST,
                        CommandParams.TUNE_NORMAL,
                        CommandParams.TUNE_WIDE,
                    )
                    val tuneModeItems = listOf(
                        getString(R.string.mnn_tune_off),
                        getString(R.string.mnn_tune_fast),
                        getString(R.string.mnn_tune_normal),
                        getString(R.string.mnn_tune_wide),
                    )
                    OverlayDropdownPreference(
                        items = tuneModeItems,
                        selectedIndex = tuneModeOrder.indexOf(mnnTuneMode)
                            .let { if (it >= 0) it else tuneModeOrder.indexOf(CommandParams.DEFAULT_TUNE_MODE) },
                        title = getString(
                            if (isVulkanBackend) R.string.mnn_tune_mode_vulkan else R.string.mnn_tune_mode
                        ),
                        onSelectedIndexChange = {
                            val value = tuneModeOrder[it]
                            mnnTuneMode = value
                            sp.edit().putInt("mnnTuneMode", value).apply()
                            activity.mnnTuneMode = value
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.mnn_load_opt),
                        checked = mnnsrLoadOpt == 1,
                        onCheckedChange = {
                            mnnsrLoadOpt = if (it) 1 else 0
                            sp.edit().putInt("mnnsrLoadOpt", mnnsrLoadOpt).apply()
                            // 同步类级字段: 命令构建器读 this.mnnsrLoadOpt, 同前台会话内即时生效
                            activity.mnnsrLoadOpt = mnnsrLoadOpt
                        },
                    )
                    // 缩小插值(CLI -I): 仅在"模型输出倍率 > 目标倍率"时生效(x4 模型配 -s 2/3),
                    // 放大恒用 CUBIC。AREA 是精确 2×2 面积平均(混叠最小), LANCZOS4 更锐但
                    // 高对比边缘易振铃/摩尔纹。默认 AREA, 不注入 -I 以保持历史输出不变。
                    val downscaleInterpItems = listOf("AREA(默认)", "LANCZOS4(更锐)", "CUBIC")
                    OverlayDropdownPreference(
                        items = downscaleInterpItems,
                        selectedIndex = mnnDownscaleInterp.coerceIn(0, downscaleInterpItems.size - 1),
                        title = "缩小插值",
                        onSelectedIndexChange = {
                            mnnDownscaleInterp = it
                            sp.edit().putInt("mnnsrDownscaleInterp", it).apply()
                            // 同步类级字段: 命令构建器读 this.mnnDownscaleInterp, 同前台会话内即时生效
                            activity.mnnDownscaleInterp = it
                        },
                    )
                    // 最大切块模式(默认手动固定 256, 保守; 自动择优需用户手动开启):
                    // 自动 = CLI -a 探测最大可用 tile(结果按模型+后端缓存, 首跑有探测成本);
                    // 手动 = 固定用下方滑杆值。
                    // 下拉项文案保持短: 折叠态只显示选中项, 括号里的说明会把行撑长
                    val autoTileItems = listOf("手动固定", "自动择优(探测最大可用)")
                    OverlayDropdownPreference(
                        items = autoTileItems,
                        selectedIndex = if (mnnAutoTile == 1) 1 else 0,
                        title = "最大切块模式",
                        onSelectedIndexChange = {
                            mnnAutoTile = it
                            sp.edit().putInt("mnnAutoTile", it).apply()
                            activity.mnnAutoTile = it
                        },
                    )
                    // 自动择优模式隐藏固定切块滑杆(-t 回落值冻结为上次保存值, 切回手动可再调)
                    // 探测余量(仅自动择优下显示, 透传 CLI -A): 默认自适应(水位贴近单次分配上限
                    // 10% 内才扣 1 档)已真机验收; 个别机型探测值不稳时用固定扣档换稳健性。
                    // 联动项的出现/消失用 AnimatedVisibility(miuix demo 的做法), 避免整块设置跳变
                    AnimatedVisibility(visible = mnnAutoTile == 1) {
                        Column {
                            val marginItems = listOf("自适应(推荐)", "不扣余量", "扣 1 档", "扣 2 档")
                            OverlayDropdownPreference(
                                items = marginItems,
                                selectedIndex = (mnnAutoTileMargin + 1).coerceIn(0, marginItems.size - 1),
                                title = "探测余量",
                                onSelectedIndexChange = {
                                    mnnAutoTileMargin = it - 1
                                    sp.edit().putInt("mnnAutoTileMargin", mnnAutoTileMargin).apply()
                                    activity.mnnAutoTileMargin = mnnAutoTileMargin
                                },
                            )
                        }
                    }
                    AnimatedVisibility(visible = mnnAutoTile != 1) {
                        SliderPreference(
                            title = getString(R.string.max_tile_size),
                            summary = (maxTileSize.toIntOrNull() ?: 256).toString(),
                            value = (maxTileSize.toIntOrNull() ?: 256).toFloat().coerceIn(128f, 512f),
                            valueRange = 128f..512f,
                            // 吸附到 64 的倍数(切块对齐敏感, 避免 257 这类非对齐值)
                            onValueChange = { maxTileSize = (((it.toInt() + 32) / 64) * 64).coerceIn(128, 512).toString() },
                            onValueChangeFinished = {
                                val v = (maxTileSize.toIntOrNull() ?: 256).coerceIn(128, 512)
                                sp.edit().putInt("maxTileSize", v).apply()
                                activity.maxTileSize = v
                            },
                        )
                    }
                }

                }
                item(key = "save") {
                SmallTitle(getString(R.string.save_setting))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    OverlayDropdownPreference(
                        items = formatOptions,
                        selectedIndex = format,
                        title = getString(R.string.save_format),
                        onSelectedIndexChange = {
                            format = it
                            sp.edit().putInt("format", it).apply()
                        },
                    )
                    OverlayDropdownPreference(
                        items = dirFormatOptions,
                        selectedIndex = dirOutputFormat,
                        title = getString(R.string.multi_output_format),
                        onSelectedIndexChange = {
                            dirOutputFormat = it
                            sp.edit().putInt("dirOutputFormat", it).apply()
                        },
                    )
                    OverlayDropdownPreference(
                        items = nameOptions,
                        selectedIndex = name,
                        title = getString(R.string.save_name),
                        onSelectedIndexChange = {
                            name = it
                            sp.edit().putInt("name", it).apply()
                        },
                    )
                    OverlayDropdownPreference(
                        items = name2Options,
                        selectedIndex = name2,
                        title = getString(R.string.save_name2),
                        onSelectedIndexChange = {
                            name2 = it
                            sp.edit().putInt("name2", it).apply()
                        },
                    )
                    OverlayDropdownPreference(
                        items = orientationOptions,
                        selectedIndex = orientation,
                        title = getString(R.string.orientation),
                        onSelectedIndexChange = {
                            orientation = it
                            sp.edit().putInt("ORIENTATION", it).apply()
                        },
                    )
                    OverlayDropdownPreference(
                        items = notifyOptions,
                        selectedIndex = notify,
                        title = getString(R.string.notify),
                        onSelectedIndexChange = {
                            notify = it
                            sp.edit().putInt("notify", it).apply()
                        },
                    )
                    TextField(
                        value = savePath,
                        onValueChange = { savePath = it },
                        label = getString(R.string.save_path),
                        useLabelAsPlaceholder = true,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                }

                }
                item(key = "interp") {
                SmallTitle(getString(R.string.interpolation))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    TextField(
                        value = classicalFilters,
                        onValueChange = { classicalFilters = it },
                        label = getString(R.string.classical_interpolation),
                        useLabelAsPlaceholder = true,
                        singleLine = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                    TextField(
                        value = magickFilters,
                        onValueChange = { magickFilters = it },
                        label = getString(R.string.magick_filters),
                        useLabelAsPlaceholder = true,
                        singleLine = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                    TextField(
                        value = extraPath,
                        onValueChange = { extraPath = it },
                        label = getString(R.string.extra_path),
                        useLabelAsPlaceholder = true,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                }

                }
                item(key = "hide") {
                SmallTitle(getString(R.string.hide_programs_title))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    HIDDEN_PROGRAM_ITEMS.forEach { (program, titleRes) ->
                        CheckboxPreference(
                            title = getString(titleRes),
                            checked = program in hiddenPrograms,
                            onCheckedChange = { checked ->
                                if (checked) hiddenPrograms.add(program) else hiddenPrograms.remove(program)
                                sp.edit().putStringSet("hiddenPrograms", hiddenPrograms.toSet()).apply()
                                // 立即重建主页的命令/标签列表(分页切换不触发 onResume),
                                // 否则主页下拉仍是旧列表, 且下标与新过滤规则错位
                                activity.rebuildCommandList()
                            },
                        )
                    }
                }

                }
                item(key = "label") {
                SmallTitle(getString(R.string.label_editor_title))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    SwitchPreference(
                        title = getString(R.string.use_custom_label),
                        checked = useCustomLabel,
                        onCheckedChange = {
                            useCustomLabel = it
                            sp.edit().putBoolean("useCustomLabel", it).apply()
                            // 标签来源变了, 主页列表需立即重建(理由同"隐藏程序")
                            activity.rebuildCommandList()
                        },
                    )
                    ArrowPreference(
                        title = getString(R.string.label_editor_title),
                        onClick = {
                            startActivity(Intent(activity, LabelEditorActivity::class.java))
                        },
                    )
                }

                }
                item(key = "buttons") {
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = {
                        if (saveSettings(
                                sp, SettingsSnapshot(
                                    selectCommand, tileSize, decensor, extraCommand,
                                    classicalFilters, magickFilters, extraPath, savePath,
                                    keepScreen, prePng, preFrame, autoSave, useCPU,
                                    showFinalCommand, useCustomLabel, format,
                                    dirOutputFormat, name, name2, orientation, notify,
                                    mnnBackend, mnnsrLoadOpt,
                                )
                            )
                        ) {
                            showSnackbar(getString(R.string.save_succeed))
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                ) { Text(getString(R.string.save)) }

                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    text = getString(R.string.reset),
                    onClick = {
                        selectCommand = 2; format = 0; dirOutputFormat = 0
                        name = 0; name2 = 0
                        useCPU = false; autoSave = false
                        showFinalCommand = false; useCustomLabel = false; decensor = false
                        savePath = ""; tileSize = "0"
                        maxTileSize = "256"
                        extraPath = ""; mnnBackend = "3"
                        mnnsrLoadOpt = 0
                        activity.mnnsrLoadOpt = 0
                        // 重置 = 恢复产品默认值, 而不是写死 0: 直接删键让 sp.getInt 回落到
                        // CommandParams.DEFAULT_TUNE_MODE(写死 0 会让按过"重置"的用户永远拿不到
                        // 以后调整的默认档位)。
                        mnnTuneMode = CommandParams.DEFAULT_TUNE_MODE
                        activity.mnnTuneMode = CommandParams.DEFAULT_TUNE_MODE
                        sp.edit().remove("mnnTuneMode").apply()
                        mnnAutoTile = 0
                        activity.mnnAutoTile = 0
                        sp.edit().putInt("mnnAutoTile", 0).apply()
                        // 自动择优的余量档此前漏重置(残留用户上次的固定档位)
                        mnnAutoTileMargin = -1
                        activity.mnnAutoTileMargin = -1
                        sp.edit().remove("mnnAutoTileMargin").apply()
                        mnnDownscaleInterp = 0
                        sp.edit().putInt("mnnsrDownscaleInterp", 0).apply()
                        activity.mnnDownscaleInterp = 0
                        // 旧版按模型调优键已不适配全局档位, 直接清空
                        sp.edit().remove("tuneModels").apply()
                        classicalFilters = getString(R.string.default_classical_filters)
                        magickFilters = getString(R.string.default_magick_filters)
                        // 恢复默认: 同步持久化 maxTileSize(滑动框只写自身 onValueChangeFinished)
                        sp.edit().putInt("maxTileSize", 256).apply()
                        activity.maxTileSize = 256
                        saveSettings(
                            sp, SettingsSnapshot(
                                selectCommand, tileSize, decensor, extraCommand,
                                classicalFilters, magickFilters, extraPath, savePath,
                                keepScreen, prePng, preFrame, autoSave, useCPU,
                                showFinalCommand, useCustomLabel, format,
                                dirOutputFormat, name, name2, orientation, notify,
                                mnnBackend, mnnsrLoadOpt,
                            )
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                )
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(listState),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight(),
            )
        }
    }
}

/** 设置页全部可保存项的快照: 以对象一次性传递, 替代超长位置参数列表 */
internal data class SettingsSnapshot(
    val selectCommand: Int,
    val tileSize: String,
    val decensor: Boolean,
    val extraCommand: String,
    val classicalFilters: String,
    val magickFilters: String,
    val extraPath: String,
    val savePath: String,
    val keepScreen: Boolean,
    val prePng: Boolean,
    val preFrame: Boolean,
    val autoSave: Boolean,
    val useCPU: Boolean,
    val showFinalCommand: Boolean,
    val useCustomLabel: Boolean,
    val format: Int,
    val dirOutputFormat: Int,
    val name: Int,
    val name2: Int,
    val orientation: Int,
    val notify: Int,
    val mnnBackend: String,
    val mnnsrLoadOpt: Int,
)

/** 保存设置(隐藏程序列表在勾选变化时即时持久化, 不在此重复写) */
private fun MainActivity.saveSettings(sp: SharedPreferences, s: SettingsSnapshot): Boolean {
    // 两个目录先校验: 旧实现把校验夹在 put 中间并提前 return, 于是只要路径非法
    // (目录被删/写成了文件名), 同一批里已 put 的十余项全部丢失(editor 从未 apply),
    // 而界面本地 state 仍显示"已改", 重启后回到旧值。
    val extraPathV = s.extraPath.trim()
    val savePathV = s.savePath.trim()
    if (folderHasErr(extraPathV)) return false
    if (folderHasErr(savePathV)) return false

    val editor = sp.edit()
    editor.putInt("selectCommand", s.selectCommand)

    val tileSizeV = s.tileSize.ifEmpty { "0" }
    editor.putInt("tileSize", tileSizeV.toIntOrNull() ?: 0)
    editor.putBoolean("decensor", s.decensor)

    val extraCommandV = s.extraCommand.trim().replace(Regex("\\s*\n\\s*"), "\n")
    editor.putString("extraCommand", extraCommandV)

    val classicalFiltersV = s.classicalFilters.trim().replace(Regex("\\s+"), " ")
    editor.putString("classicalFilters", classicalFiltersV)

    // 保存前清洗无效滤镜(如设备上残留的 anczos),避免生成非法 magick 命令
    val magickFiltersV = CommandListManager.sanitizeMagickFilters(
        s.magickFilters.trim().split(Regex("\\s+")).toTypedArray()
    ).joinToString(" ")
    editor.putString("magickFilters", magickFiltersV)

    editor.putString("extraPath", extraPathV)
    editor.putString("savePath", savePathV)

    editor.putBoolean("keepScreen", s.keepScreen)
    editor.putBoolean("PrePng", s.prePng)
    editor.putBoolean("PreFrame", s.preFrame)
    editor.putBoolean("autoSave", s.autoSave)
    editor.putBoolean("useCPU", s.useCPU)
    editor.putBoolean("showFinalCommand", s.showFinalCommand)
    editor.putBoolean("useCustomLabel", s.useCustomLabel)

    editor.putInt("format", s.format)
    editor.putInt("dirOutputFormat", s.dirOutputFormat)
    editor.putInt("name", s.name)
    editor.putInt("name2", s.name2)
    editor.putInt("ORIENTATION", s.orientation)
    editor.putInt("notify", s.notify)
    editor.putInt("mnnBackend", s.mnnBackend.toIntOrNull() ?: 3)
    editor.putInt("mnnsrLoadOpt", s.mnnsrLoadOpt)
    editor.apply()
    return true
}

private fun MainActivity.folderHasErr(path: String): Boolean {
    if (path.isEmpty()) return false
    val file = File(path)
    if (!file.exists() || !file.isDirectory) {
        showSnackbar(getString(R.string.path_not_dir))
        return true
    }
    return false
}
