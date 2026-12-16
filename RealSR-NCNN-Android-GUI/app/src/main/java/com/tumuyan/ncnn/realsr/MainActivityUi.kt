@file:OptIn(ExperimentalScrollBarApi::class)

package com.tumuyan.ncnn.realsr

import android.app.Activity
import androidx.activity.compose.BackHandler
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import top.yukonga.miuix.kmp.basic.NavigationRailValue
import top.yukonga.miuix.kmp.basic.rememberNavigationRailState
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import java.io.File

@Composable
internal fun MainActivity.MainScreen() {
    val memoryCommand = command?.getOrNull(selectCommand)?.let {
        CommandParams.buildMnnsrCommand(it, mnnsrOptions())
    }
    LaunchedEffect(memoryEstimateInput, memoryCommand, assetsReady, busy, fileOperationActive, imageRevision) {
        if (busy || fileOperationActive) cancelMemoryEstimate()
        else if (memoryEstimateInput != null && assetsReady) refreshMemoryEstimate()
    }
    val comparisonInputPath = File(dir, "input.png").absolutePath
    val comparisonOutputPath = File(dir, "output.png").absolutePath
    val comparisonPreviewPath = imagePath
    var comparisonData by remember(comparisonInputPath, comparisonOutputPath, comparisonPreviewPath, imageRevision) {
        mutableStateOf<ComparisonPreviewData?>(null)
    }
    var comparisonLoading by remember(comparisonInputPath, comparisonOutputPath, comparisonPreviewPath, imageRevision) {
        mutableStateOf(false)
    }
    LaunchedEffect(
        comparisonInputPath, comparisonOutputPath, comparisonPreviewPath,
        imageRevision, shareEnabled,
    ) {
        comparisonData = null
        val isCurrentOutput = comparisonPreviewPath != null &&
            File(comparisonPreviewPath).absolutePath == comparisonOutputPath
        if (!shareEnabled || !isCurrentOutput) {
            comparisonLoading = false
            return@LaunchedEffect
        }
        comparisonLoading = true
        var decoded: ComparisonPreviewData? = null
        try {
            val ready = withContext(Dispatchers.IO) {
                decodeComparisonPreviewData(comparisonInputPath, comparisonOutputPath).also {
                    decoded = it
                }
            }
            comparisonData = ready
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            comparisonData = null
        } catch (_: OutOfMemoryError) {
            comparisonData = null
        } finally {
            comparisonLoading = false
            // Cancellation can finish the blocking decode but discard withContext's return value.
            // Recycle only when the bitmap pair was never published to Compose/AndroidView.
            decoded?.takeIf { it !== comparisonData }?.recycleUnpublished()
        }
    }
    val pagerState = rememberPagerState(pageCount = { 3 })
    val coroutineScope = rememberCoroutineScope()
    val homeIcon = remember { MiuixIcons.Symbol.HomeScreen.toImageVector() }
    val settingsIcon = remember { MiuixIcons.Symbol.Settings.toImageVector() }
    val infoIcon = remember { MiuixIcons.Symbol.Info.toImageVector() }
    var navigationTarget by remember { mutableStateOf<Int?>(null) }
    var navigationJob by remember { mutableStateOf<Job?>(null) }
    var navigationRequestId by remember { mutableIntStateOf(0) }
    val selectedPage = navigationTarget ?: pagerState.currentPage
    val selectPage: (Int) -> Unit = { page ->
        val requestId = navigationRequestId + 1
        navigationRequestId = requestId
        navigationJob?.cancel()
        navigationTarget = page
        navigationJob = coroutineScope.launch {
            try {
                pagerState.scrollToPage(page)
            } finally {
                if (navigationRequestId == requestId) navigationTarget = null
            }
        }
    }
    // 返回键: 全屏预览优先退出全屏; 否则停在非首页时先回主页(对应 miuix demo 的 MainScreenBackHandler),
    // 避免在"设置/关于"页按返回直接退出应用。
    BackHandler(enabled = previewFullscreen || selectedPage != 0) {
        if (previewFullscreen) {
            previewFullscreen = false
        } else {
            selectPage(0)
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        // 宽屏(pad/折叠屏展开/大屏横屏)判定: 侧边 NavigationRail; 窄屏: 底部导航栏。
        // **用 BoxWithConstraints 的真实测量约束, 而不是 LocalWindowInfo.containerSize**:
        // 实测 OPPO Pad 的"小窗"会 resize 窗口却不派发 configuration 变更, 而 WindowInfo 只在
        // 配置变更时更新, 于是它永远停在旧尺寸 —— 小窗→全屏后仍按手机布局, 只能重启应用恢复。
        // 约束来自每次测量, 窗口一变(哪怕没有配置变更)就跟着变。
        // 阈值与 miuix demo 一致(>=840dp, 或 >=600dp 且纵横比 <1.2)
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // 容器尺寸只在这里读一次: BoxWithConstraintsScope 的 maxWidth/maxHeight 在嵌套
            // lambda(Scaffold 的 content/bottomBar)里不能隐式访问, 故取出成普通局部变量
            val containerWidth = maxWidth
            val containerHeight = maxHeight
            val isWideScreen = containerWidth >= 840.dp ||
                (containerWidth >= 600.dp && containerWidth > 0.dp && containerHeight / containerWidth < 1.2f)
            // 侧栏展开阈值与 demo 的 shouldExpandNavigationRail 一致(宽度 >= 1200dp)
            val expandRail = containerWidth >= 1200.dp
            Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            // 外层不再叠加系统栏 padding,由各页面内的 SmallTopAppBar 自行处理状态栏
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!isWideScreen) NavigationBar {
                    NavigationBarItem(
                        selected = selectedPage == 0,
                        onClick = { selectPage(0) },
                        icon = homeIcon,
                        label = getString(R.string.nav_home),
                    )
                    NavigationBarItem(
                        selected = selectedPage == 1,
                        onClick = { selectPage(1) },
                        icon = settingsIcon,
                        label = getString(R.string.setting),
                    )
                    NavigationBarItem(
                        selected = selectedPage == 2,
                        onClick = { selectPage(2) },
                        icon = infoIcon,
                        label = getString(R.string.nav_about),
                    )
                }
            },
        ) { padding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
            ) {
                if (isWideScreen) {
                    val railState = rememberNavigationRailState(
                        initialValue = if (expandRail) NavigationRailValue.Expanded else NavigationRailValue.Collapsed,
                    )
                    LaunchedEffect(expandRail) {
                        if (expandRail) railState.expand() else railState.collapse()
                    }
                    NavigationRail(state = railState) {
                        NavigationRailItem(selected = selectedPage == 0, onClick = { selectPage(0) }, icon = homeIcon, label = getString(R.string.nav_home))
                        NavigationRailItem(selected = selectedPage == 1, onClick = { selectPage(1) }, icon = settingsIcon, label = getString(R.string.setting))
                        NavigationRailItem(selected = selectedPage == 2, onClick = { selectPage(2) }, icon = infoIcon, label = getString(R.string.nav_about))
                    }
                }
                // Tab 容器: HorizontalPager(与 miuix demo 一致) — 连续滑动过渡,
                // 且 pager 按页裁剪, 修复切换时页面大标题横穿 NavigationRail 的问题
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .then(if (isWideScreen) Modifier.navigationBarsPadding() else Modifier)
                        .padding(padding)
                        .consumeWindowInsets(padding),
                ) {
                    HorizontalPager(
                        state = pagerState,
                        overscrollEffect = null,
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxSize(),
                    ) { page ->
                        when (page) {
                            0 -> HomeContent(isWideScreen)
                            1 -> SettingsContent(isWideScreen)
                            else -> AboutContent(isWideScreen)
                        }
                    }
                }
            }
            }
        }
        // Keep the overlay composed while its exit transition runs.  This also avoids
        // abruptly tearing down the zoomable image when the user presses Back or Close.
        AnimatedVisibility(
            visible = previewFullscreen,
            enter = fadeIn(tween(220, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(180, easing = FastOutLinearInEasing)),
        ) {
            // Image first (soft zoom + fade), then the controls settle in a beat later.
            // Exit reverses the hierarchy: controls leave first so only the image fades back.
            val chromeModifier = Modifier.animateEnterExit(
                enter = fadeIn(tween(150, delayMillis = 90, easing = LinearOutSlowInEasing)) +
                    slideInVertically(
                        animationSpec = tween(220, delayMillis = 90, easing = LinearOutSlowInEasing),
                    ) { height -> height / 14 },
                exit = fadeOut(tween(90, easing = FastOutLinearInEasing)) +
                    slideOutVertically(
                        animationSpec = tween(140, easing = FastOutLinearInEasing),
                    ) { height -> height / 20 },
            )
            FullscreenPreviewOverlay(
                imageModifier = Modifier.animateEnterExit(
                    enter = fadeIn(
                        tween(180, delayMillis = 24, easing = LinearOutSlowInEasing),
                    ) + scaleIn(
                        initialScale = 0.90f,
                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
                    ),
                    exit = fadeOut(tween(140, easing = FastOutLinearInEasing)) +
                        scaleOut(
                            targetScale = 0.96f,
                            animationSpec = tween(170, easing = FastOutLinearInEasing),
                        ),
                ),
                chromeModifier = chromeModifier,
                previewData = comparisonData,
                comparisonLoading = comparisonLoading,
            )
        }
    }
}

