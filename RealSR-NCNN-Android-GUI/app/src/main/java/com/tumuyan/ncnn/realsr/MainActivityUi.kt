@file:OptIn(ExperimentalScrollBarApi::class)

package com.tumuyan.ncnn.realsr

import android.app.Activity
import androidx.activity.compose.BackHandler
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.layout.ContentScale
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
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.Text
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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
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
    val view = LocalView.current
    // 全屏时隐藏系统栏(类似视频全屏), 退出时恢复
    DisposableEffect(previewFullscreen) {
        val window = (view.context as Activity).window
        val controller = WindowCompat.getInsetsController(window, view)
        if (previewFullscreen) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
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
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.96f, animationSpec = tween(180)),
            exit = fadeOut(tween(160)) + scaleOut(targetScale = 0.96f, animationSpec = tween(160)),
        ) {
            FullscreenPreviewOverlay()
        }
    }
}

/**
 * 解码对比用的处理前位图: 按处理后图片尺寸等比缩放, 并降采样限制最长边不超过
 * MAX_COMPARE_BITMAP_SIZE(硬件纹理上限), 避免 "trying to draw too large bitmap" 崩溃。
 * @return (位图, 降采样比例 = 位图宽 / 原处理后图片宽)
 */
private fun decodeScaledCompareBitmap(inputPath: String, outputPath: String): Pair<Bitmap, Float>? {
    // 读取处理后图片尺寸(仅边界, 不分配内存)
    val outOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(outputPath, outOpts)
    val outW = outOpts.outWidth
    val outH = outOpts.outHeight
    if (outW <= 0 || outH <= 0) return null
    // 降采样比例: 最长边超过纹理上限时等比缩小
    val maxDim = MAX_COMPARE_BITMAP_SIZE
    val ratio = if (maxOf(outW, outH) > maxDim) maxDim.toFloat() / maxOf(outW, outH) else 1f
    val targetW = (outW * ratio).toInt().coerceAtLeast(1)
    val targetH = (outH * ratio).toInt().coerceAtLeast(1)
    // 读取处理前图片尺寸
    val inOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(inputPath, inOpts)
    if (inOpts.outWidth <= 0 || inOpts.outHeight <= 0) return null
    // 输入与输出的长宽比可能不同, 两个方向都限制后才做精确缩放。
    val maxDecodeDimension = (maxOf(targetW, targetH) * 2).coerceAtMost(maxDim)
    var sampleSize = 1
    while (
        inOpts.outWidth / sampleSize > maxDecodeDimension ||
        inOpts.outHeight / sampleSize > maxDecodeDimension
    ) {
        sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val inBmp = BitmapFactory.decodeFile(inputPath, decodeOpts) ?: return null
    var scaled: Bitmap? = null
    try {
        scaled = Bitmap.createScaledBitmap(inBmp, targetW, targetH, true)
        return Pair(scaled, ratio)
    } finally {
        if (scaled !== inBmp) inBmp.recycle()
    }
}

/** 全屏预览覆盖层:黑底全窗口显示处理结果, 支持左右拖动虚线对比处理前后图片 */
@Composable
private fun MainActivity.FullscreenPreviewOverlay() {
    val previewPath = imagePath
    val inputPath = File(dir, "input.png").absolutePath
    val outputPath = File(dir, "output.png").absolutePath
    val transitionSnapshot = previewTransitionBitmap
    var showTransitionSnapshot by remember(transitionSnapshot) {
        mutableStateOf(transitionSnapshot != null)
    }
    var fullscreenImageReady by remember(previewPath) { mutableStateOf(false) }
    LaunchedEffect(transitionSnapshot, fullscreenImageReady) {
        val snapshot = transitionSnapshot ?: return@LaunchedEffect
        if (!fullscreenImageReady) {
            delay(1_600)
            if (!fullscreenImageReady) {
                showTransitionSnapshot = false
                delay(240)
                if (previewTransitionBitmap === snapshot) {
                    previewTransitionBitmap = null
                    snapshot.recycle()
                }
                return@LaunchedEffect
            }
        }
        showTransitionSnapshot = false
        delay(240)
        if (previewTransitionBitmap === snapshot) {
            previewTransitionBitmap = null
            snapshot.recycle()
        }
    }
    DisposableEffect(transitionSnapshot) {
        onDispose {
            val snapshot = transitionSnapshot
            if (snapshot != null && previewTransitionBitmap === snapshot) {
                previewTransitionBitmap = null
                snapshot.recycle()
            }
        }
    }
    var dividerFraction by remember { mutableFloatStateOf(0.5f) }
    var previewWidth by remember { mutableIntStateOf(0) }
    val previewViewRef = remember { arrayOfNulls<ComparisonPreviewContainer>(1) }
    var compareData by remember(inputPath, outputPath, previewPath, imageRevision) {
        mutableStateOf<Pair<Bitmap, Float>?>(null)
    }
    var comparisonLoading by remember(inputPath, outputPath, previewPath, imageRevision) {
        mutableStateOf(true)
    }
    LaunchedEffect(inputPath, outputPath, previewPath, imageRevision) {
        var decoded: Pair<Bitmap, Float>? = null
        try {
            withContext(Dispatchers.IO) {
                // Keep ownership here even if cancellation discards withContext's return value.
                decoded = decodeScaledCompareBitmap(inputPath, outputPath)
            }
            compareData = decoded
            comparisonLoading = false
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            comparisonLoading = false
        } catch (_: OutOfMemoryError) {
            comparisonLoading = false
        } finally {
            val bitmap = decoded?.first
            val view = previewViewRef[0]
            if (view?.comparisonBitmap === bitmap) view?.comparisonBitmap = null
            bitmap?.recycle()
        }
    }
    val compareBitmap = compareData?.first
    val compareRatio = compareData?.second ?: 1f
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
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged {
                previewWidth = it.width
                previewViewRef[0]?.dividerX = dividerFraction * it.width
            },
    ) {
        AndroidView(
            factory = { ctx -> ComparisonPreviewContainer(ctx) },
            update = { view ->
                previewViewRef[0] = view
                if (previewPath != null) view.setImagePath(previewPath, imageRevision)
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
        if (transitionSnapshot != null) {
            AnimatedVisibility(
                visible = showTransitionSnapshot,
                enter = fadeIn(tween(0)),
                exit = fadeOut(tween(240)),
            ) {
                Image(
                    bitmap = transitionSnapshot.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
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
                        .background(Color.White, CircleShape)
                        .then(if (comparisonFocused) Modifier.border(3.dp, MiuixTheme.colorScheme.primary, CircleShape) else Modifier),
                )
            }
            Text(
                getString(R.string.preview_before),
                color = Color.White,
                modifier = Modifier
                    .align(AbsoluteAlignment.BottomLeft)
                    .padding(16.dp)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(8.dp),
            )
            Text(
                getString(R.string.preview_after),
                color = Color.White,
                modifier = Modifier
                    .align(AbsoluteAlignment.BottomRight)
                    .padding(16.dp)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(8.dp),
            )
        } else {
            Text(
                text = getString(if (comparisonLoading) R.string.preview_compare_loading else R.string.preview_compare_unavailable),
                color = Color.White,
                style = MiuixTheme.textStyles.body2,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(8.dp),
            )
        }
        IconButton(
            onClick = { previewFullscreen = false },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .displayCutoutPadding()
                .padding(8.dp)
                .size(48.dp),
            backgroundColor = Color.Black.copy(alpha = 0.5f),
        ) {
            Icon(painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1), contentDescription = getString(R.string.preview_close), tint = Color.White)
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
                    .fillMaxSize()
                    .overScrollVertical(onOffsetChanged = { topAppBarScrollBehavior.state.overscrollOffset = it })
                    .nestedScroll(topAppBarScrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(bottom = 16.dp),
                overscrollEffect = null,
            ) {
                item(key = "log") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        val linkColor = MiuixTheme.colorScheme.primary
                        val uriHandler = LocalUriHandler.current
                        val annotated = buildAnnotatedString {
                            val text = getString(R.string.default_log)
                            val urlRegex = Regex("""https?://[^\s<>"']+""")
                            var last = 0
                            for (m in urlRegex.findAll(text)) {
                                append(text.substring(last, m.range.first))
                                val url = m.value
                                pushStringAnnotation("URL", url)
                                withStyle(
                                    SpanStyle(
                                        color = linkColor,
                                        textDecoration = TextDecoration.Underline,
                                    ),
                                ) { append(url) }
                                pop()
                                last = m.range.last + 1
                            }
                            append(text.substring(last))
                        }
                        ClickableText(
                            text = annotated,
                            onClick = { offset ->
                                annotated.getStringAnnotations("URL", offset, offset)
                                    .firstOrNull()
                                    ?.let { uriHandler.openUri(it.item) }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            style = MiuixTheme.textStyles.button.copy(
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            ),
                        )
                    }
                }
                // 添加新模型方法说明
                item(key = "addModel") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                        ) {
                            Text(
                                text = getString(R.string.about_add_model_title),
                                style = MiuixTheme.textStyles.title3,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = getString(R.string.about_add_model_body),
                                style = MiuixTheme.textStyles.body2.copy(
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                ),
                            )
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

/** 对比位图最长边上限(硬件纹理安全值), 超过则降采样, 避免 "trying to draw too large bitmap" 崩溃 */
private const val MAX_COMPARE_BITMAP_SIZE = 2048
