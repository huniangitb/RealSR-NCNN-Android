package com.tumuyan.ncnn.realsr

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.IBinder
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.tumuyan.ncnn.realsr.ui.AppTheme
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import java.io.File
import java.util.ArrayList
import java.util.HashSet
import kotlinx.coroutines.launch

/**
 * 主界面: 完全重新设计, 采用 Miuix / HyperOS 设计语言。
 * 保留原有全部业务逻辑(选图、放大、导出、目录批量、基准测试等),
 * UI 层全部替换为 Compose + Miuix 组件。
 */

class MainActivity : ComponentActivity() {
    private var hasRestorableTaskContext = false
    private var restoredTaskCommand = ""
    private var restoredTaskModelName = ""
    private var restoredTaskNcnn = false
    private var restoredTaskSaveOutput = false
    private var restoredTaskExportDirectory = false
    private var restoredTaskOutputSavePath = ""
    private var restoredTaskInputIsGif = false
    private var restoredTaskBenchmark = false
    private var restoredTaskBenchmarkIndex = 0
    private var restoredTaskId = 0L
    private var restoredTaskResultHandled = false
    private var benchmarkInProgress = false
    private var completionReplayNeeded = false
    @Volatile private var activityDestroyed = false
    @Volatile private var activityStateSaved = false

    internal var selectCommand by mutableStateOf(0)
    internal var log by mutableStateOf("")
    internal val memoryPlanner = MnnMemoryPlanner()
    internal var memoryEstimateInput by mutableStateOf<String?>(null)
    internal var memoryEstimateBase = ""
    internal var memoryEstimateJob: kotlinx.coroutines.Job? = null
    internal var progressText by mutableStateOf("")
    internal var taskFeedback by mutableStateOf("")
    internal var taskFailed by mutableStateOf(false)
    internal var busy by mutableStateOf(false)
    /** 图片处理成功后才可分享(之前置灰) */
    internal var shareEnabled by mutableStateOf(false)
    /** 全屏预览(类似视频全屏:隐藏系统栏, 覆盖全窗口) */
    internal var previewFullscreen by mutableStateOf(false)
    internal var imagePath by mutableStateOf<String?>(null)
    internal var imageRevision by mutableStateOf(0L)
    internal var imageDimensions by mutableStateOf<Pair<Int, Int>?>(null)
    /** 最近一次选中的输入图尺寸: 结果预览下方向用户交代原图大小, 与当前显示的[imageDimensions]区分开 */
    internal var sourceImageDimensions by mutableStateOf<Pair<Int, Int>?>(null)
    internal var previewUnavailable by mutableStateOf(false)
    internal var fileOperationText by mutableStateOf("")
    internal var fileOperationJob: kotlinx.coroutines.Job? = null
    internal val fileOperationActive: Boolean get() = fileOperationText.isNotEmpty()
    internal var showImagePreview by mutableStateOf(false)
    /**
     * 是否已选输入图片(单图 = input.png 文件, 多图 = input.png/ 目录内有图)。
     * inputFile 是普通 var(非 Compose 状态), 故用这个显式状态驱动"运行"按钮的可用性;
     * 由 [refreshHasInput] 在选图/共享导入成功后刷新。
     */
    internal var hasInput by mutableStateOf(false)

    /**
     * assets 是否已释放完成(后台线程)。未完成时 CLI 二进制/模型还不存在, "运行"必须禁用。
     * 首次安装/升级后要拷 369MB, 放主线程会 ANR。
     */
    internal var assetsReady by mutableStateOf(false)
    internal var assetsPreparationFailed by mutableStateOf(false)

    /** 当前隐藏的程序集合与"使用自定义备注"开关(命令列表按它们过滤) */
    internal var hiddenPrograms: Set<String> = emptySet()
    internal var useCustomLabel = false

    /** 按 inputFile 的实际形态(文件/目录)刷新 [hasInput] */
    internal fun refreshHasInput() {
        val f = inputFile
        hasInput = when {
            f == null -> false
            f.isDirectory -> (f.listFiles()?.size ?: 0) > 0
            else -> f.isFile
        }
    }

    internal fun invalidateRestorableTaskResult() {
        hasRestorableTaskContext = false
        benchmarkInProgress = false
    }

    internal val galleryPath = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
        .toString() + File.separator + "RealSR"
    internal var outputFile: File? = null
    internal var outputGif: File? = null
    internal var inputFile: File? = null
    internal var titleFile: File? = null

    /** dir 来自应用缓存目录, 参数来源可信, 不存在注入风险 */
    internal var dir = ""
    internal var cache_dir = ""
    internal var modelName = "SR"
    internal var command: Array<String>? = null
    internal var commandListManager: CommandListManager? = null
    internal var progressLogHelper: ProgressLogHelper? = null
    /** 日志 UI 刷新限流(毫秒时间戳), 避免每行日志都整串重建 Text */
    @Volatile
    private var lastLogUiUpdate = 0L
    internal var inputFileName = ""
    internal var outputSavePath = ""
    internal var inputIsGifAnimation = false
    internal var inputGifDelay = 0