/** Preview bitmap pair is warmed before the viewer opens and retained while Compose can draw it. */
private data class ComparisonPreviewData(
    val input: Bitmap,
    val outputPreview: Bitmap,
    val outputWidth: Int,
    val outputHeight: Int,
    /** Bitmap pixels per source-image pixel. */
    val outputRatio: Float,
) {
    fun recycleUnpublished() {
        input.recycle()
        outputPreview.recycle()
    }
}

/** Decode a bounded comparison pair in the background so fullscreen entry doesn't start from zero. */
private fun decodeComparisonPreviewData(inputPath: String, outputPath: String): ComparisonPreviewData? {
    val outputBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(outputPath, outputBounds)
    val outputWidth = outputBounds.outWidth
    val outputHeight = outputBounds.outHeight
    if (outputWidth <= 0 || outputHeight <= 0) return null

    val ratio = minOf(
        1f,
        MAX_COMPARE_BITMAP_SIZE.toFloat() / maxOf(outputWidth, outputHeight),
    )
    val targetWidth = (outputWidth * ratio).roundToInt().coerceAtLeast(1)
    val targetHeight = (outputHeight * ratio).roundToInt().coerceAtLeast(1)
    val outputPreview = decodeScaledBitmap(outputPath, targetWidth, targetHeight) ?: return null
    var keepOutputPreview = false
    try {
        val inputPreview = decodeScaledBitmap(inputPath, targetWidth, targetHeight) ?: return null
        keepOutputPreview = true
        return ComparisonPreviewData(inputPreview, outputPreview, outputWidth, outputHeight, ratio)
    } finally {
        if (!keepOutputPreview) outputPreview.recycle()
    }
}

