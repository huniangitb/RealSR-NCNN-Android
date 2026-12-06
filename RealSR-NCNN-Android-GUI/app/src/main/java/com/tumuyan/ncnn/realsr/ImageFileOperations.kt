package com.tumuyan.ncnn.realsr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

internal data class ImportedImage(val animated: Boolean = false, val frameDelay: Int = 0)

internal suspend fun copyImageStream(input: InputStream, destination: File) {
    input.use { source ->
        destination.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = runInterruptible { source.read(buffer) }
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        }
    }
}

/** A direct child avoids leaving a shell's conversion process alive after cancellation. */
internal suspend fun runImageTool(directory: File, vararg arguments: String): String = coroutineScope {
    currentCoroutineContext().ensureActive()
    val executable = File(directory, "magick")
    if (!executable.canExecute() && !executable.setExecutable(true)) throw IOException("Cannot execute image converter")
    val child = ProcessBuilder(listOf(executable.absolutePath) + arguments)
        .directory(directory).redirectErrorStream(true).apply {
            environment()["LD_LIBRARY_PATH"] = directory.absolutePath
        }.start()
    val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { child.destroy() }
    }
    try {
        val output = StringBuilder()
        runInterruptible {
            child.inputStream.bufferedReader().use { reader ->
                reader.forEachLine { line ->
                    // Only identify output and a bounded diagnostic tail are needed here.
                    output.append(line).append('\n')
                    if (output.length > 8192) output.delete(0, output.length - 8192)
                }
            }
        }
        if (runInterruptible { child.waitFor() } != 0) throw IOException(output.toString().takeLast(1000))
        output.toString()
    } finally {
        cancellation.cancel()
        withContext(NonCancellable + Dispatchers.IO) {
            child.destroy()
            child.waitFor()
        }
    }
}

internal suspend fun importImage(
    input: InputStream,
    destination: File,
    directory: File,
    preprocess: Boolean,
    splitAnimation: Boolean,
): ImportedImage {
    val raw = File(destination.parentFile, destination.name + ".source")
    try {
        copyImageStream(input, raw)
        if (raw.length() == 0L) throw IOException("Empty image")
        val header = ByteArray(4112)
        raw.inputStream().use { it.read(header) }
        val match = PreprocessToPng.match(header)
        val heif = match >= 0 && (PreprocessToPng.isHeif(match) || PreprocessToPng.isAVIF(match))
        if (heif) {
            if (Build.VERSION.SDK_INT < 28) throw IOException("HEIF requires Android 9 or later")
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(raw)) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > 4096) {
                    val ratio = 4096.0 / longest
                    decoder.setTargetSize(
                        (info.size.width * ratio).toInt().coerceAtLeast(1),
                        (info.size.height * ratio).toInt().coerceAtLeast(1),
                    )
                }
            }
            try {
                currentCoroutineContext().ensureActive()
                destination.outputStream().use {
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("PNG conversion failed")
                }
            } finally { bitmap.recycle() }
        } else if (preprocess && match >= 0) {
            if (splitAnimation && PreprocessToPng.isGIF(match)) {
                val delays = runImageTool(directory, "identify", "-format", "%T ", raw.absolutePath)
                    .trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
                if (delays.size > 1) {
                    if (!destination.mkdir()) throw IOException("Cannot create frame directory")
                    runImageTool(directory, raw.absolutePath, "-coalesce", "-delay", "0", File(destination, "%04d.png").absolutePath)
                    if (destination.listFiles().isNullOrEmpty()) throw IOException("No GIF frames")
                    return ImportedImage(true, (delays.sumOf { it.toLong() } / delays.size).toInt().coerceAtLeast(1))
                }
            }
            runImageTool(directory, raw.absolutePath + "[0]", destination.absolutePath + ".png")
            if (!File(destination.path + ".png").renameTo(destination)) throw IOException("Cannot install converted image")
        } else {
            if (!raw.renameTo(destination)) throw IOException("Cannot stage image")
        }
        // BitmapFactory is a blocking native decode.  Keep it interruptible so cancelling a
        // large multi-image import does not leave the lifecycle job waiting for every queued
        // item before its transaction cleanup can run.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runInterruptible { BitmapFactory.decodeFile(destination.absolutePath, bounds) }
        currentCoroutineContext().ensureActive()
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            // BitmapFactory is only the optional preview decoder.  When preprocessing is
            // disabled, the native CLI may still support formats such as TIFF that Android
            // cannot decode; keep the staged input and let processing report any real format
            // error instead of rejecting it during import.
            if (preprocess) throw IOException("Unsupported image")
        }
        return ImportedImage()
    } finally {
        raw.delete()
        File(destination.path + ".png").delete()
    }
}
