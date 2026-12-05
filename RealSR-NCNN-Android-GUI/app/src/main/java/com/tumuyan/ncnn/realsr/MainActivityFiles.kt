package com.tumuyan.ncnn.realsr

import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.icu.text.SimpleDateFormat
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.core.content.FileProvider
import top.yukonga.miuix.kmp.icon.extended.Share
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.ArrayList
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

internal fun MainActivity.openImagePicker() {
    // 主页选图统一走多选: 选 1 张按单图处理, 多张则整批导出到相册(替代原"目录批处理"页)。
    // 用 ACTION_GET_CONTENT + EXTRA_ALLOW_MULTIPLE: 只选 1 张时系统只回 data(无 clipData),
    // 结果处理里两种形态都接(见 onActivityResult)。
    val intent = Intent(Intent.ACTION_GET_CONTENT)
    intent.type = "image/*"
    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    startActivityForResult(intent, MainActivity.SELECT_MULTI_IMAGE)
}

internal fun MainActivity.runSelectedCommand() {
    // 未选图时不启动处理(主页"运行"按钮已置灰, 这里兜住其它调用路径)
    if (!hasInput) {
        showSnackbar(getString(R.string.select_image_first))
        return
    }
    stopCommand()
    log = ""
    val cmds = command
    val cmdHead: String = if (cmds != null && selectCommand < cmds.size) {
        cmds[selectCommand]
    } else {
        displayLabels.getOrNull(selectCommand) ?: return
    }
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

internal fun MainActivity.saveOutput() {
    val f = if (inputIsGifAnimation) outputGif else outputFile
    if (f == null || !f.exists()) {
        showSnackbar(getString(R.string.output_not_exits))
        return
    } else if (f.isDirectory) {
        val files = f.listFiles()
        if (files == null || files.size == 0) {
            showSnackbar(getString(R.string.output_not_exits))
        } else {
            showSnackbar(getString(R.string.output_is_dir))
        }
        return
    }
    runCommand(saveOutputCmd())
    if (format == 3 && !convertOutputToHeic(outputSavePath)) {
        // 转码未成功(图太大/设备不支持 HEIF/编码失败): 已保留同名 .png,
        // 把 outputSavePath 指回真实文件, 让"保存成功"提示/媒体扫描/分享都对准它。
        outputSavePath = outputSavePath.removeSuffix(".heic") + ".png"
    }
    checkSaveOutput()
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
    val intent = intent
    val action = intent.action
    if (Intent.ACTION_SEND == action) {
        deleteFile(inputFile)
        val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        inputFileName = baseNameOf(UriUntils.getFileName(uri, this))
        Log.i("input file name", inputFileName)
        whiteFileFromUri(uri, "")
    } else if (Intent.ACTION_SEND_MULTIPLE == action) {
        handleSelectedImages(intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
    }
}

/**
 * 打开所选图片的输入流, 按"直接读 uri → 用同一 MediaStore id 重开 → DATA 路径兜底"逐级降级。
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
    try {
        contentResolver.openInputStream(uri)?.let { return it }
        Log.w("openImageStream", "openInputStream returned null for $uri")
    } catch (e: Exception) {
        Log.w("openImageStream", "direct open failed: ${e.message}")
    }
    // 兜底 1: 路径末段就是 MediaStore 行 id(provider 自造 uri 的通用形态)
    uri.lastPathSegment?.toLongOrNull()?.let { id ->
        val mediaUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        try {
            contentResolver.openInputStream(mediaUri)?.let {
                Log.w("openImageStream", "recovered via MediaStore id $id")
                return it
            }
        } catch (e: Exception) {
            Log.w("openImageStream", "MediaStore id $id failed: ${e.message}")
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

private fun MainActivity.whiteFileFromUri(uri: Uri?, path: String): Boolean {
    if (uri != null) {
        try {
            val inputStream = openImageStream(uri)
            if (inputStream != null) {
                saveInputImage(inputStream, path)
                return true
            }
            // 读不到就明确告诉用户: 静默返回会让"选图"看起来毫无反应
            showSnackbar(getString(R.string.cannot_read_image))
        } catch (e: IOException) {
            Log.w("whiteFileFromUri", "save failed: ${e.message}")
            showSnackbar(getString(R.string.cannot_read_image))
        }
    }
    // 导入失败但 input.png 已被 deleteFile 删掉: 必须刷新"已选图"状态, 否则 hasInput 停在 true,
    // 运行按钮仍可点、预览还是上一张图, 一点运行就必然失败。
    refreshHasInput()
    return false
}

// 处理选中的多个文件
internal fun MainActivity.handleSelectedImages(uris: ArrayList<Uri>?) {
    if (uris == null || uris.isEmpty()) return
    invalidateRestorableTaskResult()
    deleteFile(inputFile)
    if (uris.size == 1) {
        val url = uris[0]
        inputFileName = baseNameOf(UriUntils.getFileName(url, this))
        Log.i("input file name", inputFileName)
        // 与分享入口共用同一套"读不到就逐级兜底, 全失败给提示"的逻辑
        whiteFileFromUri(url, "")
        return
    }

    inputFile?.mkdirs()
    outputFile?.delete()

    val f = SimpleDateFormat("MMdd_HHmmss")
    val time = f.format(Date())
    // 附加算法名称的档位(4/5)用当前所选命令的算法名; 取不到时不加后缀(避免出现尾部 "-")
    val algoSuffix = CommandParams.algorithmNameOf(
        command?.getOrNull(selectCommand) ?: "",
        displayLabels.getOrNull(selectCommand) ?: "",
    ).let { if (it.isEmpty()) "" else "-$it" }
    for (i in uris.indices) {
        val uri = uris[i]
        inputFileName = baseNameOf(UriUntils.getFileName(uri, this))
        when (name2) {
            0 -> inputFileName = String.format("%s_%s", inputFileName, time)
            1 -> inputFileName = String.format("%s_%d", inputFileName, i)
            2 -> inputFileName = String.format("%s_%d", time, i)
            3 -> inputFileName = time + "_" + inputFileName
            4 -> inputFileName += algoSuffix
            5 -> inputFileName += algoSuffix + "-" + time
        }
        var inputFilePath = String.format("%s/input.png/%s.png", dir, inputFileName)
        var j = 0
        while (File(inputFilePath).exists()) {
            j++
            inputFilePath = dir + "/input.png/" + inputFileName + "_" + j + ".png"
        }
        whiteFileFromUri(uri, inputFilePath)
    }
    val inputFileSize = inputFile?.listFiles()?.size ?: 0
    // 逐张写入后统一刷新: 全部写入失败时也不会残留上一次的"已选图"状态
    refreshHasInput()
    log = String.format(getString(R.string.input_file_size), inputFileSize)
}


/**
 * 取可分享的 content:// uri。
 * 目标不在 file_paths 声明的 root 内(自定义保存目录/SD 卡)时 FileProvider 会抛
 * IllegalArgumentException 导致分享直接崩溃; 这里兜底复制到 cache/realsr/share/ 再取 uri,
 * 仍失败返回 null, 由调用方提示"文件不存在", 不再崩溃。
 */
private fun MainActivity.uriForShare(file: File): Uri? {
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
        file.inputStream().use { input ->
            dst.outputStream().use { output -> input.copyTo(output) }
        }
        FileProvider.getUriForFile(this, authority, dst)
    } catch (e: Exception) {
        Log.e("shareImage()", "fallback share copy failed", e)
        null
    }
}

internal fun MainActivity.shareImage(path: String) {
    val shareIntent = Intent()
    var contentUri: Uri? = null
    var file: File? = null
    if (outputSavePath.isNotEmpty()) {
        file = File(outputSavePath)
        if (file.exists()) {
            contentUri = uriForShare(file)
        }
    }

    if (contentUri == null) {
        file = File(dir, path)
        if (file.exists()) {
            contentUri = uriForShare(file)
        }
    }

    if (contentUri != null) {
        val suffix = file?.name?.replaceFirst(".+\\.([^.]+)$".toRegex(), "$1")
            ?.lowercase(Locale.ROOT)
        shareIntent.type = when (suffix) {
            "png" -> "image/png"
            "jpg" -> "image/jpg"
            "webp" -> "image/webp"
            "heif" -> "image/heif"
            "gif" -> "image/gif"
            else -> "image/*"
        }
        shareIntent.action = Intent.ACTION_SEND
        shareIntent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        shareIntent.putExtra(Intent.EXTRA_STREAM, contentUri)
        Log.i("shareImage()", "uri = $contentUri")
        startActivity(Intent.createChooser(shareIntent, "Share"))
    } else {
        showSnackbar(getString(R.string.output_not_exits))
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
    val f = SimpleDateFormat("MMdd_HHmmss")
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
        // 其他格式需要使用image magic进行转换，会额外消耗时间。但是为了方便，没有写到新线程上。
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

// 在主进程执行命令但是不刷新UI，也不被打断
private fun MainActivity.getGifFrameDelay(path: String): Int {
    val con = StringBuilder()
    var result: String?
    try {
        val processBuilder = ProcessBuilder("sh")
        processBuilder.redirectErrorStream(true)
        val process = processBuilder.start()
        val os = process.outputStream
        // dir 来自应用缓存目录，参数来源可信；path 为用户文件需转义
        val cmd = "cd $dir; export LD_LIBRARY_PATH=$dir" +
            "; ./magick identify -format \"%T \" " + ShellUtils.escapeShellArgument(path) + " "
        os.write((cmd + "\n").toByteArray())
        os.write("exit\n".toByteArray())
        os.flush()
        os.close()
        val br = BufferedReader(InputStreamReader(process.inputStream))
        while (br.readLine().also { result = it } != null) {
            con.append(result).append('\n')
        }
        process.waitFor()
    } catch (e: Exception) {
        e.printStackTrace()
        Log.d("get_gif_frame_delay()", "crash; result=$con")
        return -1
    }

    val data = con.toString().trim().split("\\s+".toRegex())
    if (data.size < 2) return 0

    var avg = data[1].toInt()
    var dif = 0
    for (s in data) {
        dif += (s.toInt() - avg)
    }
    avg = avg + dif / data.size
    Log.d("get_gif_frame_delay()", "finish; result=$con")
    return avg
}

// ==================== 图片处理 ====================

/**
 * 保存文件
 *
 * @param in   输出的文件流
 * @param path 输出的文件路径，路径为空时保存为input.png
 * @return 是否保存成功
 */
internal fun MainActivity.saveInputImage(inputStream: InputStream, path: String): Boolean {
    Log.i("saveInputImage", "start ")
    invalidateRestorableTaskResult()
    inputIsGifAnimation = false
    var inputOneImage = false
    var p = path
    if (p.isEmpty()) {
        inputOneImage = true
        p = dir + "/input.png"
    }
    var file = File(p)
    if (file.exists()) {
        file.delete()
    }
    try {
        val buffer = ByteArray(4112)
        var read: Int
        var match = -1
        read = inputStream.read(buffer)
        if (read != -1) {
            if (prePng) {
                match = PreprocessToPng.match(buffer)
                if (match >= 0) {
                    file = File(dir + "/tmp")
                    if (file.exists()) {
                        file.delete()
                    }
                }
            } else {
                // prePng 关闭时: 仅 HEIF/AVIF 需转码(OpenCV 不支持), 其他格式直接复制
                match = PreprocessToPng.match(buffer)
                if (match >= 0 && (PreprocessToPng.isHeif(match) || PreprocessToPng.isAVIF(match))) {
                    file = File(dir + "/tmp")
                    if (file.exists()) {
                        file.delete()
                    }
                } else {
                    match = -1   // 非 HEIF/AVIF: 直接复制, 不进入预处理分支
                }
            }
        }

        file.createNewFile()
        val outStream = FileOutputStream(file)
        // 0 字节输入流: read 仍是 -1, write(buffer, 0, -1) 抛 IndexOutOfBoundsException
        // (不是 IOException, 旧代码只 catch 了 IOException → 选图直接崩)
        if (read > 0) outStream.write(buffer, 0, read)
        while (inputStream.read(buffer).also { read = it } != -1) {
            outStream.write(buffer, 0, read)
        }
        outStream.flush()
        outStream.close()

        if (match >= 0) {
            if (PreprocessToPng.isHeif(match) || PreprocessToPng.isAVIF(match)) {
                // HEIF/AVIF 转码: ImageDecoder(API 28+, 原生支持 HEIF)解码 → PNG。
                // 超大图(如 48MP heic)直接解码会 OOM(OutOfMemoryError 非 Exception, 不被捕获),
                // 故先读尺寸按 >4096 降采样; 失败原因输出到 UI 信息框便于诊断。
                var decodeError = ""
                var bitmap: Bitmap? = null
                try {
                    if (Build.VERSION.SDK_INT >= 28) {
                        val src = ImageDecoder.createSource(File(dir + "/tmp"))
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(dir + "/tmp", bounds)
                        var sample = 1
                        while ((bounds.outWidth > 0 && bounds.outWidth / sample > 4096) ||
                            (bounds.outHeight > 0 && bounds.outHeight / sample > 4096)
                        ) sample *= 2
                        bitmap = ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                            if (sample > 1) decoder.setTargetSampleSize(sample)
                        }
                    } else {
                        bitmap = BitmapFactory.decodeFile(dir + "/tmp")
                    }
                } catch (e: OutOfMemoryError) {
                    decodeError = "OutOfMemory(图片过大)"
                } catch (e: Exception) {
                    decodeError = e.message ?: e.javaClass.simpleName
                }
                if (bitmap != null) {
                    try {
                        val out = FileOutputStream(p)
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        out.flush()
                        out.close()
                    } catch (e: IOException) {
                        decodeError = e.message ?: "compress failed"
                    }
                    bitmap.recycle()
                } else {
                    decodeError = if (decodeError.isEmpty()) "decode null" else decodeError
                }
                if (decodeError.isNotEmpty()) {
                    val msg = "HEIF 转码失败: $decodeError (tmp=$dir/tmp)"
                    Log.e("saveInputImage", msg)
                    log = msg   // 信息卡常驻显示(snackbar 短暂易被忽略)
                    showSnackbar(msg)
                }
            } else if (preFrame && inputOneImage && PreprocessToPng.isGIF(match)) {
                // 如果输入一个文件，且文件为多帧gif，则预处理为多个图片
                inputGifDelay = getGifFrameDelay(dir + "/tmp")
                inputIsGifAnimation = inputGifDelay > 0
                Log.i("inputGifDelay", "$inputGifDelay, $inputIsGifAnimation")
                if (inputIsGifAnimation) {
                    deleteFile(inputFile)
                    inputFile?.mkdirs()
                    runCommand("./magick tmp -coalesce -delay 0 input.png/%04d.png")
                } else {
                    runCommand("./magick tmp " + ShellUtils.escapeShellArgument(p))
                }
            } else {
                runCommand("./magick tmp " + ShellUtils.escapeShellArgument(p))
            }
        }
    } catch (e: IOException) {
        e.printStackTrace()
        return false
    }
    try {
        inputStream.close()
    } catch (e: Exception) {
        e.printStackTrace()
    }
    updateImage(dir + "/input.png", getString(R.string.lr), false, true)
    // 导入成功(含 GIF 拆帧为 input.png/ 目录): 刷新"已选图"状态, 主页"运行"按钮随之可用
    refreshHasInput()
    return true
}

/** 选中图片后立即估算预计内存消耗(仅 MNN 显示: 模型文件 + 输入 + 输出 + 混合缓冲 + 推理峰值) */
private fun MainActivity.estimateMemorySuffix(file: File): String {
    try {
        // 仅 mnnsr 命令显示内存估算, 其他程序(realcugan / resize / Anime4k 等)不显示
        val cur = command?.getOrNull(selectCommand) ?: return ""
        if (!cur.trim().startsWith("./mnnsr-ncnn")) return ""
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return ""
        val s = Regex("\\s-s\\s+(\\d+)").find(cur)?.groupValues?.get(1)?.toIntOrNull() ?: 4
        // -m 支持含空格路径(惰性匹配到下一个 flag 或串尾)
        val m = Regex("\\s-m\\s+(.+?)(?=\\s+-[a-zA-Z]|$)").find(cur)?.groupValues?.get(1)?.trim()
        var modelFile: File? = null
        var modelBytes = 0L
        if (m != null) {
            val f = if (m.startsWith("/")) File(m) else File(dir, m)
            if (f.exists()) {
                modelFile = f
                modelBytes = f.length()
            } else {
                // 内置模型尚未解压到 dir: 读 assets 长度
                try {
                    assets.openFd("realsr/$m").use { modelBytes = it.length }
                } catch (_: Exception) {
                }
            }
        }
        // 自动择优模式滑杆已隐藏: 用 <model>.tile<tag> 探测缓存值估算, 无缓存才用回落值
        val auto = (mnnAutoTile == 1)
        var tile = maxTileSize.coerceIn(128, 512)
        var tileSrc = "回落值"
        if (auto && modelFile != null) {
            val tag = when (mnnBackend) {
                3 -> ".cl"
                7 -> ".vk"
                else -> ""
            }
            try {
                val txt = File(modelFile.absolutePath + ".tile" + tag).readText().trim()
                // v5 "v5 <maxSafe> <margin> <rung:ms,...>" / v4 "v4 <maxSafe> <margin> <rung,...>"
                // / v3 "v3 <tile> <rung,...>" / v2 "v2 <tile>" / v1 裸数字, 依次兼容。
                // 注: 引擎现在会按每档实测单块耗时动态选形状(可能小于 maxSafe), 这里仍用 maxSafe
                // 作内存估算 —— 偏保守(上界), 不会低估。
                val cached = Regex("^v[2-5]\\s+(\\d+)").find(txt)?.groupValues?.get(1)?.toIntOrNull()
                    ?: txt.toIntOrNull()
                if (cached != null && cached in 64..8192) {
                    tile = cached
                    tileSrc = "探测值"
                }
            } catch (_: Exception) {
            }
        }
        val inBytes = w.toLong() * h * 3
        val outBytes = w.toLong() * s * h * s * 3
        val blendBytes = w.toLong() * s * h * s * 16
        // 与 JNI 处理时预算公式一致(模型+输入+输出+混合+推理), 再乘后端运行内存放大系数:
        // 实测 480x480/模型33MB 时基础估算 116MB vs 实际峰值 1474MB(约 ×12.7)。
        // 放大主要来自 MNN GPU 后端(OpenCL/Vulkan): 权重多份拷贝、GPU Featuremaps 缓冲、
        // CPU↔GPU 数据拷贝等(阿里云实践/MNN issue #2870: GPU 后端 CPU 内存反而更高)。
        val tileBytes = tile.toLong() * tile * s * s * 3 * 4
        val totalMB = (modelBytes + inBytes + outBytes + blendBytes + tileBytes) * 12L / 1_000_000L
        // 单块输出缓冲(fp32, GPU 侧): 越大越易触单次分配上限(-38/-52 根因), 仅作风险提示
        val tileOutMB = tile.toLong() * tile * s * s * 3 * 4 / 1_000_000L
        val tileNote = if (auto) "自动择优($tileSrc$tile)" else "切块$tile"
        return ", 预计内存约 $totalMB MB (x$s, $tileNote, 单块输出约 $tileOutMB MB, 模型 ${modelBytes / 1_000_000L}MB)"
    } catch (e: Exception) {
        return ""
    }
}

internal fun MainActivity.updateImage(path: String, text: String, keepScreen: Boolean, withEstimate: Boolean = false) {
    Log.i("saveInputImage", "runOnUiThread")
    val file = File(path)
    runOnUiThread {
        if (file.exists()) {
            if (file.isDirectory) {
                if ((file.listFiles()?.size ?: 0) > 0) {
                    showImagePreview = true
                    imagePath = file.listFiles()!![0].path
                    Log.i("saveInputImage", "finish, directory")
                } else {
                    showImagePreview = false
                    Log.i("saveInputImage", "finish, empty directory")
                }
                log = text
            } else {
                showImagePreview = true
                imagePath = path
                // 仅在选中输入图片时估算内存; 处理完成后显示输出图不估算(避免对输出图重复放大)
                log = getImageResolution(file, text) + if (withEstimate) estimateMemorySuffix(file) else ""
                Log.i("saveInputImage", "finish, file")
            }
        } else {
            Log.i("saveInputImage", "skip")
        }
    }
}

internal fun MainActivity.showImage(file: File?, info: String) {
    if (file == null) {
        showImagePreview = false
        log = info
    } else if (file.exists() && !file.isDirectory) {
        showImagePreview = true
        imagePath = file.absolutePath
        log = getImageResolution(file, info)
    } else if (file.isDirectory) {
        showImagePreview = false
        val files = file.listFiles()
        if (files?.size ?: 0 < 1) {
            log = getString(R.string.image_not_exists)
        } else {
            log = getString(R.string.image_is_directory)
        }
    } else {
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