private fun decodeScaledBitmap(path: String, targetWidth: Int, targetHeight: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    val maxDecodeDimension = (maxOf(targetWidth, targetHeight) * 2)
        .coerceAtMost(MAX_COMPARE_BITMAP_SIZE)
    var sampleSize = 1
    while (
        bounds.outWidth / sampleSize > maxDecodeDimension ||
        bounds.outHeight / sampleSize > maxDecodeDimension
    ) {
        sampleSize *= 2
    }
    val decoded = BitmapFactory.decodeFile(
        path,
        BitmapFactory.Options().apply { inSampleSize = sampleSize },
    ) ?: return null
    var scaled: Bitmap? = null
    try {
        scaled = Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true)
        return scaled
    } finally {
        if (scaled !== decoded) decoded.recycle()
    }
}

private fun DrawScope.drawCenterCropped(image: ImageBitmap) {
    val targetWidth = size.width.roundToInt().coerceAtLeast(1)
    val targetHeight = size.height.roundToInt().coerceAtLeast(1)
    val targetAspect = targetWidth.toFloat() / targetHeight
    val imageAspect = image.width.toFloat() / image.height
    val sourceWidth: Int
    val sourceHeight: Int
    val sourceX: Int
    val sourceY: Int
    if (imageAspect > targetAspect) {
        sourceWidth = (image.height * targetAspect).roundToInt().coerceIn(1, image.width)
        sourceHeight = image.height
        sourceX = (image.width - sourceWidth) / 2
        sourceY = 0
    } else {
        sourceWidth = image.width
        sourceHeight = (image.width / targetAspect).roundToInt().coerceIn(1, image.height)
        sourceX = 0
        sourceY = (image.height - sourceHeight) / 2
    }
    drawImage(
        image = image,
        srcOffset = IntOffset(sourceX, sourceY),
        srcSize = IntSize(sourceWidth, sourceHeight),
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(targetWidth, targetHeight),
        filterQuality = FilterQuality.Medium,
    )
}

