@file:OptIn(ExperimentalScrollBarApi::class)

package com.tumuyan.ncnn.realsr

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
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
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
    var classicalFilters by rememberSaveable {
        mutableStateOf(sp.getString("classicalFilters", getString(R.string.default_classical_filters)) ?: "")
    }
    var magickFilters by rememberSaveable {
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
    // 最大切块: 0=手动固定(用 maxTileSize 滑杆值)/1=自动择优(-a 探测, 默认)
    var mnnAutoTile by rememberSaveable { mutableIntStateOf(sp.getInt("mnnAutoTile", 1)) }
    // 自动择优的显存余量档(透传 -A): -1=自适应(默认)/0=不扣/1=扣1档/2=扣2档
    var mnnAutoTileMargin by rememberSaveable { mutableIntStateOf(sp.getInt("mnnAutoTileMargin", -1)) }

    var keepScreen by rememberSaveable { mutableStateOf(sp.getBoolean("keepScreen", false)) }
    var prePng by rememberSaveable { mutableStateOf(sp.getBoolean("PrePng", true)) }
    var preFrame by rememberSaveable { mutableStateOf(sp.getBoolean("PreFrame", true)) }
    var autoSave by rememberSaveable { mutableStateOf(sp.getBoolean("autoSave", false)) }
    var useCPU by rememberSaveable { mutableStateOf(sp.getBoolean("useCPU", false)) }
    var showFinalCommand by rememberSaveable { mutableStateOf(sp.getBoolean("showFinalCommand", false)) }
    var useCustomLabel by rememberSaveable { mutableStateOf(sp.getBoolean("useCustomLabel", false)) }
    // 0=跟随系统 / 1=浅色 / 2=深色, 与 Theme.kt 的 AppTheme(colorMode) 取值一致
    var themeMode by rememberSaveable { mutableIntStateOf(sp.getInt("themeMode", 0).coerceIn(0, 2)) }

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

    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var showTileError by rememberSaveable { mutableStateOf(false) }
    var showResetConfirmation by rememberSaveable { mutableStateOf(false) }

    val displayLabels = this@SettingsContent.displayLabels.toList()

    val defaultClassicalFilters = getString(R.string.default_classical_filters)
    val defaultMagickFilters = getString(R.string.default_magick_filters)
    val initialExplicitDraft = remember(sp) {
        ExplicitSettingsDraft.fromPreferences(sp, defaultClassicalFilters, defaultMagickFilters)
    }
    var savedExplicitDraft by remember { mutableStateOf(initialExplicitDraft) }
    val currentExplicitDraft = ExplicitSettingsDraft(
        tileSize = tileSize,
        savePath = savePath,
        extraCommand = extraCommand,
        classicalFilters = classicalFilters,
        magickFilters = magickFilters,
        extraPath = extraPath,
    )
    val hasUnsavedChanges = currentExplicitDraft != savedExplicitDraft

    val formatOptions = resources.getStringArray(R.array.format).toList()
    val dirFormatOptions = resources.getStringArray(R.array.dir_output_format).toList()
    val nameOptions = resources.getStringArray(R.array.name).toList()
    val name2Options = resources.getStringArray(R.array.name2).toList()
    val orientationOptions = resources.getStringArray(R.array.oriental_item).toList()
    val notifyOptions = resources.getStringArray(R.array.notify_item).toList()

    val saveDraft: () -> Unit = {
        showTileError = parseTileSizeInput(tileSize) == null
        if (saveSettings(
                sp, SettingsSnapshot(
                    selectCommand, tileSize, decensor, extraCommand,
                    classicalFilters, magickFilters, extraPath, savePath,
                    keepScreen, prePng, preFrame, autoSave, useCPU,
                    showFinalCommand, useCustomLabel, format,
                    dirOutputFormat, name, name2, orientation, notify,
                    mnnBackend, mnnsrLoadOpt,
                ),
            )
        ) {
            val persistedDraft = ExplicitSettingsDraft.fromPreferences(
                sp,
                defaultClassicalFilters,
                defaultMagickFilters,
            )
            tileSize = persistedDraft.tileSize
            savePath = persistedDraft.savePath
            extraCommand = persistedDraft.extraCommand
            classicalFilters = persistedDraft.classicalFilters
            magickFilters = persistedDraft.magickFilters
            extraPath = persistedDraft.extraPath
            savedExplicitDraft = persistedDraft
            focusManager.clearFocus()
            showSnackbar(getString(R.string.save_succeed))
        }
    }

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
                    .fillMaxHeight()
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .overScrollVertical()
                    .nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(bottom = if (hasUnsavedChanges) 88.dp else 16.dp),
            ) {
                item(key = "save_policy") {
                    Text(
                        text = getString(R.string.ui_settings_save_policy),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    )
                }
                item(key = "appearance") {
                    SmallTitle(getString(R.string.ui_appearance))
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        OverlayDropdownPreference(
                            items = listOf(
                                getString(R.string.ui_theme_system),
                                getString(R.string.ui_theme_light),
                                getString(R.string.ui_theme_dark),
                            ),
                            selectedIndex = themeMode,
                            title = getString(R.string.ui_theme_mode),
                            onSelectedIndexChange = {
                                themeMode = it
                                sp.edit().putInt("themeMode", it).applyAndReload(activity)
                            },
                        )
                    }
                }
                item(key = "general") {
                SmallTitle(getString(R.string.ui_general_settings))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    Text(
                        text = getString(R.string.ui_tile_size_hint),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp),
                    )
                    TextField(
                        value = tileSize,
                        onValueChange = { tileSize = it; showTileError = false },
                        label = getString(R.string.tile_size),
                        useLabelAsPlaceholder = false,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    )
                    if (showTileError || (tileSize.isNotEmpty() && parseTileSizeInput(tileSize) == null)) {
                        Text(
                            text = getString(R.string.ui_tile_size_error),
                            color = MiuixTheme.colorScheme.error,
                            style = MiuixTheme.textStyles.footnote1,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    SwitchPreference(
                        title = getString(R.string.keep_screen),
                        checked = keepScreen,
                        onCheckedChange = {
                            keepScreen = it
                            sp.edit().putBoolean("keepScreen", it).applyAndReload(activity)
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.preprocess_to_png),
                        checked = prePng,
                        onCheckedChange = {
                            prePng = it
                            sp.edit().putBoolean("PrePng", it).applyAndReload(activity)
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.preprocess_frames),
                        checked = preFrame,
                        onCheckedChange = {
                            preFrame = it
                            sp.edit().putBoolean("PreFrame", it).applyAndReload(activity)
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.use_cpu),
                        checked = useCPU,
                        onCheckedChange = {
                            useCPU = it
                            sp.edit().putBoolean("useCPU", it).applyAndReload(activity)
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.auto_save),
                        checked = autoSave,
                        onCheckedChange = {
                            autoSave = it
                            sp.edit().putBoolean("autoSave", it).applyAndReload(activity)
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.show_final_command),
                        checked = showFinalCommand,
                        onCheckedChange = {
                            showFinalCommand = it
                            sp.edit().putBoolean("showFinalCommand", it).applyAndReload(activity)
                        },
                    )
                }

                }
                item(key = "mnn") {
                SmallTitle(getString(R.string.mnn_settings))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    SwitchPreference(
                        title = getString(R.string.decensor),
                        checked = decensor,
                        onCheckedChange = {
                            decensor = it
                            sp.edit().putBoolean("decensor", it).applyAndReload(activity)
                        },
                    )
                    OverlayDropdownPreference(
                        items = MNN_BACKEND_ITEMS,
                        selectedIndex = MNN_BACKEND_VALUES.indexOf(mnnBackend.toIntOrNull() ?: 3)
                            .let { if (it >= 0) it else MNN_BACKEND_VALUES.indexOf(3) },
                        title = getString(R.string.mnn_backend),
                        onSelectedIndexChange = {
                            mnnBackend = MNN_BACKEND_VALUES[it].toString()
                            sp.edit().putInt("mnnBackend", MNN_BACKEND_VALUES[it]).applyAndReload(activity)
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
                        title = getString(R.string.mnn_tune_mode),
                        enabled = !isVulkanBackend,
                        summary = if (isVulkanBackend) getString(R.string.ui_tuning_requires_opencl) else null,
                        onSelectedIndexChange = {
                            val value = tuneModeOrder[it]
                            mnnTuneMode = value
                            sp.edit().putInt("mnnTuneMode", value).applyAndReload(activity)
                        },
                    )
                    SwitchPreference(
                        title = getString(R.string.mnn_load_opt),
                        checked = mnnsrLoadOpt == 1,
                        onCheckedChange = {
                            mnnsrLoadOpt = if (it) 1 else 0
                            sp.edit().putInt("mnnsrLoadOpt", mnnsrLoadOpt).applyAndReload(activity)
                        },
                    )
                    // 缩小插值(CLI -I): 仅在"模型输出倍率 > 目标倍率"时生效(x4 模型配 -s 2/3),
                    // 放大恒用 CUBIC。AREA 是精确 2×2 面积平均(混叠最小), LANCZOS4 更锐但
                    // 高对比边缘易振铃/摩尔纹。默认 AREA, 不注入 -I 以保持历史输出不变。
                    val downscaleInterpItems = listOf(getString(R.string.ui_interp_area), getString(R.string.ui_interp_lanczos), "CUBIC")
                    OverlayDropdownPreference(
                        items = downscaleInterpItems,
                        selectedIndex = mnnDownscaleInterp.coerceIn(0, downscaleInterpItems.size - 1),
                        title = getString(R.string.ui_downscale_interpolation),
                        summary = getString(R.string.ui_downscale_interpolation_hint),
                        onSelectedIndexChange = {
                            mnnDownscaleInterp = it
                            sp.edit().putInt("mnnsrDownscaleInterp", it).applyAndReload(activity)
                        },
                    )
                    // 最大切块模式(默认自动择优; 手动模式使用固定切块值):
                    // 自动 = CLI -a 探测最大可用 tile(结果按模型+后端缓存, 首跑有探测成本);
                    // 手动 = 固定用下方滑杆值。
                    // 下拉项文案保持短: 折叠态只显示选中项, 括号里的说明会把行撑长
                    val autoTileItems = listOf(getString(R.string.ui_tile_manual), getString(R.string.ui_tile_auto))
                    OverlayDropdownPreference(
                        items = autoTileItems,
                        selectedIndex = if (mnnAutoTile == 1) 1 else 0,
                        title = getString(R.string.ui_tile_mode),
                        onSelectedIndexChange = {
                            mnnAutoTile = it
                            sp.edit().putInt("mnnAutoTile", it).applyAndReload(activity)
                        },
                    )
                    // 自动择优模式隐藏固定切块滑杆(-t 回落值冻结为上次保存值, 切回手动可再调)
                    // 探测余量(仅自动择优下显示, 透传 CLI -A): 默认自适应(水位贴近单次分配上限
                    // 10% 内才扣 1 档)已真机验收; 个别机型探测值不稳时用固定扣档换稳健性。
                    // 联动项的出现/消失用 AnimatedVisibility(miuix demo 的做法), 避免整块设置跳变
                    AnimatedVisibility(visible = mnnAutoTile == 1) {
                        Column {
                            val marginItems = listOf(getString(R.string.ui_margin_auto), getString(R.string.ui_margin_none), getString(R.string.ui_margin_one), getString(R.string.ui_margin_two))
                            OverlayDropdownPreference(
                                items = marginItems,
                                selectedIndex = (mnnAutoTileMargin + 1).coerceIn(0, marginItems.size - 1),
                                title = getString(R.string.ui_probe_margin),
                                onSelectedIndexChange = {
                                    mnnAutoTileMargin = it - 1
                                    sp.edit().putInt("mnnAutoTileMargin", mnnAutoTileMargin).applyAndReload(activity)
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
                                sp.edit().putInt("maxTileSize", v).applyAndReload(activity)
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
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    OverlayDropdownPreference(
                        items = formatOptions,
                        selectedIndex = format,
                        title = getString(R.string.save_format),
                        onSelectedIndexChange = {
                            format = it
                            sp.edit().putInt("format", it).applyAndReload(activity)
                        },
                    )
                    OverlayDropdownPreference(
                        items = dirFormatOptions,
                        selectedIndex = dirOutputFormat,
                        title = getString(R.string.multi_output_format),
                        onSelectedIndexChange = {
                            dirOutputFormat = it
                            sp.edit().putInt("dirOutputFormat", it).applyAndReload(activity)
                        },
                    )
                    OverlayDropdownPreference(
                        items = nameOptions,
                        selectedIndex = name,
                        title = getString(R.string.save_name),
                        onSelectedIndexChange = {
                            name = it
                            sp.edit().putInt("name", it).applyAndReload(activity)
                        },
                    )
                    OverlayDropdownPreference(
                        items = name2Options,
                        selectedIndex = name2,
                        title = getString(R.string.save_name2),
                        onSelectedIndexChange = {
                            name2 = it
                            sp.edit().putInt("name2", it).applyAndReload(activity)
                        },
                    )
                    OverlayDropdownPreference(
                        items = orientationOptions,
                        selectedIndex = orientation,
                        title = getString(R.string.orientation),
                        onSelectedIndexChange = {
                            orientation = it
                            sp.edit().putInt("ORIENTATION", it).applyAndReload(activity)
                        },
                    )
                    OverlayDropdownPreference(
                        items = notifyOptions,
                        selectedIndex = notify,
                        title = getString(R.string.notify),
                        onSelectedIndexChange = {
                            notify = it
                            sp.edit().putInt("notify", it).applyAndReload(activity)
                        },
                    )
                    TextField(
                        value = savePath,
                        onValueChange = { savePath = it },
                        label = getString(R.string.save_path),
                        useLabelAsPlaceholder = false,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                }

                }
                item(key = "label") {
                SmallTitle(getString(R.string.ui_command_display))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    SwitchPreference(
                        title = getString(R.string.use_custom_label),
                        checked = useCustomLabel,
                        onCheckedChange = {
                            useCustomLabel = it
                            sp.edit().putBoolean("useCustomLabel", it).applyAndReload(activity)
                        },
                    )
                    ArrowPreference(
                        title = getString(R.string.ui_edit_model_labels),
                        onClick = {
                            startActivity(Intent(activity, LabelEditorActivity::class.java))
                        },
                    )
                }

                }
                item(key = "hide") {
                SmallTitle(getString(R.string.hide_programs_title))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    HIDDEN_PROGRAM_ITEMS.forEach { (program, titleRes) ->
                        CheckboxPreference(
                            title = getString(titleRes),
                            checked = program in hiddenPrograms,
                            onCheckedChange = { checked ->
                                if (checked) hiddenPrograms.add(program) else hiddenPrograms.remove(program)
                                sp.edit().putStringSet("hiddenPrograms", hiddenPrograms.toSet()).applyAndReload(activity)
                            },
                        )
                    }
                }

                }
                item(key = "advanced_toggle") {
                    Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                        SwitchPreference(
                            title = getString(R.string.ui_advanced_settings),
                            summary = getString(R.string.ui_advanced_settings_hint),
                            checked = advancedExpanded,
                            onCheckedChange = { advancedExpanded = it },
                        )
                    }
                }
                if (advancedExpanded) {
                item(key = "command") {
                    SmallTitle(getString(R.string.ui_advanced_commands))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    OverlayDropdownPreference(
                        items = displayLabels,
                        selectedIndex = selectCommand.coerceIn(0, displayLabels.lastIndex.coerceAtLeast(0)),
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
                        useLabelAsPlaceholder = false,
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
                item(key = "interp") {
                SmallTitle(getString(R.string.interpolation))
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                ) {
                    TextField(
                        value = classicalFilters,
                        onValueChange = { classicalFilters = it },
                        label = getString(R.string.classical_interpolation),
                        useLabelAsPlaceholder = false,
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
                        useLabelAsPlaceholder = false,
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
                        useLabelAsPlaceholder = false,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                }

                }
                item(key = "reset") {
                    TextButton(
                        text = getString(R.string.reset),
                        onClick = { showResetConfirmation = true },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    )
                }
                }
            }
            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(listState),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight(),
            )
            if (hasUnsavedChanges) {
                Button(
                    onClick = saveDraft,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 20.dp, bottom = 16.dp),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(getString(R.string.save))
                }
            }
        }
    }
    OverlayDialog(
        show = showResetConfirmation,
        title = getString(R.string.reset),
        summary = getString(R.string.ui_reset_confirmation),
        onDismissRequest = { showResetConfirmation = false },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            TextButton(
                text = getString(android.R.string.cancel),
                onClick = { showResetConfirmation = false },
                modifier = Modifier.weight(1f),
            )
            TextButton(
                text = getString(R.string.reset),
                colors = ButtonDefaults.textButtonColorsPrimary(),
                modifier = Modifier.weight(1f),
                onClick = {
                    selectCommand = 2
                    tileSize = "0"; maxTileSize = "256"
                    decensor = false; extraCommand = ""; extraPath = ""; savePath = ""
                    classicalFilters = getString(R.string.default_classical_filters)
                    magickFilters = getString(R.string.default_magick_filters)
                    keepScreen = false; prePng = true; preFrame = true
                    useCPU = false; autoSave = false; showFinalCommand = false; useCustomLabel = false
                    format = 0; dirOutputFormat = 0; name = 0; name2 = 0; orientation = 0; notify = 0
                    mnnBackend = "3"; mnnsrLoadOpt = 0
                    mnnTuneMode = CommandParams.DEFAULT_TUNE_MODE
                    mnnAutoTile = 1; mnnAutoTileMargin = -1; mnnDownscaleInterp = 0
                    themeMode = 0
                    hiddenPrograms.clear()
                    sp.edit()
                        .remove("mnnTuneMode")
                        .remove("themeMode")
                        .remove("tuneModels")
                        .remove("mnnAutoTileMargin")
                        .putInt("mnnAutoTile", 1)
                        .putInt("mnnsrDownscaleInterp", 0)
                        .putInt("maxTileSize", 256)
                        .putStringSet("hiddenPrograms", emptySet())
                        .apply()
                    saveDraft()
                    activity.applySelectCommand(2.coerceAtMost(activity.displayLabels.lastIndex.coerceAtLeast(0)))
                    showResetConfirmation = false
                },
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

private data class ExplicitSettingsDraft(
    val tileSize: String,
    val savePath: String,
    val extraCommand: String,
    val classicalFilters: String,
    val magickFilters: String,
    val extraPath: String,
) {
    companion object {
        fun fromPreferences(
            sp: SharedPreferences,
            defaultClassicalFilters: String,
            defaultMagickFilters: String,
        ) = ExplicitSettingsDraft(
            tileSize = sp.getInt("tileSize", 0).toString(),
            savePath = sp.getString("savePath", "") ?: "",
            extraCommand = sp.getString("extraCommand", "") ?: "",
            classicalFilters = sp.getString("classicalFilters", defaultClassicalFilters)
                ?: defaultClassicalFilters,
            magickFilters = CommandListManager.sanitizeMagickFilters(
                (sp.getString("magickFilters", defaultMagickFilters) ?: defaultMagickFilters)
                    .split(Regex("\\s+")).toTypedArray(),
            ).joinToString(" "),
            extraPath = sp.getString("extraPath", "") ?: "",
        )
    }
}

/** 保存设置(隐藏程序列表在勾选变化时即时持久化, 不在此重复写) */
private fun MainActivity.saveSettings(sp: SharedPreferences, s: SettingsSnapshot): Boolean {
    // 两个目录先校验: 旧实现把校验夹在 put 中间并提前 return, 于是只要路径非法
    // (目录被删/写成了文件名), 同一批里已 put 的十余项全部丢失(editor 从未 apply),
    // 而界面本地 state 仍显示"已改", 重启后回到旧值。
    val tileSizeV = parseTileSizeInput(s.tileSize)
    if (tileSizeV == null) {
        showSnackbar(getString(R.string.ui_tile_size_error))
        return false
    }
    val extraPathV = s.extraPath.trim()
    val savePathV = s.savePath.trim()
    if (folderHasErr(extraPathV)) return false
    if (folderHasErr(savePathV)) return false

    val editor = sp.edit()

    editor.putInt("tileSize", tileSizeV)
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
    reloadSettingsFromPreferences()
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

internal fun parseTileSizeInput(value: String): Int? =
    value.trim().toIntOrNull()?.takeIf { it == 0 || it >= 32 }

private fun SharedPreferences.Editor.applyAndReload(activity: MainActivity) {
    apply()
    activity.reloadSettingsFromPreferences()
}
