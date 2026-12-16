package com.tumuyan.ncnn.realsr

import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.icu.text.SimpleDateFormat
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.ArrayList
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.lifecycle.lifecycleScope

internal fun MainActivity.openImagePicker() {
    if (busy || fileOperationActive || !assetsReady) return
    // 主页选图统一走多选: 选 1 张按单图处理, 多张则整批导出到相册(替代原"目录批处理"页)。
    // 用 ACTION_GET_CONTENT + EXTRA_ALLOW_MULTIPLE: 只选 1 张时系统只回 data(无 clipData),
    // 结果处理里两种形态都接(见 onActivityResult)。
    val intent = Intent(Intent.ACTION_GET_CONTENT)
    intent.type = "image/*"
    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    startActivityForResult(intent, MainActivity.SELECT_MULTI_IMAGE)
}

internal fun MainActivity.runSelectedCommand() {
    if (busy || fileOperationActive || !assetsReady) return
    // 未选图时不启动处理(主页"运行"按钮已置灰, 这里兜住其它调用路径)
    if (!hasInput) {
        showSnackbar(getString(R.string.select_image_first))
        return
    }
    stopCommand()
    log = ""
    val cmds = command
    val cmdHead = cmds?.getOrNull(selectCommand) ?: return
    // 统一参数注入(mnnsr 后端/切块/调优, ncnn -t/-g, Anime4k -p), 规则集中 in CommandParams
    val cmd = StringBuilder(CommandParams.injectParams(cmdHead, tileSize, useCPU, mnnsrOptions()))
    deleteFile(outputFile)
    if (inputIsGifAnimation) {
        outputGif?.delete()
        outputFile?.mkdir()
    }
    if (showFinalCommand) {
        showSnackbar(cmd.toString())
    }
    run20(cmd.toString(), false, true)
}

internal fun MainActivity.cancelFileOperation() {
    fileOperationJob?.cancel()
}

internal fun MainActivity.saveOutput() {
    if (busy || fileOperationActive || !shareEnabled) return
    val source = if (inputIsGifAnimation) outputGif?.takeIf { it.isFile }
        ?: outputSavePath.takeIf { it.isNotBlank() }?.let(::File) else outputFile
    if (source?.isFile != true) {
        showSnackbar(getString(R.string.output_not_exits))
        return
    }
    // Capture the destination and format before dispatching; settings may change while saving.
    val previousSavePath = outputSavePath
    saveOutputCmd()
    val destination = File(outputSavePath)
    outputSavePath = previousSavePath
    val selectedFormat = format
    val animated = inputIsGifAnimation
    val quality = formats.getOrNull(selectedFormat)?.replace(Regex("[a-zA-Z%\\s]+"), "") ?: ""
    fileOperationText = getString(R.string.file_saving)
    fileOperationJob = lifecycleScope.launch {
        try {
            val saved = withContext(Dispatchers.IO) {
                if (!destination.parentFile!!.isDirectory && !destination.parentFile!!.mkdirs())
                    throw IOException("Cannot create output directory")
                val stage = File(destination.parentFile, ".save-${java.util.UUID.randomUUID()}.${if (selectedFormat == 3 && !animated) "png" else destination.extension}")
                var heicStage: File? = null
                try {
                    if (animated || selectedFormat == 0 || selectedFormat == 3) {
                        copyImageStream(source.inputStream(), stage)
                    } else {
                        val args = mutableListOf(source.absolutePath)
                        if (quality.isNotBlank()) args += listOf("-quality", quality)
                        args += stage.absolutePath
                        runImageTool(File(dir), *args.toTypedArray())
                    }
                    currentCoroutineContext().ensureActive()
                    var actualDestination = destination
                    var stagedResult = stage
                    if (!animated && selectedFormat == 3) {
                        val candidate = File(stage.path.removeSuffix(".png") + ".heic")
                        heicStage = candidate
                        if (convertOutputToHeic(candidate.path)) stagedResult = candidate
                        else actualDestination = File(destination.path.removeSuffix(".heic") + ".png")
                    }
                    currentCoroutineContext().ensureActive()
                    actualDestination = availableOutputFile(actualDestination)
                    if (stagedResult.length() <= 0 || !stagedResult.renameTo(actualDestination))
                        throw IOException("Cannot install saved output")
                    actualDestination
                } finally {
                    stage.delete()
                    heicStage?.delete()
                }
            }
            outputSavePath = saved.absolutePath
            checkSaveOutput()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("saveOutput", "Saving failed", e)
            showSnackbar(getString(R.string.save_fail))
        } finally {
            fileOperationText = ""
            fileOperationJob = null
        }
    }
}

