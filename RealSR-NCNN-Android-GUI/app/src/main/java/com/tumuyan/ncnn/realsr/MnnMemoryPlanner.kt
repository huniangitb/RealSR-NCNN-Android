package com.tumuyan.ncnn.realsr

import java.io.File
import java.io.IOException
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
import kotlinx.coroutines.withTimeoutOrNull

/** nsrun replaces itself with the CLI, so destroying this process also stops backend allocation. */
internal class MnnMemoryPlanner(private val timeoutMillis: Long = 60_000L) {
    private val lock = Any()
    private var generation = 0L
    private val processes = mutableSetOf<Process>()
    private val plans = object : LinkedHashMap<String, MnnMemoryPlan>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MnnMemoryPlan>?) = size > 8
    }

    private fun stopProcesses(): List<Process> = synchronized(lock) {
        generation++
        processes.toList().onEach { it.destroy() }
    }

    fun cancel() { stopProcesses() }

    suspend fun cancelAndAwait() {
        withContext(Dispatchers.IO) { runInterruptible { cancelAndAwaitBlocking() } }
    }

    fun cancelAndAwaitBlocking() {
        val stopping = stopProcesses()
        stopping.forEach { it.waitFor() }
    }

    suspend fun prepare(directory: File, model: File, backend: Int, tile: Int, color: Int): MnnMemoryPlan? {
        currentCoroutineContext().ensureActive()
        val modelPath = model.canonicalPath
        val modelBytes = model.length()
        val modelModified = model.lastModified()
        val key = listOf(modelPath, modelBytes, modelModified, backend, tile, color).joinToString("|")
        val token = synchronized(lock) {
            plans[key]?.let { return it }
            generation
        }
        return withTimeoutOrNull(timeoutMillis) { withContext(Dispatchers.IO) {
            coroutineScope {
                val requestContext = currentCoroutineContext()
                val child = synchronized(lock) {
                    requestContext.ensureActive()
                    if (generation != token) return@coroutineScope null
                    for (name in listOf("nsrun", "mnnsr-ncnn")) File(directory, name).setExecutable(true)
                    ProcessBuilder(
                        "./nsrun", "-l", ".", "./mnnsr-ncnn", "-q", "-m", model.absolutePath,
                        "-b", backend.toString(), "-t", tile.toString(), "-c", color.toString(),
                    ).directory(directory).apply {
                        environment()["LD_LIBRARY_PATH"] = directory.absolutePath
                    }.start().also { processes.add(it) }
                }
                val cancellation = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { child.destroy() }
                }
                // Drain driver diagnostics while keeping the machine report on its own stream.
                val diagnostics = launch {
                    try {
                        runInterruptible { child.errorStream.bufferedReader().use { it.forEachLine { } } }
                    } catch (_: IOException) {
                        // Destroying a canceled child can close its diagnostics pipe during a read.
                    }
                }
                try {
                    var report: MnnMemoryPlan? = null
                    runInterruptible {
                        child.inputStream.bufferedReader().use { reader ->
                            reader.forEachLine { line -> MnnMemoryEstimator.parsePlan(line)?.let { report = it } }
                        }
                    }
                    val exit = runInterruptible { child.waitFor() }
                    diagnostics.join()
                    synchronized(lock) {
                        if (exit == 0 && generation == token && report != null &&
                            model.length() == modelBytes && model.lastModified() == modelModified) {
                            plans[key] = report
                            report
                        } else null
                    }
                } finally {
                    cancellation.cancel()
                    diagnostics.cancel()
                    withContext(NonCancellable + Dispatchers.IO) {
                        child.destroy()
                        child.waitFor()
                        synchronized(lock) { processes.remove(child) }
                    }
                }
            }
        } }
    }
}