    internal var format = 0
    internal var name = 0
    internal var name2 = 0
    internal var notify = 0
    internal var dirOutputFormat = 0
    internal var tileSize = 0
    internal var maxTileSize by mutableStateOf(256)
    internal var decensor by mutableStateOf(false)
    internal var useCPU = false
    internal var mnnBackend by mutableStateOf(3)
    internal var mnnsrLoadOpt by mutableStateOf(0)
    // GPU 算子调优档位(全局, 所有 mnnsr 模型生效): 取值见 CommandParams.TUNE_*, 默认 FAST
    internal var mnnTuneMode by mutableStateOf(CommandParams.DEFAULT_TUNE_MODE)
    // 最大切块自动择优: 0=手动固定(用 maxTileSize)/1=自动探测(-a, 默认)
    internal var mnnAutoTile by mutableStateOf(1)
    // 自动择优的显存余量档(透传 -A): -1=自适应(默认)/0=不扣/1=扣1档/2=扣2档
    internal var mnnAutoTileMargin by mutableStateOf(-1)
    // 缩小插值核(透传 -I): 0=AREA(默认)/1=LANCZOS4/2=CUBIC; 仅"模型倍率 > 目标倍率"时生效
    internal var mnnDownscaleInterp by mutableStateOf(0)
    /** 外观: 0=跟随系统, 1=浅色, 2=深色(取值与 ui/Theme.kt 的 AppTheme 一致) */
    internal var themeMode by mutableStateOf(0)
    internal var keepScreen = false
    internal var prePng = true
    internal var preFrame = true
    internal var autoSave = false
    internal var showFinalCommand = false
    internal var savePath = galleryPath
    internal var formats: Array<String> = emptyArray()
    internal var displayLabels: Array<String> = emptyArray()

    internal var processingService: ProcessingService? = null
    internal var isBound = false
    @Volatile private var restoredTaskActive = false

    internal val snackbarHostState = SnackbarHostState()

    /** Miuix Snackbar 提示(替代 Toast) */
    internal fun showSnackbar(text: String) {
        lifecycleScope.launch { snackbarHostState.showSnackbar(text) }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, service: IBinder) {
            processingService = (service as ProcessingService.LocalBinder).service
            isBound = true
            // Activity 重建(转屏/小窗/改字号)后 busy/progressText 都是新的默认值, 而任务仍在
            // 服务里跑: 不回填就显示"空闲" —— 停止按钮消失, 再点运行会先把上一轮 SIGKILL 掉。
            restoredTaskActive = processingService?.isTaskRunning() == true
            val serviceTaskId = processingService?.currentTaskId ?: 0L
            if (restoredTaskId == 0L && hasRestorableTaskContext) restoredTaskId = serviceTaskId
            // 旧 Activity 可能刚好在状态保存后推进了 benchmark 的下一步。
            // Service 中的当前命令是权威状态，按命令恢复步骤并接管新 taskId。
            if (benchmarkInProgress && serviceTaskId > restoredTaskId) {
                val currentCommand = processingService?.lastTaskCommand ?: ""
                val currentStep = BENCH_MARK_COMMANDS.indexOfFirst { currentCommand.contains(it) }
                if (currentStep >= 0) {
                    restoredTaskId = serviceTaskId
                    restoredTaskBenchmarkIndex = currentStep
                    restoredTaskCommand = currentCommand
                    restoredTaskBenchmark = true
                    hasRestorableTaskContext = true
                    restoredTaskResultHandled = false
                }
            }
            if (restoredTaskCommand.isEmpty()) {
                restoredTaskCommand = processingService?.lastTaskCommand ?: ""
            }
            if (restoredTaskActive) {
                busy = true
                if (progressLogHelper == null) progressLogHelper = ProgressLogHelper().also { it.reset() }
                progressText = processingService?.lastProgressText ?: ""
            }
            // 通知栏"停止": 服务侧杀任务后经此回调复位界面(否则界面永远停在"处理中")
            processingService?.setStopListener { stopCommandState() }
            registerTaskFinishedListener()
            processingService?.setTaskProgressListener { taskId, line ->
                if (taskId == restoredTaskId && isBound && !activityDestroyed && !activityStateSaved) {
                    runOnUiThread {
                        if (!isBound || activityDestroyed || activityStateSaved || taskId != restoredTaskId) return@runOnUiThread
                        if (progressLogHelper == null) progressLogHelper = ProgressLogHelper().also { it.reset() }
                        progressLogHelper?.appendLine(line)
                        if (ProgressLogHelper.isProgressLine(line))
                            progressText = ProgressLogHelper.getProgressTextFor(this@MainActivity, line)
                        val now = System.currentTimeMillis()
                        if (now - lastLogUiUpdate >= 100) {
                            lastLogUiUpdate = now
                            log = progressLogHelper?.getDisplayText() ?: line
                        }
                    }
                }
            }
        }

        override fun onServiceDisconnected(arg0: ComponentName) {
            isBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            hasRestorableTaskContext = savedInstanceState.getBoolean(
                STATE_TASK_CONTEXT,
                savedInstanceState.getBoolean(STATE_TASK_PENDING, false),
            )
            restoredTaskCommand = savedInstanceState.getString(STATE_TASK_COMMAND, "") ?: ""
            restoredTaskModelName = savedInstanceState.getString(STATE_TASK_MODEL, "") ?: ""
            restoredTaskNcnn = savedInstanceState.getBoolean(STATE_TASK_NCNN, false)
            restoredTaskSaveOutput = savedInstanceState.getBoolean(STATE_TASK_SAVE, false)
            restoredTaskExportDirectory = savedInstanceState.getBoolean(STATE_TASK_EXPORT_DIR, false)
            restoredTaskOutputSavePath = savedInstanceState.getString(STATE_TASK_SAVE_PATH, "") ?: ""
            restoredTaskInputIsGif = savedInstanceState.getBoolean(STATE_TASK_INPUT_GIF, false)
            restoredTaskBenchmark = savedInstanceState.getBoolean(STATE_TASK_BENCHMARK, false)
            restoredTaskBenchmarkIndex = savedInstanceState.getInt(STATE_TASK_BENCHMARK_INDEX, 0)
            restoredTaskId = savedInstanceState.getLong(STATE_TASK_ID, 0L)
            restoredTaskResultHandled = savedInstanceState.getBoolean(STATE_TASK_RESULT_HANDLED, false)
            benchmarkInProgress = savedInstanceState.getBoolean(STATE_BENCHMARK_IN_PROGRESS, false)
        }
        enableEdgeToEdge()
        // 主题模式必须在首帧前读入, 否则深色模式启动时会先闪一帧浅色
        themeMode = getSharedPreferences("config", Activity.MODE_PRIVATE).getInt("themeMode", 0)
        setContent {
            AppTheme(colorMode = themeMode) {
                MainScreen()
            }
        }