/** HEIF 转码允许的最大长边: 超过则整幅解码必然 OOM(8192² ARGB_8888 ≈ 268MB)。 */
private const val MAX_HEIC_SIDE = 4096

// HEIF 输出转码: 用 Android 原生 HEIF 编码(API 34+), 不支持时回退 PNG。
// Bitmap.CompressFormat.valueOf("HEIF") 运行时获取, 避免 compileSdk 28 编译期依赖。
//
// 大图保护: 先用 inJustDecodeBounds 只读尺寸, 长边 > MAX_HEIC_SIDE 时**不整幅解码**,
// 直接提示改用 PNG/JPG 并保留 PNG(审查 P1-6: 原先 decodeFile 无采样, 且
// catch(Exception) 拦不住 OutOfMemoryError → 直接崩进程)。
// 返回 true 表示已成功写出 .heic(临时 png 已删除), false 表示已回退为 PNG。
private fun MainActivity.convertOutputToHeic(dst: String): Boolean {
    // 临时 png 路径: 用 removeSuffix 而非 replace(目录名含 "heic" 时 replace 会算错)
    val srcPng = dst.removeSuffix(".heic") + ".png"
    try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(srcPng, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) {
            showSnackbar("HEIF 导出失败: 读不到图片尺寸, 已保存为 PNG")
            return false
        }
        if (maxOf(w, h) > MAX_HEIC_SIDE) {
            // 保留 PNG, 不删除: 用户至少拿到可用的结果
            showSnackbar("HEIF 导出仅支持长边 ≤ $MAX_HEIC_SIDE(当前 ${w}x$h), 已保存为 PNG")
            return false
        }
        val bmp = BitmapFactory.decodeFile(srcPng)
        if (bmp == null) {
            showSnackbar("HEIF 导出失败: 解码为空, 已保存为 PNG")
            return false
        }
        try {
            val heif = try {
                Bitmap.CompressFormat.valueOf("HEIF")
            } catch (e: Exception) {
                null
            }
            if (heif == null) {
                showSnackbar("设备不支持 HEIF 编码, 已保存为 PNG")
                return false
            }
            FileOutputStream(dst).use { out ->
                if (!bmp.compress(heif, 95, out)) {
                    File(dst).delete()   // 清掉可能写了一半的 .heic
                    showSnackbar("HEIF 编码失败, 已保存为 PNG")
                    return false
                }
            }
            File(srcPng).delete()   // 转码成功, 删除临时 png
            return true
        } finally {
            bmp.recycle()
        }
    } catch (e: OutOfMemoryError) {
        // 尺寸已在上面拦过, 这里是兜底(压缩阶段也可能 OOM): 不崩进程
        Log.e("convertOutputToHeic", "HEIF 转码 OOM, 回退 PNG", e)
        File(dst).delete()
        showSnackbar("图片过大, HEIF 导出失败, 已保存为 PNG")
        return false
    } catch (e: Exception) {
        e.printStackTrace()
        File(dst).delete()   // 清掉可能写了一半的 .heic
        showSnackbar("HEIF 保存失败: ${e.message}, 已保存为 PNG")
        return false
    }
}

// ==================== 文件与分享 ====================

