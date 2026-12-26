@file:OptIn(ExperimentalScrollBarApi::class)

package com.tumuyan.ncnn.realsr

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TextButton
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.Resolution
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.menu.OverlayDropdownMenu
import top.yukonga.miuix.kmp.menu.OverlayIconCascadingDropdownMenu
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TooltipBox
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlin.math.roundToInt

@Composable
internal fun MainActivity.HomeContent(isWideScreen: Boolean) {
    val listState = rememberLazyListState()
    Column(Modifier.fillMaxSize()) {
        val topAppBarScrollBehavior = MiuixScrollBehavior()
        AdaptiveTopAppBar(
            title = getString(R.string.app_name),
            isWideScreen = isWideScreen,
            scrollBehavior = topAppBarScrollBehavior,
            actions = {
                // 进度展示(位于停止/分享按钮左边)
                if (busy || fileOperationActive) {
                    Text(
                        text = fileOperationText.ifEmpty { progressText }.ifEmpty { getString(R.string.busy) },
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .widthIn(max = 120.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // 纯图标按钮补 tooltip(miuix demo 的做法; contentDescription 仍保留供无障碍)
                TooltipBox(text = getString(if (busy || fileOperationActive) R.string.home_stop else R.string.home_share)) {
                    IconButton(
                        onClick = {
                            if (fileOperationActive) cancelFileOperation() else if (busy) stopCommand() else shareImage(if (inputIsGifAnimation) "output.gif" else "output.png")
                        },
                        // 处理中显示"停止"(始终可点);空闲时仅处理成功后允许分享
                        enabled = busy || fileOperationActive || shareEnabled,
                    ) {
                        if (busy || fileOperationActive) Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1), getString(R.string.home_stop)) else Icon(rememberSymbolPainter(MiuixIcons.Symbol.Share), getString(R.string.home_share))
                    }
                }
                // More 菜单:恢复旧版缺失的工具命令
                TooltipBox(text = getString(R.string.home_more)) {
                    OverlayIconCascadingDropdownMenu(
                        entry = DropdownEntry(
                            enabled = !busy && !fileOperationActive && assetsReady,
                            items = listOf(
                                DropdownItem(text = getString(R.string.home_image_tools), enabled = hasInput, children = listOf(
                                DropdownItem(text = getString(R.string.menu_avir2), onClick = {
                                    runMenuCommand("./resize-ncnn -i input.png -o output.png  -m avir -s 0.5")
                                }),
                                DropdownItem(text = getString(R.string.menu_nearest4), onClick = {
                                    runMenuCommand("./resize-ncnn -i input.png -o output.png  -m nearest -s 4")
                                }),
                                DropdownItem(text = getString(R.string.menu_de_nearest), onClick = {
                                    runMenuCommand("./resize-ncnn -i input.png -o output.png  -m de-nearest")
                                }),
                                DropdownItem(text = getString(R.string.menu_de_nearest2), onClick = {
                                    runMenuCommand("./resize-ncnn -i input.png -o output.png  -m de-nearest2")
                                }),
                                DropdownItem(text = getString(R.string.menu_perfectpixel), onClick = {
                                    runMenuCommand("./resize-ncnn -i input.png -o output.png  -m perfectpixel -s 0")
                                }),
                                DropdownItem(text = getString(R.string.menu_perfectpixel1), onClick = {
                                    runMenuCommand("./resize-ncnn -i input.png -o output.png  -m perfectpixel -s 1")
                                }),
                                DropdownItem(text = getString(R.string.menu_perfectpixel2), onClick = {
                                    runMenuCommand("./resize-ncnn -i input.png -o output.png  -m perfectpixel -s 5")
                                }),
                                DropdownItem(text = getString(R.string.menu_magick2), onClick = {
                                    runMenuCommand("./magick input.png -resize 50% output.png")
                                }),
                                DropdownItem(text = getString(R.string.menu_magick3), onClick = {
                                    runMenuCommand("./magick input.png -resize 33.33% output.png")
                                }),
                                DropdownItem(text = getString(R.string.menu_magick4), onClick = {
                                    runMenuCommand("./magick input.png -resize 25% output.png")
                                }),
                                )),
                                DropdownItem(text = getString(R.string.home_task_files), children = listOf(
                                DropdownItem(text = getString(R.string.menu_out2in), enabled = shareEnabled, onClick = {
                                    if (inputIsGifAnimation) {
                                        showSnackbar(getString(R.string.not_support_animation))
                                    } else {
                                        outputFile?.let { handleSelectedImages(arrayListOf(android.net.Uri.fromFile(it))) }
                                    }
                                }),
                                DropdownItem(text = getString(R.string.menu_in), onClick = { runMenuCommand("in") }),
                                DropdownItem(text = getString(R.string.menu_out), enabled = shareEnabled, onClick = { runMenuCommand("out") }),
                                )),
                                DropdownItem(text = getString(R.string.home_diagnostics), children = listOf(
                                DropdownItem(text = getString(R.string.menu_bench_mark), onClick = { runBenchmark() }),
                                DropdownItem(text = getString(R.string.menu_reset_cache), onClick = {
                                    runMenuCommand(MainActivity.CMD_RESET_CACHE)
                                }),
                                )),
                            ),
                        ),
                    ) {
                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.More), getString(R.string.home_more))
                    }
                }
            },
        )
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (shouldUseTwoColumnHome(isWideScreen, maxWidth)) {
                val availableHeight = maxHeight
                Row(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    HomeControls(availableHeight, Modifier.width(360.dp).fillMaxHeight())
                    BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                        val previewHeight = (maxHeight - 160.dp).coerceIn(320.dp, 720.dp)
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                            item(key = "preview") { HomePreview(maxImageHeight = previewHeight) }
                        }
                    }
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize()
                            .overScrollVertical(onOffsetChanged = { topAppBarScrollBehavior.state.overscrollOffset = it })
                            .nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
                        overscrollEffect = null,
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
                    ) {
                        item(key = "commands") { HomeCommandCard() }
                        item(key = "actions") { HomeActions() }
                        item(key = "preview") { HomePreview(420.dp) }
                        item(key = "log") { CollapsibleHomeLog() }
                    }
                    VerticalScrollBar(
                        adapter = rememberScrollBarAdapter(listState),
                        topAppBarScrollBehavior = topAppBarScrollBehavior,
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

private val HomeTwoColumnMinimumWidth = 360.dp + 16.dp + 32.dp + 320.dp

internal fun shouldUseTwoColumnHome(isWideScreen: Boolean, availableWidth: Dp): Boolean =
    isWideScreen && availableWidth >= HomeTwoColumnMinimumWidth

@Composable
private fun MainActivity.HomeCommandCard() {
    Column(Modifier.fillMaxWidth()) {
        SmallTitle(getString(R.string.home_plan_title))
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
        ) {
        val cmds = command
        // 三维结构用"未备注"的原始标签解析(自定义备注只影响模型名称显示,
        // 不污染 x<数字> 锚点划分倍率/参数)。
        // **必须与 cmds 同源过滤**: cmds 已按 hiddenPrograms 过滤, 而
        // getDisplayLabels() 返回的是全量列表, 两者按下标配对会整体错位
        // (隐藏任一程序后"选 A 跑 B")。remember 的键用 cmds/hiddenPrograms,
        // 避免每帧拿到新数组导致 dims 反复重算。
        val clm = commandListManager
        val baseLabels = remember(cmds, hiddenPrograms, clm) {
            clm?.getFilteredLabels(hiddenPrograms, false) ?: displayLabels
        }
        val dims = remember(baseLabels, cmds) {
            baseLabels.mapIndexed { i, l -> parseLabelDims(l, cmds?.getOrNull(i) ?: "") }
        }
        val models = remember(dims) { dims.map { it.first }.distinct() }
        // 模型显示名: 该模型存在自定义备注时显示备注, 否则显示硬编码模型名
        val modelDisplayNames = remember(models, dims, displayLabels, baseLabels) {
            models.map { m ->
                val idx = dims.indexOfFirst { it.first == m }
                if (idx >= 0 && displayLabels.getOrNull(idx) != baseLabels.getOrNull(idx)) {
                    displayLabels[idx]
                } else m
            }
        }
        val modelsWithScales = remember(dims) {
            models.associateWith { commandScaleOptions(dims, it) }
        }
        val selected = dims.getOrNull(selectCommand)
        val selModel = selected?.first ?: models.firstOrNull().orEmpty()
        val selModelIdx = models.indexOf(selModel)
        val scalesByModel = modelsWithScales
        val scales = scalesByModel[selModel].orEmpty()
        val selScale = selected?.second.orEmpty()
        val selScaleIdx = scales.indexOf(selScale)
        val paramsList = dims.filter { it.first == selModel && it.second == selScale }
            .map { it.third }.distinct()
        val selParamsIdx = paramsList.indexOf(selected?.third.orEmpty())
        // 当前模型+倍率下是否带第三参数(降噪/Anime4k 模型变体等)
        val hasParams = paramsList.isNotEmpty() && paramsList.any { it.isNotEmpty() }
        // 动态判断第三参数名称: 含 noise/denoise → 降噪; 含 ACNet/ARNet/ArtCNN/FSRCNNX(Anime4k 模型变体) → 算法; 其他 → 参数
        val paramsTitle = when {
            paramsList.any { it.contains("noise") || it.contains("denoise") } -> getString(R.string.select_noise)
            paramsList.any { it.contains("ACNet") || it.contains("ARNet") || it.contains("ArtCNN") || it.contains("FSRCNNX") } -> getString(R.string.select_processor)
            else -> getString(R.string.select_params)
        }
        val selParams = paramsList.getOrNull(selParamsIdx) ?: ""
        // 根据点击的三维值直接计算目标命令索引(不依赖重组前旧状态, 避免切换两次才生效)
        fun indexOfDims(model: String, scale: String, params: String): Int =
            dims.indexOfFirst { it.first == model && it.second == scale && it.third == params }
        // 模型
        OverlayDropdownMenu(
            entry = DropdownEntry(
                items = models.mapIndexed { i, m ->
                    DropdownItem(
                        text = modelDisplayNames.getOrElse(i) { m },
                        selected = i == selModelIdx,
                        onClick = {
                            val newScales = scalesByModel[m] ?: emptyList()
                            val newScale = newScales.firstOrNull() ?: ""
                            val newParamsList = dims.filter { it.first == m && it.second == newScale }
                                .map { it.third }.distinct()
                            val newParams = newParamsList.firstOrNull() ?: ""
                            val idx = indexOfDims(m, newScale, newParams)
                            if (idx >= 0) applySelectCommand(idx)
                        },
                    )
                },
            ),
            title = getString(R.string.current_model),
            summary = modelDisplayNames.getOrElse(selModelIdx) { selModel },
            startAction = {
                Icon(
                    modifier = Modifier.padding(end = 16.dp),
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Ai),
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onBackground,
                )
            },
        )
        // 放大倍率
        OverlayDropdownMenu(
            entry = DropdownEntry(
                items = scales.mapIndexed { i, s ->
                    DropdownItem(
                        text = s.ifEmpty { "-" },
                        selected = i == selScaleIdx,
                        onClick = {
                            val newParamsList = dims.filter { it.first == selModel && it.second == s }
                                .map { it.third }.distinct()
                            val newParams = newParamsList.firstOrNull() ?: ""
                            val idx = indexOfDims(selModel, s, newParams)

                            if (idx >= 0) applySelectCommand(idx)
                        },
                    )
                },
            ),
            title = getString(R.string.select_scale),
            summary = selScale.ifEmpty { "-" },
            startAction = {
                Icon(
                    modifier = Modifier.padding(end = 16.dp),
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Resolution),
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onBackground,
                )
            },
        )
        // 其他参数(仅当该模型+倍率存在第三参数时显示, 如降噪/处理器);
        // 联动项用 AnimatedVisibility 淡入淡出(miuix demo 的做法), 避免整块下拉跳变
        AnimatedVisibility(visible = hasParams) {
            OverlayDropdownMenu(
                entry = DropdownEntry(
                    items = paramsList.mapIndexed { i, p ->
                        DropdownItem(
                            text = p.ifEmpty { "-" },
                            selected = i == selParamsIdx,
                            onClick = {
                                val idx = indexOfDims(selModel, selScale, p)

                                if (idx >= 0) applySelectCommand(idx)
                            },
                        )
                    },
                ),
                title = paramsTitle,
                summary = selParams.ifEmpty { "-" },
                startAction = {
                    Icon(
                        modifier = Modifier.padding(end = 16.dp),
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Tune),
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onBackground,
                    )
                },
            )
        }
        }
    }
}