        val serviceIntent = Intent(this, ProcessingService::class.java)
        bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE)

        val sp = getSharedPreferences("config", Activity.MODE_PRIVATE)
        prePng = sp.getBoolean("PrePng", true)
        preFrame = sp.getBoolean("PreFrame", true)

        val version = sp.getInt("version", 0)
        cache_dir = cacheDir.absolutePath

        val orientation = sp.getInt("ORIENTATION", 0)
        if (orientation == 1) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        } else if (orientation == 2) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else if (orientation == 3) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }

        dir = cache_dir + "/realsr"
        outputFile = File(dir, "output.png")
        outputGif = File(dir, "output.gif")
        inputFile = File(dir, "input.png")
        titleFile = File(dir, "img/realsr.png")
        // 只在真正冷启动时清理上次残留的临时图片: 转屏/小窗重建会走 destroy->create,
        // 若无条件删 input.png, 转屏即丢已选图, 任务进行中还会删掉 CLI 正在读的输入。
        if (savedInstanceState == null) {
            deleteFile(outputFile)
            deleteFile(outputGif)
            deleteFile(inputFile)
        }
        refreshHasInput()
        // 重建(转屏/小窗)时恢复已选图片的预览; 冷启动没有输入时展示空状态引导,
        // 不再把内置横幅当作用户图片显示(会带上虚假的“700 × 280 像素”)
        val restoredInput = inputFile
        if (savedInstanceState != null && hasInput && restoredInput?.isFile == true) {
            showImage(restoredInput, "")
        } else {
            showImage(null, "")
        }

        // 资源释放放后台: 首次安装/升级要拷 369MB(698 个文件), 主线程做必 ANR。
        // 只有全部成功才记版本号; 失败则下次启动重试(原子写保证不会留半截文件)。
        lifecycleScope.launch {
            val released = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                AssetsCopyer.releaseAssets(
                    this@MainActivity, "realsr", cache_dir, version == BuildConfig.VERSION_CODE
                )
            }
            assetsReady = released
            assetsPreparationFailed = !released
            if (released) {
                sp.edit().putInt("version", BuildConfig.VERSION_CODE).apply()
            } else {
                // 文案暂用字面量: 本次改动不新增 string 资源
                showSnackbar("资源释放失败,请检查存储空间后重启应用")
            }
        }

        selectCommand = sp.getInt("selectCommand", 2)
        requirePermission()
        readFileFromShare()
    }

    override fun onResume() {
        super.onResume()
        activityStateSaved = false
        reloadSettingsFromPreferences()
        if (completionReplayNeeded && isBound) {
            completionReplayNeeded = false
            processingService?.replayFinishedTask()
        }
    }

    internal fun reloadSettingsFromPreferences() {
        formats = resources.getStringArray(R.array.format)
        val sp = getSharedPreferences("config", Activity.MODE_PRIVATE)
        tileSize = sp.getInt("tileSize", 0)
        maxTileSize = sp.getInt("maxTileSize", 256)
        decensor = sp.getBoolean("decensor", false)
        keepScreen = sp.getBoolean("keepScreen", false)
        prePng = sp.getBoolean("PrePng", true)
        preFrame = sp.getBoolean("PreFrame", true)
        useCPU = sp.getBoolean("useCPU", false)
        mnnBackend = sp.getInt("mnnBackend", 3)
        mnnsrLoadOpt = sp.getInt("mnnsrLoadOpt", 0)
        mnnTuneMode = sp.getInt("mnnTuneMode", CommandParams.DEFAULT_TUNE_MODE)
        mnnAutoTile = sp.getInt("mnnAutoTile", 1)
        mnnAutoTileMargin = sp.getInt("mnnAutoTileMargin", -1)
        mnnDownscaleInterp = sp.getInt("mnnsrDownscaleInterp", 0)
        themeMode = sp.getInt("themeMode", 0)
        // 旧版按模型调优键已不适配全局档位, 直接清空
        if (sp.contains("tuneModels")) sp.edit().remove("tuneModels").apply()
        autoSave = sp.getBoolean("autoSave", false)
        showFinalCommand = sp.getBoolean("showFinalCommand", false)
        applyKeepScreen()
        notify = sp.getInt("notify", 0)
        format = sp.getInt("format", 0)
        dirOutputFormat = sp.getInt("dirOutputFormat", 0)
        name = sp.getInt("name", 0)
        name2 = sp.getInt("name2", 0)

        rebuildCommandList()

        savePath = sp.getString("savePath", "") ?: ""
        if (savePath.isEmpty()) savePath = galleryPath
        refreshMemoryEstimate()
    }

    /**
     * 应用已在前台时再次"分享到本应用": launchMode=singleTop 只会回调这里,
     * 之前没有覆写 → 第二次分享被完全忽略(界面仍是上一张图)。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readFileFromShare()
    }

    /**
     * 按当前的 [hiddenPrograms] / [useCustomLabel] 重建"过滤后的命令列表 + 标签列表"。
     *
     * 关键: [command] 与 [displayLabels] 必须是**同一套下标**(都经过 hiddenPrograms 过滤),
     * 否则隐藏任一程序后, 三维下拉的"标签 i"会配到"命令 j", 选 A 跑 B。
     * 重建时尽量保持用户当前选中的**命令**(按命令串找回下标), 而不是沿用旧下标
     * —— 过滤规则变化会让同一个下标指向另一条命令。
     */
    internal fun rebuildCommandList() {
        // 设置页勾选"隐藏程序"/切换自定义备注/改附加路径后不会触发 onResume(同一 Activity 内分页),
        // 故这里直接从 sp 重读并重建命令列表, 供设置页改动后立即调用。
        val sp = getSharedPreferences("config", Activity.MODE_PRIVATE)
        hiddenPrograms = sp.getStringSet("hiddenPrograms", HashSet()) ?: emptySet()
        useCustomLabel = sp.getBoolean("useCustomLabel", false)
        val presetLabels = resources.getStringArray(R.array.style_array)
        commandListManager = CommandListManager(
            presetLabels,
            (sp.getString("extraPath", "") ?: "").trim(),
            (sp.getString("extraCommand", "") ?: "").trim(),
            (sp.getString("classicalFilters", getString(R.string.default_classical_filters)) ?: "")
                .split(Regex("\\s+")).toTypedArray(),
            (sp.getString("magickFilters", getString(R.string.default_magick_filters)) ?: "")
                .split(Regex("\\s+")).toTypedArray(),
        ).also { it.loadCustomLabels(sp.getString("customLabels", "")) }

        val previous = command?.getOrNull(selectCommand)
        command = commandListManager?.getFilteredCommands(hiddenPrograms)
        displayLabels = commandListManager?.getFilteredLabels(hiddenPrograms, useCustomLabel)
            ?: emptyArray()
        val list = command
        val kept = if (previous != null && list != null) list.indexOf(previous) else -1
        selectCommand = when {
            kept >= 0 -> kept
            list == null || list.isEmpty() -> 0
            selectCommand >= list.size -> list.size - 1
            else -> selectCommand
        }
    }

    override fun onDestroy() {
        activityDestroyed = true
        cancelMemoryEstimate()
        super.onDestroy()
        if (isBound) {
            // 先摘掉回调再解绑: 服务可能比 Activity 活得久, 留着就是一个指向已销毁 Activity 的引用
            processingService?.setStopListener(null)
            processingService?.setTaskFinishedListener(null)
            processingService?.setTaskProgressListener(null)
            unbindService(connection)
            isBound = false
        }
        // 只在真正退出时清理临时文件; 转屏/小窗重建(isChangingConfigurations)要保留已选图片,
        // 否则旋转一次就得重新选图, 且会删掉正在处理的输入。
        if (isFinishing && !isChangingConfigurations) {
            deleteFile(outputFile)
            deleteFile(outputGif)
            deleteFile(inputFile)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        activityStateSaved = true
        if (hasRestorableTaskContext && (busy || restoredTaskActive || !progressText.isEmpty())) {
            outState.putBoolean(STATE_TASK_CONTEXT, true)
            outState.putBoolean(STATE_TASK_PENDING, !restoredTaskResultHandled)
            outState.putString(STATE_TASK_COMMAND, restoredTaskCommand)
            outState.putString(STATE_TASK_MODEL, restoredTaskModelName)
            outState.putBoolean(STATE_TASK_NCNN, restoredTaskNcnn)
            outState.putBoolean(STATE_TASK_SAVE, restoredTaskSaveOutput)
            outState.putBoolean(STATE_TASK_EXPORT_DIR, restoredTaskExportDirectory)
            outState.putString(STATE_TASK_SAVE_PATH, restoredTaskOutputSavePath)
            outState.putBoolean(STATE_TASK_INPUT_GIF, restoredTaskInputIsGif)
            outState.putBoolean(STATE_TASK_BENCHMARK, restoredTaskBenchmark)
            outState.putInt(STATE_TASK_BENCHMARK_INDEX, restoredTaskBenchmarkIndex)
            outState.putLong(STATE_TASK_ID, restoredTaskId)
            outState.putBoolean(STATE_TASK_RESULT_HANDLED, restoredTaskResultHandled)
            outState.putBoolean(STATE_BENCHMARK_IN_PROGRESS, benchmarkInProgress)
        }
    }

    private fun registerTaskFinishedListener() {
        processingService?.setTaskFinishedListener { taskId, result, error, success, elapsedMs ->
            runOnUiThread { handleServiceTaskFinished(taskId, result, error, success, elapsedMs) }
        }
    }

    /** Rebuilds the visible result while running one time only actions for its first delivery. */
    private fun showRestoredTaskResult(
        success: Boolean,
        result: String,
        error: String,
        elapsedMs: Long,
        runSideEffects: Boolean,
    ) {
        busy = false
        outputSavePath = restoredTaskOutputSavePath.takeIf { restoredTaskSaveOutput }.orEmpty()
        shareEnabled = canShareTaskOutput(
            success = success,
            benchmark = restoredTaskBenchmark,
            directoryExport = restoredTaskExportDirectory,
            commandProducesImage = restoredTaskCommand.contains("output.png"),
            inputIsGif = restoredTaskInputIsGif,
            outputFileExists = outputFile?.isFile == true,
            outputGifExists = outputGif?.isFile == true,
            savedOutputExists = restoredTaskSaveOutput && File(restoredTaskOutputSavePath).isFile,
        )
        progressText = getString(if (success) R.string.done else R.string.notification_fail)
        taskFailed = !success
        // 诊断日志里已有 finish/fail 精确耗时; 界面上只保留能读懂的结果一句话。
        taskFeedback = if (success) {
            getString(if (shareEnabled) R.string.home_result_ready else R.string.done)
        } else {
            getString(R.string.notification_fail) +
                if (error.isNotBlank()) "\n" + error.take(1000) else ""
        }

        val helper = ProgressLogHelper().also { it.reset() }
        if (restoredTaskBenchmark && success) {
            helper.appendLine("benchmark completed")
        } else {
            result.lineSequence().forEach { helper.appendLine(it) }
            if (error.isNotEmpty()) helper.appendLine("Error: $error")
            helper.appendLine(
                helper.getCompletionSummary(success, restoredTaskModelName, restoredTaskNcnn, elapsedMs / 1000f)
            )
        }
        log = helper.getFullLog()

        if (!success) return

        if (runSideEffects) {
            if (restoredTaskSaveOutput) {
                if (File(outputSavePath).exists()) checkSaveOutput()
                else showSnackbar(getString(R.string.output_not_exits))
            } else if (restoredTaskExportDirectory && inputFile?.isDirectory == true) {
                showSnackbar(getString(R.string.save_succeed) + "\n" + savePath.ifEmpty { galleryPath })
                val files = inputFile?.listFiles()
                if (files != null) {
                    scanFiles(files.map { savePath + File.separator + it.name }.toTypedArray())
                }
            }
        }

        if (restoredTaskCommand.contains("output.png")) {
            val gifFrames = outputFile?.takeIf { restoredTaskInputIsGif && it.isDirectory }
                ?.listFiles()
                ?.filter { it.isFile }
                ?.sortedBy { it.name }
                .orEmpty()
            when {
                outputFile?.isFile == true -> updateImage(outputFile!!.path, "${getString(R.string.hr)}\n$log", false)
                gifFrames.size > 1 ->
                    updateImage(gifFrames.first().path, "${getString(R.string.hr)}\n$log", false)
                else -> updateImage(dir + "/input.png", "${getString(R.string.lr)}\n$log", false)
            }
        } else {
            showImagePreview = false
        }
    }

    /** 执行 More 菜单中的命令(兼容 runFakeCommand 伪命令) */
    internal fun runMenuCommand(q: String) {
        if (fileOperationActive) return
        // 命令串里带 input.png 的都是"需要输入图片"的处理命令, 未选图时直接拒绝;
        // 基准测试(自带 img/PM5544.jpeg)/重置缓存/查看图片不受影响
        if (!hasInput && q.contains("input.png")) {
            showSnackbar(getString(R.string.select_image_first))
            return
        }
        if (!runFakeCommand(q)) {
            stopCommand()
            // 重置缓存是独立命令, 不拼接保存输出命令(saveOutputCmd 按输出格式生成
            // magick/cp 命令, 无输出文件时产生 shell 语法错误如 "unexpected ':'")
            val needSave = q != CMD_RESET_CACHE
            run20(q, false, needSave)
        }
    }

    /**
     * 只清理探测/调优缓存, 替代 shell 命令(之前 sh 执行 "rm -f *.cache" 报
     * "syntax error: unexpected ':'")。
     *
     * 清理目标与 CLI 实际落盘文件名一致(见 MNN-SR/mnnsr.cpp):
     *  - &lt;model&gt;.mnn.tile&lt;tag&gt; / .cache&lt;tag&gt; / .tuned&lt;tag&gt;(tag = "" / ".cl" / ".vk")
     *  - mnnsr-probe-water-* 探测时序回传临时文件
     * **保留** mnnsr-ncnn / libMNN*.so / models-*(删掉它们会让应用在重启前完全不可用),
     * 以及 input.png / output.png 等处理中间结果(清完只刷新"是否已选图")。
     *
     * @return 结果文本, 由调用方写进信息卡(信息卡会被 showImage 覆盖, 故不在这里直接赋值 log)
     */
    private fun resetCacheByApi(): String {
        val root = cacheDir
        var deleted = 0
        var failed = 0
        fun isProbeCache(name: String): Boolean {
            val n = name.lowercase()
            return n.contains(".tile") || n.contains(".cache") || n.contains(".tuned") ||
                n.contains(".probed") || n.startsWith("mnnsr-probe-water-")
        }
        try {
            root.walkTopDown().forEach { f ->
                if (!f.isFile || !isProbeCache(f.name)) return@forEach
                if (f.delete()) deleted++ else failed++
            }
            refreshHasInput()
            return getString(R.string.menu_reset_cache) + ": 已清理 $deleted 项探测缓存" +
                (if (failed > 0) "($failed 项删除失败)" else "")
        } catch (e: Exception) {
            e.printStackTrace()
            return "重置缓存失败: ${e.message}"
        }
    }

    /** 基准测试: mnnsr 为 JNI 调用(无独立可执行二进制), 不能用 shell 多命令; 逐条走 JNI 并串行执行 */
    internal fun runBenchmark() {
        stopCommand()
        if (!assetsReady) {
            showSnackbar(getString(R.string.assets_preparing))
            return
        }
        busy = true
        shareEnabled = false
        progressText = ""
        benchmarkInProgress = true
        restoredTaskBenchmark = true
        restoredTaskBenchmarkIndex = 0
        startBenchmarkStep(0)
    }

    private fun startBenchmarkStep(index: Int) {
        // busy 兼作"基准未取消"标志: stopCommand() 会把它置 false, 取消后不再串下一步
        if (index >= BENCH_MARK_COMMANDS.size) {
            benchmarkInProgress = false
            busy = false
            progressText = ""
            return
        }
        if (!busy || processingService == null || !isBound) {
            benchmarkInProgress = false
            busy = false
            progressText = ""
            return
        }
        // 上一步的"完成"必须清掉: 否则第 2 步全程(数十秒)标题栏都写着"完成"
        progressText = ""
        // 统一注入参数(后端/切块/加载优化/调优等)
        val cmd = buildMnnsrCommand(BENCH_MARK_COMMANDS[index])
        setRestorableTaskContext(cmd, true, index)
        progressLogHelper = ProgressLogHelper().also { it.reset() }
        startTaskAfterMemoryPlanning(cmd)
    }

    private fun setRestorableTaskContext(command: String, benchmark: Boolean, benchmarkIndex: Int) {
        completionReplayNeeded = false
        hasRestorableTaskContext = true
        restoredTaskCommand = command
        restoredTaskModelName = extractModelName(command)
        restoredTaskNcnn = true
        restoredTaskSaveOutput = false
        restoredTaskExportDirectory = false
        restoredTaskOutputSavePath = ""
        restoredTaskInputIsGif = inputIsGifAnimation
        restoredTaskBenchmark = benchmark
        restoredTaskBenchmarkIndex = benchmarkIndex
        restoredTaskResultHandled = false
        benchmarkInProgress = benchmark
    }

    private fun handleServiceTaskFinished(
        taskId: Long,
        result: String,
        error: String,
        success: Boolean,
        elapsedMs: Long,
    ) {
        if (activityStateSaved) {
            completionReplayNeeded = true
            return
        }
        if (!isBound || activityDestroyed || taskId == 0L || taskId != restoredTaskId ||
            processingService?.currentTaskId != taskId || !hasRestorableTaskContext) return

        restoredTaskActive = false
        busy = false
        val firstDelivery = processingService?.consumeTaskResult(taskId) == true
        restoredTaskResultHandled = true

        if (restoredTaskBenchmark) {
            val step = restoredTaskBenchmarkIndex
            log = "benchmark 第 ${step + 1} 步: " + if (success) "完成" else "失败" +
                (if (error.isNotEmpty()) "\n$error" else "")
            progressText = if (success) getString(R.string.done) else getString(R.string.notification_fail)
            if (firstDelivery && success && benchmarkInProgress && step + 1 < BENCH_MARK_COMMANDS.size) {
                busy = true
                startBenchmarkStep(step + 1)
                return
            }
            benchmarkInProgress = false
            if (success) log = "benchmark completed"
            hasRestorableTaskContext = true
            return
        }

        if (firstDelivery) {
            sendNotification(
                this,
                if (success) getString(R.string.done) else getString(R.string.notification_fail),
                !success && notify == 3,
            )
            showRestoredTaskResult(success, result, error, elapsedMs, true)
        } else {
            // The result is retained for UI restoration; its save and media effects run only once.
            showRestoredTaskResult(success, result, error, elapsedMs, false)
        }
    }

    internal fun extractModelName(cmd: String): String = CommandParams.extractModelName(cmd)

    /**
     * 切换当前命令(模型/倍率/参数三维组合的索引): 内存状态与 SharedPreferences 一起更新,
     * 下次启动自动保持上次选择。主页三个下拉与设置页"默认命令"都走这里, 避免两处状态漂移
     * (设置页改完切回主页时主页下拉能立即同步)。
     */
    internal fun applySelectCommand(index: Int) {
        if (command?.getOrNull(index) == null) return
        selectCommand = index
        getSharedPreferences("config", MODE_PRIVATE).edit().putInt("selectCommand", index).apply()
    }

    /** 当前界面状态对应的 mnnsr 注入参数(后端/切块/加载优化/去马赛克/调优档位) */
    internal fun mnnsrOptions() = CommandParams.MnnsrOptions(
        mnnBackend = mnnBackend,
        maxTileSize = maxTileSize,
        decensor = decensor,
        loadOpt = mnnsrLoadOpt,
        tuneMode = mnnTuneMode,
        autoTile = (mnnAutoTile == 1),
        autoTileMargin = mnnAutoTileMargin,
        downscaleInterp = mnnDownscaleInterp,
    )

    /** 统一注入 mnnsr 公共参数(委托 CommandParams, 规则见该类文档) */
    private fun buildMnnsrCommand(cmd: String): String =
        CommandParams.buildMnnsrCommand(cmd, mnnsrOptions())

    private fun requirePermission() {
        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), MY_PERMISSIONS_REQUEST
            )
        } else {
            ensureSaveDirectory()
        }
    }

    /** Ensure an export target exists immediately before a task can write into it. */
    private fun ensureSaveDirectory(): Boolean {
        val file = File(savePath)
        if (file.isFile) return false
        return file.isDirectory || file.mkdirs()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        if (requestCode == MY_PERMISSIONS_REQUEST) {
            if (grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                showSnackbar("Permission Denied")
            } else if (!ensureSaveDirectory()) {
                showSnackbar("无法创建保存目录")
            }
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && data != null) {
            val url = data.data
            if (requestCode == SELECT_MULTI_IMAGE) {
                // 多选选择器只选 1 张时系统只回 data(无 clipData): 两种形态都收,
                // 统一交给 handleSelectedImages(内部按 1 张/多张分流)
                val imageUris = ArrayList<Uri>()
                data.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) imageUris.add(clip.getItemAt(i).uri)
                }
                if (imageUris.isEmpty() && url != null) imageUris.add(url)
                if (imageUris.isNotEmpty()) handleSelectedImages(imageUris)
            }
        }
    }

    private fun sendNotification(mContext: Context, text: String?, force: Boolean) {
        // New Logic: 0=Silent, 1=Result, 2=Detailed, 3=Detailed(AutoDismiss).
        if (!force && (notify == 0 || notify == 3)) return

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (text == null) {
            notificationManager.cancel(NOTIFY_ID)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID_RESULT,
                getString(R.string.notification_channel_result),
                NotificationManager.IMPORTANCE_HIGH,
            )
            channel.description = "Shows result of image processing tasks"
            notificationManager.createNotificationChannel(channel)
        }

        val intent = Intent(this, MainActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT
                or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0),
        )

        val builder = NotificationCompat.Builder(mContext, CHANNEL_ID_RESULT)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setWhen(System.currentTimeMillis())
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setDefaults(Notification.DEFAULT_SOUND or Notification.DEFAULT_VIBRATE)
        notificationManager.notify(NOTIFY_ID, builder.build())
    }

    /** "工作时保持屏幕常亮": 设置页开关改动后也要立刻生效(不能等到下次 onResume) */
    internal fun applyKeepScreen() {
        if (keepScreen) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    internal fun stopCommand() {
        cancelMemoryEstimate()
        // busy/进度必须无条件复位: 旧实现只有在服务仍绑定时才清, 一旦服务异常解绑
        // (崩溃/被系统回收)用户点"停止"就无事发生, 按钮永久停在"处理中"。
        if (isBound && processingService != null) processingService?.cancelTask()
        stopCommandState()
    }

    /** 只复位界面状态(不发取消请求): 供通知栏"停止"回调使用, 那边的进程树已由服务杀掉。 */
    internal fun stopCommandState() {
        restoredTaskActive = false
        hasRestorableTaskContext = false
        benchmarkInProgress = false
        completionReplayNeeded = false
        busy = false
        progressText = ""
        taskFeedback = getString(R.string.home_task_stopped)
        taskFailed = false
    }

    // ==================== 命令执行 ====================

    // 主要的运行命令的方式
    @Synchronized
    fun run20(cmd: String, benchMarkMode: Boolean, sr: Boolean): Boolean {
        if (fileOperationActive) return false
        memoryEstimateInput = null
        cancelMemoryEstimate()
        // 资源释放(369MB)在后台线程进行: 未完成时 CLI/模型还不存在, 直接跑只会得到
        // "No such file" 一类误导性失败。主页按钮已置灰, 这里兜住菜单命令等其它入口。
        if (!assetsReady) {
            showSnackbar(getString(R.string.assets_preparing))
            return false
        }
        Log.i("run20", "cmd = $cmd")
        val timeStart = System.currentTimeMillis()
        var exportDir = false

        var finalCmd = cmd
        if (cmd.startsWith("./mnnsr-ncnn")
            || cmd.startsWith("./realcugan-ncnn")
            || cmd.startsWith("./resize-ncnn")
            || cmd.startsWith("./magick input")
            || cmd.startsWith("./Anime4k")
        ) {
            if (cmd.contains(" input.png ") && cmd.contains(" output.png ")) {
                if (inputFile?.isDirectory == true && !inputIsGifAnimation) {
                    exportDir = true
                    val safeSavePath = ShellUtils.escapeShellArgument(savePath)
                    finalCmd = cmd.replace(" output.png ", " $safeSavePath ")
                    val dirFormats = resources.getStringArray(R.array.dir_output_format)
                    if (dirOutputFormat > 0 && dirOutputFormat < dirFormats.size) {
                        if (!finalCmd.contains(" -f ") &&
                            finalCmd.matches("./(realcugan|mnnsr)-ncnn.*".toRegex())
                        ) {
                            finalCmd += " -f " + dirFormats[dirOutputFormat]
                        }
                    }
                }
                if (cmd.startsWith("./magick input.png") || cmd.startsWith("./resize-ncnn -i input.png")) {
                    Log.i("run20", "deleteFile $outputFile")
                    deleteFile(outputFile)
                }
            }

            busy = true
            taskFeedback = ""
            taskFailed = false
            shareEnabled = false
            progressText = ""
            // Keep the current input preview visible while the native task is running.
            // A successful task replaces it with the output in handleTaskCompletion().
            previewFullscreen = false
            modelName = "Real-ESRGAN-anime"
            if (cmd.matches(".+\\s-m(\\s+)\\S*models-.+".toRegex())) {
                modelName = cmd.replaceFirst(".+\\s-m(\\s+)\\S*models-(\\S+).*".toRegex(), "$2")
            }
            if (cmd.startsWith("./Anime4k")) {
                val m = Regex(".+\\s-m\\s+(\\S+).*").find(cmd)?.groupValues?.get(1)
                modelName = if (m != null) "Anime4k-$m" else "Anime4k"
            } else if (modelName.matches("(se|nose|pro)".toRegex())) {
                modelName = "Real-CUGAN-" + modelName
            } else if (cmd.startsWith("./realcugan-ncnn")) {
                modelName = "Real-CUGAN"
                if (cmd.contains(" -c "))
                    modelName += cmd.replaceFirst(".+\\s-c(\\s+)(\\S+)\\s.*".toRegex(), "-C$2")
                if (cmd.contains(" -n "))
                    modelName += cmd.replaceFirst(".+\\s-n(\\s+)(\\S+)\\s.*".toRegex(), "-Noise$2")
            } else if (cmd.matches(".+\\s-m(\\s+)(bicubic|bilinear|nearest|avir|de-nearest).*".toRegex())) {
                modelName = cmd.replaceFirst(
                    ".+\\s-m(\\s+)(bicubic|bilinear|nearest|lancir|avir|de-nearest).*".toRegex(),
                    "Classical-$2",
                )
            } else if (cmd.startsWith("./magick input")) {
                modelName = if (cmd.contains("-filter"))
                    cmd.replaceFirst(".*-filter\\s+(\\w+).+".toRegex(), "Magick-$1") else "Magick"
            } else if (cmd.startsWith("./mnnsr")) {
                if (cmd.matches(".+\\s-d\\s+\\d+\\s.*".toRegex())) {
                    modelName = "MNNSR-Decensor" + cmd.replaceFirst(".+\\s-d\\s+(\\d+)\\s.*".toRegex(), "$1")
                } else {
                    val v = CommandListManager.getNameFromModelPath(
                        cmd.replaceFirst(".+\\s-m(\\s+)(\\S+)\\s.*".toRegex(), "$2"), "MNNSR"
                    )
                    modelName = v[0]
                }
            }
        } else {
            modelName = "SR"
        }

        val runNcnn = benchMarkMode || modelName != "SR"
        // exportDir(目录批处理写 savePath)时 CLI 已直接把文件写进相册目录, 不能再追加
        // "cp output.png <相册>" —— 那个 output.png 已被删除、也不会再生成, cp 失败会让
        // 整条命令退出码非 0, 于是"导出成功却报失败 + 不触发媒体扫描"。
        var exportOneFile = runNcnn && !exportDir
            && (autoSave || (inputFile?.isDirectory == true && inputIsGifAnimation))
            && cmd.contains("output.png")
        if (benchMarkMode) {
            exportOneFile = false
            busy = true
            progressText = ""
        }
        val save = exportOneFile

        // Permission may have been granted after the initial activity setup, and a custom
        // output path may have been removed while the app was paused.  Create it again
        // before handing an export command to the native process.
        if ((save || exportDir) && !ensureSaveDirectory()) {
            busy = false
            progressText = ""
            showSnackbar("无法创建保存目录")
            return false
        }

        val builder = CommandBuilder()
        builder.append(finalCmd)
        if (save) {
            val exportCmd = saveOutputCmd()
            if (inputIsGifAnimation)
                builder.append(
                    ";./magick -delay $inputGifDelay output.png/* -loop 0 " +
                        ShellUtils.escapeShellArgument(outputSavePath)
                )
            else
                builder.append(";" + exportCmd)
        } else {
            outputSavePath = ""
        }

        val executionCmd = builder.build()
        val effectivelyFinalCmd = finalCmd
        val finalExportDir = exportDir

        if (isBound && processingService != null) {
            completionReplayNeeded = false
            hasRestorableTaskContext = true
            restoredTaskCommand = effectivelyFinalCmd
            restoredTaskModelName = modelName
            restoredTaskNcnn = runNcnn
            restoredTaskSaveOutput = save
            restoredTaskExportDirectory = finalExportDir
            restoredTaskOutputSavePath = outputSavePath
            restoredTaskInputIsGif = inputIsGifAnimation
            restoredTaskBenchmark = benchMarkMode
            restoredTaskBenchmarkIndex = 0
            restoredTaskResultHandled = false
            benchmarkInProgress = benchMarkMode
        }

        progressLogHelper = ProgressLogHelper()

        if (isBound && processingService != null) {
            progressLogHelper?.reset()
            startTaskAfterMemoryPlanning(executionCmd)
        } else {
            // busy 在上面已置 true: 未绑定分支必须回滚, 否则"运行"永久禁用
            busy = false
            progressText = ""
            showSnackbar("Service not bound")
            return false
        }
        return true
    }

    private fun startTaskAfterMemoryPlanning(executionCmd: String) {
        try {
            startService(Intent(this, ProcessingService::class.java))
        } catch (e: Exception) {
            Log.w("run20", "startService failed: ${e.message}")
        }
        val planner = memoryPlanner
        restoredTaskId = processingService?.startTask(executionCmd, dir, notify, null,
            Runnable { planner.cancelAndAwaitBlocking() }) ?: 0L
    }

    private fun runFakeCommand(q: String?): Boolean {
        if (q == null) return true
        if (q.isEmpty()) return true
        return when {
            q == "help" -> {
                showImage(titleFile, getString(R.string.command_reference))
                true
            }
            q == "in" -> {
                showImage(inputFile, getString(R.string.lr))
                true
            }
            q == "out" -> {
                showImage(outputFile, getString(R.string.hr))
                true
            }
            q.startsWith("show ") -> {
                var path = q.replaceFirst("\\s*show\\s+(\\S+)\\s*".toRegex(), "$1")
                var file = File(path)
                if (!file.exists()) {
                    path = dir + "/" + path
                    file = File(path)
                }
                showImage(file, getString(R.string.show) + path)
                true
            }
            q == "none" -> {
                showImage(null, getString(R.string.menu_reset_cache))
                true
            }
            q == CMD_RESET_CACHE -> {
                // 用 Android 文件 API 只清理探测/调优缓存, 替代 shell 命令:
                // 之前用 sh 执行 "rm -f *.cache" 等, 在拼接保存命令后报
                // "syntax error: unexpected ':'"; 文件 API 无 shell 解析问题。
                showImage(null, resetCacheByApi())
                true
            }
            else -> false
        }
    }

    companion object {
        internal const val SELECT_MULTI_IMAGE = 2
        private const val STATE_TASK_PENDING = "task_pending"
        private const val STATE_TASK_CONTEXT = "task_context"
        private const val STATE_TASK_COMMAND = "task_command"
        private const val STATE_TASK_MODEL = "task_model"
        private const val STATE_TASK_NCNN = "task_ncnn"
        private const val STATE_TASK_SAVE = "task_save"
        private const val STATE_TASK_EXPORT_DIR = "task_export_dir"
        private const val STATE_TASK_SAVE_PATH = "task_save_path"
        private const val STATE_TASK_INPUT_GIF = "task_input_gif"
        private const val STATE_TASK_BENCHMARK = "task_benchmark"
        private const val STATE_TASK_BENCHMARK_INDEX = "task_benchmark_index"
        private const val STATE_TASK_ID = "task_id"
        private const val STATE_TASK_RESULT_HANDLED = "task_result_handled"
        private const val STATE_BENCHMARK_IN_PROGRESS = "benchmark_in_progress"
        private const val MY_PERMISSIONS_REQUEST = 100
        private val BENCH_MARK_COMMANDS = arrayOf(
            // 输出写到 img/ 下, 不覆盖用户已选的 input.png(旧实现会把基准图当输入留下)
            "./mnnsr-ncnn -i img/PM5544.jpeg -o img/bench1.png  -m models-Real-ESRGAN/x4.mnn -P 10",
            "./mnnsr-ncnn -i img/bench1.png -o img/bench2.png  -m models-Real-ESRGANv3-anime/x4.mnn -s 4 -P 10",
        )
        internal const val CMD_RESET_CACHE =
            ";rm -f *.cache;rm -f */*.cache;chmod +x *; echo Cache has been reset.;ls"
        // 必须与 ProcessingService 的前台通知 id 不同(那边是 1): 同 id 会让"处理完成"的
        // 结果通知直接顶掉前台服务的进行中通知, 用户看不到进度条/无法从通知栏停止。
        private const val NOTIFY_ID = 2
        private const val CHANNEL_ID_RESULT = "channel_result"
    }
}