/**
 * 取文件名去掉扩展名后的主体。
 *
 * 别写成 `raw.replaceFirst("\\.[^.]+$", "")`: Kotlin 会解析到**字面量**重载(不认正则),
 * 找不到字面量 "\\.[^.]+$" 就把原名原样返回 —— 实测多图导出的文件名是
 * `9710.png_1128_213844.png`(扩展名跑到中间)。这里按最后一个 '.' 截断, 无可截断时原样返回。
 */
internal fun baseNameOf(raw: String?): String {
    val name = raw ?: return ""
    val dot = name.lastIndexOf('.')
    return if (dot > 0) name.substring(0, dot) else name
}

internal fun MainActivity.readFileFromShare() {
    when (intent.action) {
        Intent.ACTION_SEND -> intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let {
            handleSelectedImages(arrayListOf(it))
        }
        Intent.ACTION_SEND_MULTIPLE -> handleSelectedImages(intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
    }
}

internal data class MediaStoreImageRecoveryTarget(val volumeName: String?, val id: Long)

internal fun mediaStoreImageTargetForRecovery(
    scheme: String?,
    authority: String?,
    pathSegments: List<String>,
): MediaStoreImageRecoveryTarget? {
    if (!scheme.equals("content", ignoreCase = true) || authority != "media") return null
    val id = pathSegments.lastOrNull()?.toLongOrNull() ?: return null
    val imagesIndex = pathSegments.lastIndex - 2
    val isMediaStoreImage = imagesIndex >= 0 &&
        pathSegments[imagesIndex] == "images" && pathSegments[imagesIndex + 1] == "media"
    if (isMediaStoreImage) {
        return MediaStoreImageRecoveryTarget(pathSegments.getOrNull(imagesIndex - 1), id)
    }
    val isPhotoPickerImage = pathSegments.size >= 4 &&
        pathSegments.first() in setOf("picker", "picker_get_content") &&
        pathSegments[pathSegments.lastIndex - 1] == "media"
    return if (isPhotoPickerImage) MediaStoreImageRecoveryTarget(null, id) else null
}

/**
 * 打开所选图片的输入流；支持文件 URI，并对内容 URI 按 Photo Picker/MediaStore id 和 DATA 路径逐级降级。
 *
 * 背景(真机 ColorOS 16 / Android 16 实测): PhotoPicker(GET_CONTENT)返回的 uri 形如
 * `content://media/picker_get_content/0/<pkg>/media/9695`, 其 `_data` 列指向
 * `/sdcard/.transforms/synthetic/...` 下的合成文件 —— 该文件在本机并不存在, 于是
 * `openInputStream` 抛 `FileNotFoundException: open failed: ENOENT`。同一个 id 在
 * MediaStore 里仍是正常条目(id 9695 → /storage/emulated/0/Pictures/t800.png),
 * 所以按 id 重开一次即可恢复; 再不行才回落到 DATA 路径。
 * 旧代码直接 openInputStream 并只 printStackTrace, 用户点"选图"后**毫无反应**。
 */
private fun MainActivity.openImageStream(uri: Uri): InputStream? {
    if (uri.scheme == "file") {
        val file = uri.path?.let(::File) ?: return null
        return try {
            FileInputStream(file)
        } catch (e: Exception) {
            Log.w("openImageStream", "file URI open failed: ${e.message}")
            null
        }
    }
    try {
        contentResolver.openInputStream(uri)?.let { return it }
        Log.w("openImageStream", "openInputStream returned null for $uri")
    } catch (e: Exception) {
        Log.w("openImageStream", "direct open failed: ${e.message}")
    }
    // 兜底 1: 仅把系统 media provider 的 Photo Picker/Images URI 末段作为 MediaStore 行 id。
    mediaStoreImageTargetForRecovery(uri.scheme, uri.authority, uri.pathSegments)?.let { target ->
        val mediaBaseUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && target.volumeName != null) {
            MediaStore.Images.Media.getContentUri(target.volumeName)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val mediaUri = ContentUris.withAppendedId(mediaBaseUri, target.id)
        try {
            contentResolver.openInputStream(mediaUri)?.let {
                Log.w("openImageStream", "recovered via MediaStore volume=${target.volumeName} id=${target.id}")
                return it
            }
        } catch (e: Exception) {
            Log.w("openImageStream", "MediaStore id ${target.id} failed: ${e.message}")
        }
    }
    // 兜底 2: 直接读 DATA 列给的路径(仅当确实可读)
    val absolute = UriUntils.queryAbsolutePath(this, uri)
    if (!absolute.isNullOrEmpty()) {
        val f = File(absolute)
        if (f.canRead()) {
            Log.w("openImageStream", "recovered via DATA path $absolute")
            return FileInputStream(f)
        }
    }
    return null
}

internal fun MainActivity.handleSelectedImages(uris: ArrayList<Uri>?) {
    if (uris.isNullOrEmpty()) return
    if (busy || fileOperationActive) {
        showSnackbar(getString(R.string.file_wait_for_task))
        return
    }
    val request = uris.toList()
    val preprocess = prePng
    val splitAnimation = preFrame
    val naming = name2
    val selected = command?.getOrNull(selectCommand) ?: ""
    val label = displayLabels.getOrNull(selectCommand) ?: ""
    val targetInput = inputFile ?: return
    fileOperationText = getString(R.string.file_importing, 0, request.size)
    cancelMemoryEstimate()
    fileOperationJob = lifecycleScope.launch {
        val transaction = InputFileTransaction(targetInput)
        try {
            // A share can arrive during first-run asset extraction; conversion needs magick.
            while (!assetsReady) {
                if (assetsPreparationFailed) throw IOException("Assets unavailable")
                if (fileOperationText != getString(R.string.assets_preparing))
                    fileOperationText = getString(R.string.assets_preparing)
                delay(100)
            }
            val imported = withContext(Dispatchers.IO) {
                if (request.size > 1 && !transaction.stage.mkdirs()) throw IOException("Cannot stage batch")
                val time = SimpleDateFormat("MMdd_HHmmss", Locale.ROOT).format(Date())
                val algorithm = CommandParams.algorithmNameOf(selected, label).let { if (it.isEmpty()) "" else "-$it" }
                var last = ImportedImage()
                var lastName = ""
                val progressInterval = (request.size - 1) / 100 + 1
                request.forEachIndexed { index, uri ->
                    currentCoroutineContext().ensureActive()
                    if (index == 0 || index == request.lastIndex || (index + 1) % progressInterval == 0) {
                        withContext(Dispatchers.Main) {
                            fileOperationText = getString(R.string.file_importing, index + 1, request.size)
                        }
                    }
                    val original = baseNameOf(UriUntils.getFileName(uri, this@handleSelectedImages))
                        .substringAfterLast('/').substringAfterLast('\\').ifBlank { "image" }
                    lastName = original
                    val target = if (request.size == 1) transaction.stage else {
                        val stem = when (naming) {
                            0 -> "${original}_$time"
                            1 -> "${original}_$index"
                            2 -> "${time}_$index"
                            3 -> "${time}_$original"
                            4 -> original + algorithm
                            5 -> original + algorithm + "-" + time
                            else -> original
                        }
                        var candidate = File(transaction.stage, "$stem.png")
                        var suffix = 0
                        while (candidate.exists()) candidate = File(transaction.stage, "${stem}_${++suffix}.png")
                        candidate
                    }
                    val stream = openImageStream(uri) ?: throw IOException("Cannot read image")
                    last = importImage(stream, target, File(dir), preprocess, splitAnimation && request.size == 1)
                    currentCoroutineContext().ensureActive()
                }
                last to lastName
            }
            currentCoroutineContext().ensureActive()
            // Only atomic renames run on Main; cleanup of the previous batch remains on IO.
            transaction.commit()
            invalidateRestorableTaskResult()
            inputFileName = imported.second
            inputIsGifAnimation = imported.first.animated
            inputGifDelay = imported.first.frameDelay
            shareEnabled = false
            taskFeedback = ""
            taskFailed = false
            outputSavePath = ""
            previewFullscreen = false
            refreshHasInput()
            updateImage(inputFile!!.path, if (request.size == 1) getString(R.string.lr)
                else getString(R.string.input_file_size, request.size), false, request.size == 1 && !inputIsGifAnimation)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("importImage", "Import failed", e)
            showSnackbar(getString(R.string.cannot_read_image))
        } catch (e: OutOfMemoryError) {
            Log.e("importImage", "Import exhausted memory", e)
            showSnackbar(getString(R.string.cannot_read_image))
        } finally {
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { transaction.close() }
                fileOperationText = ""
                fileOperationJob = null
            }
        }
    }
}