@Composable
private fun MainActivity.HomeActions() {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = { openImagePicker() }, modifier = Modifier.weight(1f),
            enabled = !busy && !fileOperationActive && assetsReady) { Text(getString(R.string.open)) }
        Button(onClick = { runSelectedCommand() }, modifier = Modifier.weight(1f),
            enabled = !busy && !fileOperationActive && hasInput && assetsReady && command?.getOrNull(selectCommand) != null,
            colors = ButtonDefaults.buttonColorsPrimary()) { Text(getString(R.string.run)) }
        Button(onClick = { saveOutput() }, modifier = Modifier.weight(1f),
            enabled = !busy && !fileOperationActive && shareEnabled) { Text(getString(R.string.save)) }
    }
}

@Composable
private fun MainActivity.HomeStatus(showCompare: Boolean) {
    val status = when {
        assetsPreparationFailed -> getString(R.string.file_assets_failed)
        !assetsReady -> getString(R.string.assets_preparing)
        taskFeedback.isNotBlank() -> taskFeedback
        shareEnabled -> getString(R.string.home_result_ready)
        else -> ""
    }
    val dimensions = imageDimensions
    if (status.isEmpty() && dimensions == null) return

    val cmds = command
    val baseLabels = remember(cmds, hiddenPrograms, commandListManager) {
        commandListManager?.getFilteredLabels(hiddenPrograms, false) ?: displayLabels
    }
    val selectedLabel = baseLabels.getOrNull(selectCommand).orEmpty()
    val selectedScale = parseLabelDims(selectedLabel, cmds?.getOrNull(selectCommand).orEmpty()).second
    val scaleFactor = selectedScale.removePrefix("x").toIntOrNull()?.takeIf { it > 0 }
    val secondary = when {
        shareEnabled -> sourceImageDimensions?.let {
            getString(R.string.home_original_dimensions, it.first, it.second)
        }
        hasInput && dimensions != null && scaleFactor != null ->
            getString(
                R.string.home_output_estimate,
                dimensions.first.toLong() * scaleFactor,
                dimensions.second.toLong() * scaleFactor,
            )
        else -> null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(tween(220))
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (dimensions != null) {
                Text(
                    getString(R.string.preview_dimensions, dimensions.first, dimensions.second),
                    style = MiuixTheme.textStyles.body1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (secondary != null) {
                Text(
                    secondary,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (status.isNotEmpty()) Text(status, style = MiuixTheme.textStyles.main)
            if (taskFailed && hasInput && assetsReady) {
                TextButton(text = getString(R.string.run), onClick = { runSelectedCommand() })
            } else if (shareEnabled && outputSavePath.isNotBlank()) {
                Text(outputSavePath, style = MiuixTheme.textStyles.body1,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
        if (showCompare) {
            TextButton(
                text = getString(R.string.preview_fullscreen),
                onClick = { previewFullscreen = true },
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

@Composable
private fun MainActivity.HomePreview(maxImageHeight: Dp) {
    val showEmptyPreview = imagePath == null && !previewUnavailable && !hasInput
    val showImage = showImagePreview && imagePath != null
    val hasStage = showImage || previewUnavailable || showEmptyPreview
    val hasStatus = assetsPreparationFailed || !assetsReady || taskFeedback.isNotBlank() ||
        shareEnabled || imageDimensions != null
    if (!hasStage && !hasStatus) return

    val isProcessing = busy || fileOperationActive
    val previewViewRef = remember { arrayOfNulls<SubsamplingScaleImageView>(1) }
    Column(Modifier.fillMaxWidth()) {
        SmallTitle(getString(R.string.home_preview_title))
        Card(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        if (hasStage) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, top = 8.dp),
            ) {
                val dimensions = imageDimensions
                val stageHeight = if (showImage && dimensions != null && dimensions.first > 0 && dimensions.second > 0) {
                    val aspect = dimensions.second.toFloat() / dimensions.first.toFloat()
                    (maxWidth * aspect).coerceIn(160.dp, maxImageHeight.coerceAtLeast(160.dp))
                } else if (showEmptyPreview) {
                    236.dp
                } else {
                    220.dp
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(stageHeight)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainerHigh),
                ) {
                    val path = imagePath
                    if (showImage && path != null) {
                        key(path, imageRevision) {
                            AndroidView(
                                factory = { ctx ->
                                    SubsamplingScaleImageView(ctx).apply {
                                        setMinimumDpi(40)
                                        setImage(ImageSource.uri(path))
                                        contentDescription = getString(if (shareEnabled) R.string.preview_after else R.string.preview_before)
                                        previewViewRef[0] = this
                                    }
                                },
                                update = { view -> previewViewRef[0] = view },
                                onRelease = { view ->
                                    if (previewViewRef[0] === view) previewViewRef[0] = null
                                    view.recycle()
                                },
                                modifier = Modifier.matchParentSize(),
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .matchParentSize()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (showEmptyPreview) {
                                Box(
                                    modifier = Modifier
                                        .size(72.dp)
                                        .clip(CircleShape)
                                        .background(MiuixTheme.colorScheme.primaryContainer),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Image),
                                        contentDescription = null,
                                        modifier = Modifier.size(36.dp),
                                        tint = MiuixTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                                Text(
                                    getString(R.string.home_preview_empty),
                                    modifier = Modifier.padding(top = 16.dp),
                                    style = MiuixTheme.textStyles.body1,
                                    color = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                                )
                                Text(
                                    getString(R.string.home_preview_empty_hint),
                                    modifier = Modifier.padding(top = 4.dp),
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    textAlign = TextAlign.Center,
                                )
                            } else {
                                Icon(
                                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Image),
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp),
                                    tint = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                                )
                                Text(
                                    getString(R.string.preview_unavailable),
                                    modifier = Modifier.padding(top = 8.dp),
                                    style = MiuixTheme.textStyles.body1,
                                    color = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                                )
                            }
                        }
                    }
                    PreviewProcessingVisibility(
                        visible = isProcessing && showImage,
                        imageView = previewViewRef[0],
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
        HomeStatus(showCompare = shareEnabled && showImage && !isProcessing)
        }
    }
}

internal fun processingFraction(text: String): Float? = text.takeIf { it.endsWith('%') }
    ?.dropLast(1)?.toFloatOrNull()?.takeIf { it in 0f..100f }?.div(100f)

/**
 * 单独一层: Card 内容自带 ColumnScope, 在嵌套的 Box 中直接调用 AnimatedVisibility 会被
 * ColumnScope 扩展的隐式接收者截胡(DSL_SCOPE_VIOLATION); 提成 MainActivity 扩展后,
 * 这里只剩顶层 AnimatedVisibility, 相位与 matchParentSize 都显式传入。
 */
@Composable
private fun MainActivity.PreviewProcessingVisibility(
    visible: Boolean,
    imageView: SubsamplingScaleImageView?,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(240)),
    ) {
        ProcessingIndicator(imageView)
    }
}

@Composable
private fun MainActivity.ProcessingIndicator(imageView: SubsamplingScaleImageView?) {
    val fraction = if (busy && !fileOperationActive) processingFraction(progressText) else null
    val transition = rememberInfiniteTransition(label = "processingOverlay")
    // Slow breathing scrim + a soft light sweep keep the stage alive while a tile is busy.
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "processingPulse",
    )
    val sweepPosition by transition.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing)),
        label = "processingSweep",
    )
    // Indeterminate: arc length breathes while the whole dial rotates.
    val indeterminateSweep by transition.animateFloat(
        initialValue = 84f,
        targetValue = 156f,
        animationSpec = infiniteRepeatable(
            tween(1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "processingArc",
    )
    // Determinate: follow the real percentage from the task, never snap.
    val progressSweep by animateFloatAsState(
        targetValue = fraction?.times(360f) ?: 0f,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "processingProgress",
    )
    val arcSweep = if (fraction != null) progressSweep else indeterminateSweep
    val rotation = if (fraction == null) {
        rememberInfiniteTransition(label = "processing").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
            label = "processingRotation",
        )
    } else null
    val dialScale = remember { Animatable(0.84f) }
    LaunchedEffect(Unit) {
        dialScale.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.8f, stiffness = 380f),
        )
    }
    Box(Modifier.fillMaxSize()) {
    Canvas(
        Modifier.fillMaxSize().semantics {
            contentDescription = getString(R.string.notification_processing)
            progressBarRangeInfo = fraction?.let { ProgressBarRangeInfo(it, 0f..1f) }
                ?: ProgressBarRangeInfo.Indeterminate
        },
    ) {
        val preview = imageView ?: return@Canvas
        if (!preview.isReady || preview.sWidth <= 0 || preview.sHeight <= 0) return@Canvas
        val sourceTopLeft = preview.sourceToViewCoord(0f, 0f) ?: return@Canvas
        val sourceBottomRight = preview.sourceToViewCoord(
            preview.sWidth.toFloat(), preview.sHeight.toFloat(),
        ) ?: return@Canvas
        val left = sourceTopLeft.x.coerceAtLeast(0f)
        val top = sourceTopLeft.y.coerceAtLeast(0f)
        val right = sourceBottomRight.x.coerceAtMost(size.width)
        val bottom = sourceBottomRight.y.coerceAtMost(size.height)
        if (right <= left || bottom <= top) return@Canvas
        val imageBounds = Rect(left, top, right, bottom)
        drawRect(
            color = Color.Black.copy(alpha = 0.25f + 0.12f * pulse),
            topLeft = Offset(imageBounds.left, imageBounds.top),
            size = Size(imageBounds.width, imageBounds.height),
        )
        val sweepCenter = size.width * sweepPosition
        drawContext.canvas.save()
        drawContext.canvas.clipRect(imageBounds.left, imageBounds.top, imageBounds.right, imageBounds.bottom)
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.075f), Color.Transparent),
                start = Offset(sweepCenter - size.width * 0.28f, imageBounds.top),
                end = Offset(sweepCenter + size.width * 0.28f, imageBounds.bottom),
            ),
            topLeft = imageBounds.topLeft,
            size = imageBounds.size,
        )
        drawContext.canvas.restore()
        val imageCenter = Offset(imageBounds.center.x, imageBounds.center.y)
        scale(dialScale.value, pivot = imageCenter) {
            val discRadius = 34.dp.toPx()
            drawCircle(
                color = Color.Black.copy(alpha = 0.52f),
                radius = discRadius,
                center = imageCenter,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.12f),
                radius = discRadius,
                center = imageCenter,
                style = Stroke(1.dp.toPx()),
            )
            val ringRadius = 24.dp.toPx()
            val ringStroke = Stroke(3.5.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(
                color = Color.White.copy(alpha = 0.22f),
                radius = ringRadius,
                center = imageCenter,
                style = ringStroke,
            )
            rotate(rotation?.value ?: 0f, pivot = imageCenter) {
                drawArc(
                    color = Color.White,
                    startAngle = -90f,
                    sweepAngle = arcSweep,
                    useCenter = false,
                    topLeft = imageCenter - Offset(ringRadius, ringRadius),
                    size = Size(ringRadius * 2, ringRadius * 2),
                    style = ringStroke,
                )
            }
        }
    }
    if (fraction != null) {
        Text(
            text = (fraction * 100f).roundToInt().toString() + "%",
            modifier = Modifier
                .align(Alignment.Center)
                .graphicsLayer {
                    scaleX = dialScale.value
                    scaleY = dialScale.value
                }
                .clearAndSetSemantics { },
            color = Color.White,
            style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
        )
    }
    }
}