/** 全屏预览覆盖层:黑底全窗口显示处理结果, 支持左右拖动虚线对比处理前后图片 */
@Composable
private fun MainActivity.FullscreenPreviewOverlay(
    imageModifier: Modifier,
    chromeModifier: Modifier,
    previewData: ComparisonPreviewData?,
    comparisonLoading: Boolean,
) {
    val view = LocalView.current
    DisposableEffect(view) {
        val controller = WindowCompat.getInsetsController((view.context as Activity).window, view)
        val previousBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.systemBarsBehavior = previousBehavior
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    val previewPath = imagePath
    var fullscreenImageReady by remember(previewPath, imageRevision, previewData) { mutableStateOf(false) }
    var dividerFraction by remember { mutableFloatStateOf(0.5f) }
    var previewWidth by remember { mutableIntStateOf(0) }
    val previewViewRef = remember { arrayOfNulls<ComparisonPreviewContainer>(1) }
    val compareBitmap = previewData?.input
    val compareRatio = previewData?.outputRatio ?: 1f
    val outputBitmap = remember(previewData) { previewData?.outputPreview?.asImageBitmap() }
    val inputBitmap = remember(previewData) { previewData?.input?.asImageBitmap() }
    val liveImageAlpha by animateFloatAsState(
        targetValue = if (fullscreenImageReady) 1f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "comparisonTileHandoff",
    )
    val comparisonDescription = getString(R.string.preview_compare_position)
    val comparisonInteraction = remember { MutableInteractionSource() }
    val comparisonFocused by comparisonInteraction.collectIsFocusedAsState()
    val handleWidthPx = with(LocalDensity.current) { 48.dp.toPx() }
    val handleLeft = {
        (dividerFraction * previewWidth - handleWidthPx / 2f)
            .coerceIn(0f, (previewWidth - handleWidthPx).coerceAtLeast(0f))
    }
    val setDividerFraction: (Float) -> Unit = { fraction ->
        dividerFraction = fraction.coerceIn(0f, 1f)
        previewViewRef[0]?.dividerX = dividerFraction * previewWidth
    }
    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black),
    ) {
            Box(
                modifier = imageModifier
                    .fillMaxSize()
                    .onSizeChanged {
                        previewWidth = it.width
                        previewViewRef[0]?.dividerX = dividerFraction * it.width
                    },
            ) {
                AndroidView(
                    factory = { ctx -> ComparisonPreviewContainer(ctx) },
                    update = { view ->
                        previewViewRef[0] = view
                        if (previewPath != null) {
                            view.setImagePath(
                                previewPath,
                                imageRevision,
                                previewData?.outputPreview,
                                previewData?.outputWidth ?: 0,
                                previewData?.outputHeight ?: 0,
                            )
                        }
                        view.onImageReady = { fullscreenImageReady = true }
                        view.comparisonBitmap = compareBitmap
                        view.comparisonRatio = compareRatio
                        view.dividerX = dividerFraction * previewWidth
                    },
                    onRelease = { view ->
                        previewViewRef[0] = null
                        view.onImageReady = null
                        view.release()
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                if (previewData != null && outputBitmap != null && inputBitmap != null) {
                    Canvas(
                        modifier = Modifier.matchParentSize().graphicsLayer { alpha = 1f - liveImageAlpha },
                    ) {
                        drawCenterCropped(outputBitmap)
                        drawContext.canvas.save()
                        drawContext.canvas.clipRect(Rect(0f, 0f, dividerFraction * size.width, size.height))
                        drawCenterCropped(inputBitmap)
                        drawContext.canvas.restore()
                    }
                }
                if (compareBitmap != null) {
                    Box(
                        modifier = Modifier
                            .align(AbsoluteAlignment.TopLeft)
                            .fillMaxHeight()
                            .width(48.dp)
                            .absoluteOffset { IntOffset(handleLeft().roundToInt(), 0) }
                            .semantics {
                                contentDescription = comparisonDescription
                                progressBarRangeInfo = ProgressBarRangeInfo(dividerFraction, 0f..1f)
                                setProgress { fraction ->
                                    if (!fraction.isFinite()) false
                                    else {
                                        setDividerFraction(fraction)
                                        true
                                    }
                                }
                            }
                            .onKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) false
                                else when (event.key) {
                                    Key.DirectionLeft -> { setDividerFraction(dividerFraction - 0.05f); true }
                                    Key.DirectionRight -> { setDividerFraction(dividerFraction + 0.05f); true }
                                    Key.MoveHome -> { setDividerFraction(0f); true }
                                    Key.MoveEnd -> { setDividerFraction(1f); true }
                                    else -> false
                                }
                            }
                            .focusable(interactionSource = comparisonInteraction)
                            .pointerInput(previewWidth) {
                                detectHorizontalDragGestures { change, dragAmount ->
                                    change.consume()
                                    setDividerFraction(dividerFraction + dragAmount / previewWidth.coerceAtLeast(1))
                                }
                            },
                    ) {
                        Box(
                            modifier = Modifier
                                .align(AbsoluteAlignment.CenterLeft)
                                .absoluteOffset { IntOffset((dividerFraction * previewWidth - handleLeft()).roundToInt() - 1.dp.roundToPx(), 0) }
                                .width(2.dp)
                                .fillMaxHeight()
                                .background(Color.White.copy(alpha = 0.9f)),
                        )
                        Box(
                            modifier = Modifier
                                .align(AbsoluteAlignment.CenterLeft)
                                .absoluteOffset { IntOffset((dividerFraction * previewWidth - handleLeft()).roundToInt() - 16.dp.roundToPx(), 0) }
                                .size(32.dp)
                                .background(MiuixTheme.colorScheme.primary, CircleShape)
                                .border(2.dp, MiuixTheme.colorScheme.surface, CircleShape)
                                .then(if (comparisonFocused) Modifier.border(3.dp, MiuixTheme.colorScheme.onSurface, CircleShape) else Modifier),
                        )
                    }
                    Card(
                        modifier = Modifier
                            .align(AbsoluteAlignment.BottomLeft)
                            .padding(12.dp)
                            .then(chromeModifier),
                        cornerRadius = 12.dp,
                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            getString(R.string.preview_before),
                            color = MiuixTheme.colorScheme.onSurface,
                            style = MiuixTheme.textStyles.body2,
                        )
                    }
                    Card(
                        modifier = Modifier
                            .align(AbsoluteAlignment.BottomRight)
                            .padding(12.dp)
                            .then(chromeModifier),
                        cornerRadius = 12.dp,
                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(
                            getString(R.string.preview_after),
                            color = MiuixTheme.colorScheme.onSurface,
                            style = MiuixTheme.textStyles.body2,
                        )
                    }
                } else {
                    Card(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(16.dp)
                            .then(chromeModifier),
                        cornerRadius = 12.dp,
                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = getString(if (comparisonLoading) R.string.preview_compare_loading else R.string.preview_compare_unavailable),
                            color = MiuixTheme.colorScheme.onSurface,
                            style = MiuixTheme.textStyles.body2,
                        )
                    }
                }
        }
        IconButton(
            onClick = { previewFullscreen = false },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .displayCutoutPadding()
                .padding(8.dp)
                .size(48.dp)
                .then(chromeModifier),
            backgroundColor = MiuixTheme.colorScheme.surface.copy(alpha = 0.86f),
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                contentDescription = getString(R.string.preview_close),
                tint = MiuixTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * 标题栏按屏宽自适应(取自 miuix demo 的 AdaptiveTopAppBar): 宽屏用紧凑的 SmallTopAppBar,
 * 省掉大标题栏那约 40dp; 窄屏保留大标题 TopAppBar。
 * 注: 本应用外层 Scaffold 不消费系统栏 inset(见 MainScreen 的 contentWindowInsets),
 * 故这里保留 defaultWindowInsetsPadding(默认 true) 由标题栏自己处理状态栏;
 * demo 宽屏传 false 是因为它的 Scaffold 已经把顶部 inset 通过 padding 交给页面了。
 */
@Composable
internal fun AdaptiveTopAppBar(
    title: String,
    isWideScreen: Boolean,
    scrollBehavior: ScrollBehavior,
    subtitle: String = "",
    forceCompact: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    if (isWideScreen || forceCompact) {
        SmallTopAppBar(
            title = title,
            subtitle = subtitle,
            scrollBehavior = scrollBehavior,
            actions = actions,
        )
    } else {
        TopAppBar(
            title = title,
            subtitle = subtitle,
            scrollBehavior = scrollBehavior,
            actions = actions,
        )
    }
}

@Composable
private fun MainActivity.AboutContent(isWideScreen: Boolean) {
    val topAppBarScrollBehavior = MiuixScrollBehavior()
    val listState = rememberLazyListState()
    var referenceExpanded by rememberSaveable { mutableStateOf(false) }
    val aboutSummary = getString(R.string.about_summary)
    val (aboutIntro, aboutLinks) = remember(aboutSummary) { parseAboutSummary(aboutSummary) }
    val uriHandler = LocalUriHandler.current
    Column(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        AdaptiveTopAppBar(
            title = getString(R.string.app_name),
            subtitle = "v" + BuildConfig.VERSION_NAME,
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
                    .widthIn(max = 840.dp)
                    .fillMaxSize()
                    .align(Alignment.TopCenter)
                    .overScrollVertical(onOffsetChanged = { topAppBarScrollBehavior.state.overscrollOffset = it })
                    .nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(bottom = 16.dp),
                overscrollEffect = null,
            ) {
                item(key = "about") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SmallTitle(getString(R.string.about_summary_title))
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .padding(bottom = 12.dp),
                        ) {
                            if (aboutLinks.isEmpty()) {
                                AboutLinkedText(
                                    text = aboutSummary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                )
                            } else {
                                Text(
                                    text = aboutIntro,
                                    modifier = Modifier.padding(12.dp),
                                    style = MiuixTheme.textStyles.body2.copy(
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    ),
                                )
                                aboutLinks.forEach { link ->
                                    ArrowPreference(
                                        title = link.label,
                                        summary = link.note.ifBlank { null },
                                        onClick = { uriHandler.openUri(link.url) },
                                    )
                                }
                            }
                        }
                    }
                }
                // Keep the short actionable guide ahead of the long command reference.
                item(key = "addModel") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SmallTitle(getString(R.string.about_add_model_title))
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .padding(bottom = 12.dp),
                        ) {
                            Text(
                                text = getString(R.string.about_add_model_body),
                                modifier = Modifier.padding(12.dp),
                                style = MiuixTheme.textStyles.body2.copy(
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                ),
                            )
                        }
                    }
                }
                item(key = "reference") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp),
                    ) {
                        Column {
                            TextButton(
                                text = getString(
                                    if (referenceExpanded) R.string.about_reference_collapse
                                    else R.string.about_reference_expand,
                                ),
                                onClick = { referenceExpanded = !referenceExpanded },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            AnimatedVisibility(visible = referenceExpanded) {
                                AboutLinkedText(
                                    text = getString(R.string.command_reference),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                )
                            }
                        }
                    }
                }
            }
            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(listState),
                topAppBarScrollBehavior = topAppBarScrollBehavior,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight(),
            )
        }
    }
}