/**
 * 取可分享的 content:// uri。
 * 目标不在 file_paths 声明的 root 内(自定义保存目录/SD 卡)时 FileProvider 会抛
 * IllegalArgumentException 导致分享直接崩溃; 这里兜底复制到 cache/realsr/share/ 再取 uri,
 * 仍失败返回 null, 由调用方提示"文件不存在", 不再崩溃。
 */
private suspend fun MainActivity.uriForShare(file: File): Uri? {
    val authority = BuildConfig.APPLICATION_ID + ".fileprovider"
    try {
        return FileProvider.getUriForFile(this, authority, file)
    } catch (e: Exception) {
        Log.w("shareImage()", "getUriForFile failed, fallback to cache copy: ${e.message}")
    }
    return try {
        val shareDir = File(cacheDir, "realsr/share")
        if (!shareDir.isDirectory && !shareDir.mkdirs()) return null
        val dst = File(shareDir, file.name)
        copyImageStream(file.inputStream(), dst)
        FileProvider.getUriForFile(this, authority, dst)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("shareImage()", "fallback share copy failed", e)
        null
    }
}

internal fun MainActivity.shareImage(path: String) {
    if (busy || fileOperationActive || !shareEnabled) return
    val savedPath = outputSavePath
    val cachedFile = File(dir, path)
    fileOperationText = getString(R.string.file_sharing)
    fileOperationJob = lifecycleScope.launch {
        try {
            val share = withContext(Dispatchers.IO) {
                val file = savedPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                    ?: cachedFile.takeIf { it.isFile } ?: throw IOException("Missing output")
                val uri = uriForShare(file) ?: throw IOException("Cannot share output")
                file.extension.lowercase(Locale.ROOT) to uri
            }
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = when (share.first) {
                    "png" -> "image/png"
                    "jpg", "jpeg" -> "image/jpeg"
                    "webp" -> "image/webp"
                    "heif", "heic" -> "image/heif"
                    "gif" -> "image/gif"
                    else -> "image/*"
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_STREAM, share.second)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.home_share)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("shareImage", "Share failed", e)
            showSnackbar(getString(R.string.output_not_exits))
        } finally {
            fileOperationText = ""
            fileOperationJob = null
        }
    }
}