@Composable
private fun MainActivity.HomeControls(availableHeight: Dp, modifier: Modifier) {
    val density = LocalDensity.current
    var headerHeight by remember { mutableStateOf(0.dp) }
    val bottomPadding = 16.dp
    // Short windows can scroll the whole column. Otherwise only the log needs to scroll.
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = bottomPadding)) {
        val hasLog = log.isNotBlank()
        Column(Modifier.onSizeChanged { headerHeight = with(density) { it.height.toDp() } }) {
            HomeCommandCard()
            HomeActions()
            if (hasLog) SmallTitle(getString(R.string.home_log_title))
        }
        if (hasLog) {
            val logHeight = (availableHeight - headerHeight - bottomPadding).coerceAtLeast(160.dp)
            Card(Modifier.fillMaxWidth()) {
                val scroll = rememberScrollState()
                Box(Modifier.heightIn(max = logHeight).padding(vertical = 12.dp)) {
                    DiagnosticText(log, Modifier.verticalScroll(scroll))
                    Box(Modifier.matchParentSize()) {
                        VerticalScrollBar(
                            adapter = rememberScrollBarAdapter(scroll),
                            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MainActivity.CollapsibleHomeLog() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    if (log.isBlank()) return
    Card(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        TextButton(
            text = getString(if (expanded) R.string.home_hide_log else R.string.home_show_log),
            onClick = { expanded = !expanded },
            modifier = Modifier.fillMaxWidth(),
        )
        if (expanded) DiagnosticText(log, Modifier.padding(vertical = 12.dp))
    }
}

@Composable
private fun DiagnosticText(log: String, modifier: Modifier = Modifier) {
    val shownLog = remember(log) {
        if (log.length <= 16000) log else "…\n" + log.takeLast(16000)
    }
    SelectionContainer(modifier) {
        Text(
            shownLog,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            style = MiuixTheme.textStyles.body2.copy(fontFamily = FontFamily.Monospace, lineHeight = 21.sp),
            color = MiuixTheme.colorScheme.onSurfaceContainer,
        )
    }
}

internal fun commandScaleOptions(dims: List<Triple<String, String, String>>, model: String): List<String> =
    dims.filter { it.first == model }.map { it.second }.distinct()
        .sortedBy { it.removePrefix("x").toIntOrNull() ?: Int.MAX_VALUE }

/**
 * 将标签拆分为 (模型, 放大倍率, 参数) 三维, 供主页下拉独立选择。
 * 划分规则: 以第一个 "x<数字>" 开头的段为倍率锚点(允许段带后缀, 如 x2(downsample)),
 * 锚点前的段用 "-" 连接为模型名, 锚点段的后缀 + 锚点后的段用 "-" 连接为参数名。
 * 例: real-cugan-x2-noise1 → (real-cugan, x2, noise1)
 *     real-esrgan-Nomos8kSC-x2(downsample) → (real-esrgan-Nomos8kSC, x2, (downsample))
 *     Anime4k-x2-ACNet-F8B8-HDN → (Anime4k, x2, ACNet-F8B8-HDN)
 * 标签无倍率锚点(如 realsr-general-v3): 模型名保持整段硬编码原样,
 * 倍率从命令参数 -s/-f 兜底解析(命令为 null/空时倍率为空)。
 * 兼容自定义命令标签: 不满足 x<数字> 约定时整段作为模型名, 不报错。
 */
internal fun parseLabelDims(label: String, cmd: String = ""): Triple<String, String, String> {
    if (label.isBlank()) return Triple("", "", "")
    val parts = label.split("-")
    val anchor = parts.indexOfFirst { it.matches(Regex("x\\d+.*")) }
    if (anchor < 0) {
        // 无倍率锚点: 模型名保持整段原样, 倍率从命令 -s/-f 兜底并统一为 xN 格式
        val raw = Regex("-s\\s+(\\S+)").find(cmd)?.groupValues?.get(1)
            ?: Regex("-f\\s+(\\S+)").find(cmd)?.groupValues?.get(1) ?: ""
        val scale = if (raw.matches(Regex("x\\d+"))) raw
            else if (raw.matches(Regex("\\d+"))) "x$raw" else raw
        return Triple(label, scale, "")
    }
    // 模型名称保持硬编码原样(不清理前缀、不改名), 锚点前段用 "-" 连接;
    // 锚点段后缀(如 (downsample))归入参数, 保证同模型不同倍率合并到倍率下拉
    val m = Regex("(x\\d+)(.*)").matchEntire(parts[anchor])
    val model = parts.take(anchor).joinToString("-")
    val scale = m?.groupValues?.get(1) ?: parts[anchor]
    val suffix = m?.groupValues?.get(2) ?: ""
    val params = (listOf(suffix) + parts.drop(anchor + 1)).filter { it.isNotEmpty() }.joinToString("-")
    return Triple(model, scale, params)
}