internal data class AboutLink(val label: String, val url: String, val note: String = "")

/**
 * 把 about_summary 里的引导语与 Markdown 链接拆开, 让链接渲染成整行可点的
 * 偏好项(触控目标远大于正文里的小字链接); 没有链接时调用方回退到整段文本。
 */
internal fun parseAboutSummary(text: String): Pair<String, List<AboutLink>> {
    val linkLine = Regex("""\[([^\]]+)]\((https?://[^)\s]+)\)\s*(.*)""")
    val intro = mutableListOf<String>()
    val links = mutableListOf<AboutLink>()
    for (line in text.lines()) {
        val trimmed = line.trim()
        val match = if (trimmed.startsWith("[")) linkLine.matchEntire(trimmed) else null
        if (match != null) {
            links += AboutLink(match.groupValues[1], match.groupValues[2], match.groupValues[3])
        } else if (links.isNotEmpty() && trimmed.isNotEmpty()) {
            val last = links.removeAt(links.lastIndex)
            links += last.copy(note = listOf(last.note, trimmed).filter { it.isNotBlank() }.joinToString(" "))
        } else if (links.isEmpty()) {
            intro += line
        }
    }
    return intro.joinToString("\n").trim() to links
}

@Composable
private fun AboutLinkedText(text: String, modifier: Modifier = Modifier) {
    val linkColor = MiuixTheme.colorScheme.primary
    val uriHandler = LocalUriHandler.current
    val annotated = remember(text, linkColor) {
        buildAnnotatedString {
            val urlRegex = Regex("""\[([^\]]+)]\((https?://[^)\s]+)\)|https?://[^\s<>"']+""")
            var last = 0
            for (match in urlRegex.findAll(text)) {
                append(text.substring(last, match.range.first))
                val url = match.groups[2]?.value ?: match.value
                val label = match.groups[1]?.value ?: url
                pushStringAnnotation("URL", url)
                withStyle(
                    SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline,
                    ),
                ) { append(label) }
                pop()
                last = match.range.last + 1
            }
            append(text.substring(last))
        }
    }
    ClickableText(
        text = annotated,
        onClick = { offset ->
            annotated.getStringAnnotations("URL", offset, offset)
                .firstOrNull()
                ?.let { uriHandler.openUri(it.item) }
        },
        modifier = modifier,
        style = MiuixTheme.textStyles.body2.copy(
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        ),
    )
}

/** 对比位图最长边上限(硬件纹理安全值), 超过则降采样, 避免 "trying to draw too large bitmap" 崩溃 */
private const val MAX_COMPARE_BITMAP_SIZE = 2048