internal fun MainActivity.scanFiles(filePath: Array<String>) {
    Log.i("scanFiles()", "length=${filePath.size}")
    try {
        MediaScannerConnection.scanFile(applicationContext, filePath, null) { _, _ -> }
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

internal fun MainActivity.checkSaveOutput() {
    val file = File(outputSavePath)
    if (file.exists()) {
        val intent = Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE)
        intent.data = Uri.fromFile(file)
        sendBroadcast(intent)
        showSnackbar(getString(R.string.save_succeed) + "\n" + outputSavePath)
    } else {
        showSnackbar(getString(R.string.save_fail))
    }
}

// 生成输出图片的保存命令。采用"延迟转义"策略：在字符串构建阶段不进行转义，仅在最终返回时统一转义。
internal fun MainActivity.saveOutputCmd(): String {
    val f = SimpleDateFormat("MMdd_HHmmss", Locale.ROOT)
    outputSavePath = savePath + File.separator
    when (name) {
        0 -> outputSavePath += modelName + "_" + f.format(Date())
        1 -> outputSavePath += inputFileName + "_" + modelName + "_" + f.format(Date())
        2 -> outputSavePath += inputFileName + "_" + modelName
        3 -> outputSavePath += inputFileName + "_" + f.format(Date())
        4 -> outputSavePath += inputFileName
        else -> outputSavePath += "output"
    }

    var cmd: String
    if (inputIsGifAnimation) {
        outputSavePath += ".gif"
        cmd = "cp " + dir + "/output.gif"
    } else if (format == 0) {
        outputSavePath += ".png"
        cmd = "cp " + dir + "/output.png"
    } else {
        // Automatic task export is appended to the service command; manual export uses the IO worker.
        if (format == 1) {
            outputSavePath += ".webp"
            cmd = "./magick output.png"
        } else if (format == 2) {
            outputSavePath += ".gif"
            cmd = "./magick output.png"
        } else if (format == 3) {
            // HEIF 输出: magick 无 HEIF 编码器, 先复制为临时 png, 由 convertOutputToHeic 转码为 .heic
            outputSavePath += ".heic"
            cmd = "cp " + dir + "/output.png " + ShellUtils.escapeShellArgument(outputSavePath.replace(".heic", ".png"))
            return cmd
        } else {
            outputSavePath += ".jpg"
            val q = formats[format].replace(Regex("[a-zA-Z%\\s]+"), "")
            cmd = if (q.length > 0) "./magick output.png -quality $q" else "./magick output.png"
        }
    }
    return cmd + " " + ShellUtils.escapeShellArgument(outputSavePath)
}

internal fun MainActivity.cancelMemoryEstimate() {
    memoryPlanner.cancel()
    memoryEstimateJob?.cancel()
    memoryEstimateJob = null
}

internal fun MainActivity.refreshMemoryEstimate() {
    cancelMemoryEstimate()
    val path = memoryEstimateInput ?: return
    if (busy || fileOperationActive || !assetsReady) return
    val baseCommand = command?.getOrNull(selectCommand) ?: return
    if (!baseCommand.trim().startsWith("./mnnsr-ncnn")) {
        log = memoryEstimateBase
        return
    }
    val currentCommand = CommandParams.buildMnnsrCommand(baseCommand, mnnsrOptions())
    val base = memoryEstimateBase
    val pending = "$base, 正在预估 MNN 内存…"
    log = pending
    memoryEstimateJob = lifecycleScope.launch {
        val suffix = withContext(Dispatchers.IO) { estimateMemorySuffix(File(path), currentCommand) }
        val latest = command?.getOrNull(selectCommand)?.let {
            CommandParams.buildMnnsrCommand(it, mnnsrOptions())
        }
        if (!busy && memoryEstimateInput == path && latest == currentCommand && log == pending) {
            log = base + suffix
        }
    }
}

private suspend fun MainActivity.estimateMemorySuffix(file: File, cur: String): String {
    try {
        fun intOption(flag: String): Int? = Regex("(?:^|\\s)" + Regex.escape(flag) + "\\s*(-?\\d+)")
            .findAll(cur).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return ""
        if ((intOption("-d") ?: -1) != -1) return ", 当前模式暂不支持内存预估"
        var alphaSample = 1
        while ((maxOf(w, h).toLong() + alphaSample - 1L) / alphaSample > 16L) alphaSample *= 2
        val hasAlpha = try {
            val probe = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
                inSampleSize = alphaSample
                inScaled = false
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })
            if (probe == null) true else try { probe.hasAlpha() } finally { probe.recycle() }
        } catch (_: Exception) {
            true
        } catch (_: OutOfMemoryError) {
            true
        }
        val s = intOption("-s") ?: 4

        // -m 支持含空格路径; 去除 shell 引号后与 CLI 的工作目录 dir 对齐。
        val rawModel = Regex("(?:^|\\s)-m\\s+(.+?)(?=\\s+-[a-zA-Z]|$)").findAll(cur)
            .lastOrNull()?.groupValues?.get(1)?.trim()
        val modelArg = rawModel?.let {
            if (it.length >= 2 && (it.first() == '\'' || it.first() == '"') && it.last() == it.first())
                it.substring(1, it.length - 1)
            else it
        } ?: "models-MNN/ESRGAN-MoeSR-jp_Illustration-x4.mnn"
        var modelFile: File? = null
        var modelBytes = 0L
        for (modelPath in MnnMemoryEstimator.modelCandidates(modelArg, s)) {
            val candidate = if (modelPath.startsWith("/")) File(modelPath) else File(dir, modelPath)
            if (candidate.isFile) {
                modelFile = candidate
                modelBytes = candidate.length()
                break
            } else {
                try {
                    assets.openFd("realsr/$modelPath").use { modelBytes = it.length }
                    break
                } catch (_: Exception) {
                }
            }
        }
        if (modelBytes <= 0L) return ""

        val backend = MnnMemoryEstimator.effectiveBackend(cur)
        val configuredTile = MnnMemoryEstimator.normalizedTile(intOption("-t") ?: 0) ?: return ""
        val auto = Regex("(?:^|\\s)-a(?:\\s|$|\\d)").containsMatchIn(cur)
        // getopt's optional -a argument must be attached (-a768).
        val autoCap = Regex("(?:^|\\s)-a(\\d+)").findAll(cur).lastOrNull()
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 64..8192 } ?: 1024
        val tileCap = if (auto) minOf(configuredTile, autoCap) else configuredTile
        val backendTag = when (backend) {
            0 -> ".cpu"
            3 -> ".cl"
            7 -> ".vk"
            else -> ""
        }

        var tile = tileCap
        var tileSource = "回落值"
        if (auto && modelFile != null && backendTag.isNotEmpty()) {
            try {
                val tileText = File(modelFile.absolutePath + ".tile" + backendTag).readText().trim()
                val cached = MnnMemoryEstimator.resolveAutoTile(tileText, tileCap, intOption("-A") ?: -1)
                if (cached != null) {
                    tile = cached
                    tileSource = "探测值"
                }
            } catch (_: Exception) {
            }
        }

        val actualModel = modelFile ?: return ", 暂无法预估内存（模型尚未就绪）"
        val plan = memoryPlanner.prepare(File(dir), actualModel, backend, tile, intOption("-c") ?: 0)
            ?: return ", 暂无法预估内存（内存规划未完成）"
        val blendEnabled = (intOption("-B") ?: 1) == 1
        val estimate = MnnMemoryEstimator.estimatePlan(
            width = w,
            height = h,
            scale = s,
            modelBytes = modelBytes,
            blendEnabled = blendEnabled,
            plan = plan,
            padding = intOption("-P") ?: intOption("-p") ?: 12,
            reflectPadding = MnnMemoryEstimator.reflectionEnabled(cur),
            prefetch = (intOption("-l") ?: 0) >= 1,
            hasAlpha = hasAlpha,
        ) ?: return ""
        val tileNote = if (auto && tileSource != "探测值") "自动切块上限${plan.tile}"
            else "切块${plan.tile}"
        val backendName = when (plan.backend) { 0 -> "CPU"; 3 -> "OpenCL"; 7 -> "Vulkan"; else -> "MNN" }
        val alphaNote = if (hasAlpha) ", 透明通道按上限计" else ""
        return ", 预计内存约 ${estimate.totalMb} MB（模型内存规划, $backendName, x$s, $tileNote, " +
            "单块输出约 ${estimate.tileOutputMb} MB$alphaNote）"
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("MnnMemoryEstimate", "Memory planning failed", e)
        return ", 暂无法预估内存"
    }
}

