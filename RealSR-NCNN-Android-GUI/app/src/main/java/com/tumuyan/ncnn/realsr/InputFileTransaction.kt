package com.tumuyan.ncnn.realsr

import java.io.File
import java.io.IOException
import java.util.UUID

/** Stage beside the input so cancellation never truncates the image currently on screen. */
internal class InputFileTransaction(private val input: File) : AutoCloseable {
    private val token = UUID.randomUUID().toString()
    val stage = File(input.parentFile, ".import-$token")
    private val backup = File(input.parentFile, ".previous-$token")

    private var installed = false

    fun commit() {
        if (!stage.exists()) throw IOException("Missing staged input")
        if (input.exists() && !input.renameTo(backup)) throw IOException("Cannot preserve previous input")
        if (!stage.renameTo(input)) {
            if (backup.exists() && !backup.renameTo(input)) throw IOException("Cannot restore previous input")
            throw IOException("Cannot install imported input")
        }
        installed = true
    }

    override fun close() {
        stage.deleteRecursively()
        if (installed) backup.deleteRecursively()
    }
}

internal fun availableOutputFile(requested: File): File {
    var target = requested
    var suffix = 0
    while (target.exists()) {
        val extension = requested.extension.let { if (it.isEmpty()) "" else ".$it" }
        target = File(requested.parentFile, "${requested.nameWithoutExtension}_${++suffix}$extension")
    }
    return target
}