internal fun MainActivity.updateImage(path: String, text: String, keepScreen: Boolean, withEstimate: Boolean = false) {
    Log.i("saveInputImage", "runOnUiThread")
    val file = File(path)
    runOnUiThread {
        cancelMemoryEstimate()
        memoryEstimateInput = null
        imageRevision++
        if (file.exists()) {
            if (file.isDirectory) {
                val firstImage = file.listFiles()?.firstOrNull()
                if (firstImage != null) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(firstImage.absolutePath, bounds)
                    imageDimensions = bounds.outWidth.takeIf { it > 0 }?.let { width ->
                        bounds.outHeight.takeIf { it > 0 }?.let { height -> width to height }
                    }
                    previewUnavailable = bounds.outWidth <= 0 || bounds.outHeight <= 0
                    showImagePreview = !previewUnavailable
                    imagePath = firstImage.path
                    if (file.absolutePath == inputFile?.absolutePath) sourceImageDimensions = imageDimensions
                    Log.i("saveInputImage", "finish, directory")
                } else {
                    imageDimensions = null
                    previewUnavailable = false
                    showImagePreview = false
                    Log.i("saveInputImage", "finish, empty directory")
                }
                log = text
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                imageDimensions = bounds.outWidth.takeIf { it > 0 }?.let { width ->
                    bounds.outHeight.takeIf { it > 0 }?.let { height -> width to height }
                }
                previewUnavailable = bounds.outWidth <= 0 || bounds.outHeight <= 0
                showImagePreview = !previewUnavailable
                imagePath = path
                // 只有输入图(选中时/转屏恢复时)才记住原图尺寸; 结果预览保留它用于对照
                if (file.absolutePath == inputFile?.absolutePath) sourceImageDimensions = imageDimensions
                // 仅在选中输入图片时估算内存; 处理完成后显示输出图不估算(避免对输出图重复放大)
                log = getImageResolution(file, text)
                memoryEstimateBase = log
                memoryEstimateInput = if (withEstimate) path else null
                Log.i("saveInputImage", "finish, file")
            }
        } else {
            imageDimensions = null
            previewUnavailable = false
            Log.i("saveInputImage", "skip")
        }
    }
}

internal fun MainActivity.showImage(file: File?, info: String) {
    imageRevision++
    cancelMemoryEstimate()
    memoryEstimateInput = null
    if (file == null) {
        imageDimensions = null
        sourceImageDimensions = null
        previewUnavailable = false
        showImagePreview = false
        imagePath = null
        log = info
    } else if (file.exists() && !file.isDirectory) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        imageDimensions = bounds.outWidth.takeIf { it > 0 }?.let { width ->
            bounds.outHeight.takeIf { it > 0 }?.let { height -> width to height }
        }
        previewUnavailable = bounds.outWidth <= 0 || bounds.outHeight <= 0
        showImagePreview = !previewUnavailable
        imagePath = file.absolutePath
        if (file.absolutePath == inputFile?.absolutePath) sourceImageDimensions = imageDimensions
        log = getImageResolution(file, info)
    } else if (file.isDirectory) {
        imageDimensions = null
        previewUnavailable = false
        showImagePreview = false
        val files = file.listFiles()
        if (files?.size ?: 0 < 1) {
            log = getString(R.string.image_not_exists)
        } else {
            log = getString(R.string.image_is_directory)
        }
    } else {
        imageDimensions = null
        previewUnavailable = false
        showImagePreview = false
        log = getString(R.string.image_not_exists)
    }
}

// 删除文件或者目录
internal fun deleteFile(f: File?) {
    if (f == null) return
    if (f.isDirectory) {
        val files = f.listFiles()
        if (files != null) {
            for (file in files) {
                deleteFile(file)
            }
        }
    }
    f.delete()
}

private fun getImageResolution(file: File, info: String): String {
    if (info.trim().contains("\n")) return info
    val options = BitmapFactory.Options()
    options.inJustDecodeBounds = true
    BitmapFactory.decodeFile(file.absolutePath, options)
    val width = options.outWidth
    val height = options.outHeight
    return if (width > 0 && height > 0) info + " " + width + "x" + height else info
}
