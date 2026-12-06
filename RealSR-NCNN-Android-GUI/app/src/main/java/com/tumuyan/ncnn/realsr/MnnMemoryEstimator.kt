package com.tumuyan.ncnn.realsr

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class MnnMemoryProfile(
    val backend: Int,
    val tile: Int,
    val modelBytes: Long,
    val modelMtimeSeconds: Long,
    val deviceFingerprint: String,
    val sessionMemoryMiB: Double,
    val backendPeakMemoryMiB: Double,
    val hostTensorBytes: Long,
    val tileOutputBytes: Long,
)

internal enum class MnnMemoryEstimateSource {
    BACKEND_PLAN,
    MEASURED_BACKEND_PEAK,
    MEASURED_SESSION,
    HEURISTIC,
}

internal data class MnnMemoryPlan(
    val backend: Int,
    val tile: Int,
    val sessionMemoryMiB: Double,
    val inputHostBytes: Long,
    val outputHostBytes: Long,
    val stagingBytes: Long,
    val outputWidth: Int,
    val outputHeight: Int,
    val outputChannels: Int,
    val color: Int,
)

internal data class MnnMemoryEstimate(
    val totalMb: Long,
    val tileOutputMb: Long,
    val source: MnnMemoryEstimateSource,
)

/** Pure parsing and allocation accounting for native plans and historical profiles. */
internal object MnnMemoryEstimator {
    private const val BYTES_PER_MB = 1_000_000L
    private const val BYTES_PER_MIB = 1_048_576.0
    private const val HEURISTIC_FACTOR = 12L

    fun parsePlan(line: String): MnnMemoryPlan? {
        val fields = line.trim().split(Regex("\\s+"))
        if (fields.size != 12 || fields[0] != "MNN_MEMORY_PLAN" || fields[1] != "v2") return null
        val backend = fields[2].toIntOrNull() ?: return null
        val tile = fields[3].toIntOrNull() ?: return null
        val memory = fields[4].toDoubleOrNull() ?: return null
        val input = fields[5].toLongOrNull() ?: return null
        val output = fields[6].toLongOrNull() ?: return null
        val staging = fields[7].toLongOrNull() ?: return null
        val outputWidth = fields[8].toIntOrNull() ?: return null
        val outputHeight = fields[9].toIntOrNull() ?: return null
        val outputChannels = fields[10].toIntOrNull() ?: return null
        val color = fields[11].toIntOrNull() ?: return null
        return MnnMemoryPlan(backend, tile, memory, input, output, staging,
            outputWidth, outputHeight, outputChannels, color).takeIf(::validPlan)
    }

    fun estimatePlan(
        width: Int, height: Int, scale: Int, modelBytes: Long, blendEnabled: Boolean,
        plan: MnnMemoryPlan, padding: Int = 12, reflectPadding: Boolean = true, prefetch: Boolean = false,
        hasAlpha: Boolean = false,
    ): MnnMemoryEstimate? {
        if (width <= 0 || height <= 0 || scale !in 1..16 || modelBytes <= 0 || padding < 0 ||
            !validPlan(plan)
        ) return null
        return try {
            val backendBytes = ceil(plan.sessionMemoryMiB * BYTES_PER_MIB)
            if (!backendBytes.isFinite() || backendBytes >= Long.MAX_VALUE.toDouble()) return null
            val inputPixels = product(width.toLong(), height.toLong())
            val input = product(inputPixels, 3L)
            val alpha = if (hasAlpha) inputPixels else 0L
            val reflected = if (reflectPadding && padding > 0)
                product(width + 2L * padding, height + 2L * padding, 3L) else 0L
            val pixels = product(width.toLong(), height.toLong(), scale.toLong(), scale.toLong())
            val output = product(pixels, 3L)
            val blend = if (blendEnabled) product(pixels, 16L) else 0L
            val host = sum(product(plan.inputHostBytes, if (prefetch) 2L else 1L), plan.outputHostBytes)

            val nativePixels = product(plan.outputWidth.toLong(), plan.outputHeight.toLong())
            val conversion = product(nativePixels, if (plan.outputChannels == 1) 4L else 15L)
            val targetEdge = product(plan.tile.toLong(), scale.toLong())
            val resampling = if (plan.outputWidth.toLong() != targetEdge || plan.outputHeight.toLong() != targetEdge)
                product(sum(nativePixels, product(targetEdge, targetEdge)), 3L) else 0L
            val outputTemporary = max(conversion, resampling)
            // Square shape snapping can require zero padding even with reflected image borders.
            val paddedTile = product(plan.tile.toLong(), plan.tile.toLong(), 3L)
            val tileTemporary = if (prefetch) sum(outputTemporary, paddedTile) else max(outputTemporary, paddedTile)

            // The loader can retain a BGRA or grayscale decode alongside its BGR conversion.
            // Native channel count is unknown for opaque input, so reserve the grayscale byte.
            val decodedOverlap = product(inputPixels, if (hasAlpha) 4L else 1L)
            val inferencePeak = sum(input, alpha, output, reflected, blend, tileTemporary, decodedOverlap)
            // Gray-to-color reconstruction runs after tile temporaries are released, while blend is retained.
            val chromaPeak = if (plan.color == 11 || plan.color == 12)
                sum(input, alpha, output, reflected, blend, decodedOverlap,
                    product(inputPixels, 3L), product(pixels, 6L)) else 0L
            val processingPeak = max(inferencePeak, chromaPeak)
            val imagePeak = if (hasAlpha) {
                // Loading splits BGRA before allocating the output. Saving releases blend/reflection first.
                val loadingPeak = max(product(inputPixels, 11L), sum(product(inputPixels, 8L), output))
                val savingPeak = sum(input, alpha, product(pixels, 11L))
                maxOf(loadingPeak, processingPeak, savingPeak)
            } else processingPeak
            val total = sum(modelBytes, backendBytes.toLong(), host, plan.stagingBytes, imagePeak)
            MnnMemoryEstimate(megabytes(total), megabytes(plan.outputHostBytes), MnnMemoryEstimateSource.BACKEND_PLAN)
        } catch (_: ArithmeticException) { null }
    }

    private fun validPlan(plan: MnnMemoryPlan): Boolean {
        if (plan.backend !in SUPPORTED_BACKENDS || plan.tile !in 64..8192 ||
            !plan.sessionMemoryMiB.isFinite() || plan.sessionMemoryMiB <= 0.0 ||
            plan.inputHostBytes <= 0L || plan.outputHostBytes <= 0L || plan.stagingBytes < 0L ||
            plan.outputWidth <= 0 || plan.outputHeight <= 0 ||
            (plan.outputChannels != 1 && plan.outputChannels < 3) || plan.color !in SUPPORTED_COLORS
        ) return false
        return try {
            plan.outputHostBytes == product(plan.outputWidth.toLong(), plan.outputHeight.toLong(),
                plan.outputChannels.toLong(), 4L)
        } catch (_: ArithmeticException) { false }
    }

    /** Native CPU selection is sticky, including an override before a later injected `-b`. */
    fun effectiveBackend(command: String): Int {
        var backend = 3
        for (option in Regex("(?:^|\\s)-([bg])\\s*(-?\\d+)").findAll(command)) {
            val value = option.groupValues[2].toIntOrNull() ?: continue
            if (option.groupValues[1] == "g") {
                if (value == -1) backend = 0
            } else if (backend != 0) {
                backend = value
            }
        }
        return backend
    }

    /** Match native target-scale lookup followed by its fixed fallback order. */
    fun modelCandidates(modelPath: String, targetScale: Int): List<String> =
        (listOf(if (modelPath.endsWith(".mnn")) modelPath else "$modelPath/x$targetScale.mnn") +
            listOf(4, 2, 1, 8).map { "$modelPath/x$it.mnn" }).distinct()

    fun reflectionEnabled(command: String): Boolean =
        Regex("(?:^|\\s)-([Rr])(?=\\s|$)").findAll(command).lastOrNull()
            ?.groupValues?.get(1) != "r"

    fun parseCompatibleProfile(
        text: String,
        expectedBackend: Int,
        expectedTile: Int,
        expectedModelBytes: Long,
        expectedModelMtimeSeconds: Long,
        expectedFingerprint: String,
    ): MnnMemoryProfile? {
        if (expectedBackend !in SUPPORTED_BACKENDS || expectedTile < 64 || expectedModelBytes <= 0L ||
            expectedModelMtimeSeconds < 0L || expectedFingerprint.isBlank() || expectedFingerprint == "unknown"
        ) return null

        val fields = text.trim().split(Regex("\\s+"))
        if (fields.size != 11 || fields[0] != "v3") return null

        val backend = fields[1].toIntOrNull() ?: return null
        val tile = fields[2].toIntOrNull() ?: return null
        val modelBytes = fields[3].toLongOrNull() ?: return null
        val mtimeSeconds = fields[4].toLongOrNull() ?: return null
        val fingerprint = fields[5]
        val sessionMemoryMiB = fields[6].toDoubleOrNull() ?: return null
        val backendPeakMemoryMiB = fields[7].toDoubleOrNull() ?: return null
        val observedTileEdge = fields[8].toIntOrNull() ?: return null
        val hostTensorBytes = fields[9].toLongOrNull() ?: return null
        val tileOutputBytes = fields[10].toLongOrNull() ?: return null

        if (backend !in SUPPORTED_BACKENDS || backend != expectedBackend || tile != expectedTile ||
            observedTileEdge != tile || modelBytes != expectedModelBytes ||
            mtimeSeconds != expectedModelMtimeSeconds || fingerprint != expectedFingerprint ||
            !sessionMemoryMiB.isFinite() || !backendPeakMemoryMiB.isFinite() ||
            sessionMemoryMiB < 0.0 || backendPeakMemoryMiB < 0.0 ||
            (sessionMemoryMiB == 0.0 && backendPeakMemoryMiB == 0.0) ||
            hostTensorBytes <= 0L || tileOutputBytes <= 0L || tileOutputBytes > hostTensorBytes
        ) return null

        return MnnMemoryProfile(
            backend, tile, modelBytes, mtimeSeconds, fingerprint, sessionMemoryMiB, backendPeakMemoryMiB,
            hostTensorBytes, tileOutputBytes,
        )
    }

    /** CLI `-t` accepts either an edge or, from 2048 onward, an input pixel budget. */
    fun normalizedTile(requested: Int): Int? = when {
        requested == 0 -> 256
        requested < 0 || requested in 1025..2047 -> null
        requested >= 2048 -> (sqrt(requested.toDouble()).roundToInt() / 64 * 64).coerceIn(64, 1024)
        else -> requested.coerceAtLeast(64)
    }

    /** Match native readTileCache: subtract the margin from maxSafe, then apply the cap. */
    fun resolveAutoTile(text: String, cap: Int, margin: Int): Int? {
        if (text.length > 64 * 1024) return null
        val header = Regex("^(v[45])\\s+(\\d+)\\s+(-?\\d+)\\s+(.+)$")
            .matchEntire(text.trim()) ?: return null
        val maxSafe = header.groupValues[2].toIntOrNull() ?: return null
        val adaptiveMargin = header.groupValues[3].toIntOrNull() ?: return null
        if (maxSafe !in 64..8192 || maxSafe % 64 != 0 || adaptiveMargin !in -1..16) return null

        val rungs = mutableListOf<Int>()
        for (entry in header.groupValues[4].split(Regex("[,\\s]+")).filter { it.isNotEmpty() }) {
            val parts = entry.split(':')
            if (parts.size !in 1..2) return null
            val rung = parts[0].toIntOrNull() ?: return null
            if (rung !in 64..maxSafe || rung % 64 != 0 ||
                (rungs.isNotEmpty() && rung <= rungs.last())
            ) return null
            if (parts.size == 2 && parts[1].toDoubleOrNull()?.isFinite() != true) return null
            rungs.add(rung)
        }
        if (rungs.lastOrNull() != maxSafe) return null
        val effectiveMargin = if (margin >= 0) margin else adaptiveMargin
        if (effectiveMargin < 0) return null
        val limit = maxSafe.toLong() - effectiveMargin.toLong() * 64L
        val best = rungs.lastOrNull { it <= limit } ?: return null
        return if (cap > 0 && best > cap) rungs.lastOrNull { it <= cap } else best
    }

    fun estimate(
        width: Int,
        height: Int,
        scale: Int,
        tile: Int,
        modelBytes: Long,
        blendEnabled: Boolean,
        profile: MnnMemoryProfile?,
        modelScale: Int = scale,
        padding: Int = 12,
        reflectPadding: Boolean = true,
        prefetch: Boolean = false,
    ): MnnMemoryEstimate? {
        if (width <= 0 || height <= 0 || scale <= 0 || modelScale <= 0 || tile <= 0 ||
            modelBytes < 0L || padding < 0
        ) return null

        try {
            val inputBytes = product(width.toLong(), height.toLong(), 3L)
            val reflectedInputBytes = if (reflectPadding && padding > 0) {
                product(width.toLong() + 2L * padding, height.toLong() + 2L * padding, 3L)
            } else 0L
            val outputPixels = product(width.toLong(), height.toLong(), scale.toLong(), scale.toLong())
            val outputBytes = product(outputPixels, 3L)
            val blendBytes = if (blendEnabled) product(outputPixels, 16L) else 0L
            val imageBytes = sum(inputBytes, reflectedInputBytes, outputBytes, blendBytes)

            if (profile != null) {
                if (profile.tile != tile || profile.modelBytes != modelBytes ||
                    !profile.sessionMemoryMiB.isFinite() || !profile.backendPeakMemoryMiB.isFinite() ||
                    profile.sessionMemoryMiB < 0.0 || profile.backendPeakMemoryMiB < 0.0 ||
                    profile.hostTensorBytes <= 0L || profile.tileOutputBytes <= 0L ||
                    profile.tileOutputBytes > profile.hostTensorBytes
                ) return null
                val measuredBytes = ceil(max(profile.sessionMemoryMiB, profile.backendPeakMemoryMiB) * BYTES_PER_MIB)
                if (!measuredBytes.isFinite() || measuredBytes <= 0.0 || measuredBytes >= Long.MAX_VALUE.toDouble())
                    return null
                // Native reserves two host input tensors in this figure so a synchronous
                // measurement is reusable with prefetch. TensorToCvMat also merges one float output.
                val totalBytes = sum(modelBytes, measuredBytes.toLong(), imageBytes,
                    profile.hostTensorBytes, profile.tileOutputBytes)
                val source = if (profile.backendPeakMemoryMiB > 0.0) {
                    MnnMemoryEstimateSource.MEASURED_BACKEND_PEAK
                } else {
                    MnnMemoryEstimateSource.MEASURED_SESSION
                }
                return MnnMemoryEstimate(megabytes(totalBytes), megabytes(profile.tileOutputBytes), source)
            }

            val tileInputBytes = product(tile.toLong(), tile.toLong(), 12L, if (prefetch) 2L else 1L)
            val tileOutputBytes = product(tile.toLong(), tile.toLong(), modelScale.toLong(), modelScale.toLong(), 12L)
            val totalBytes = sum(product(modelBytes, HEURISTIC_FACTOR), tileInputBytes,
                product(tileOutputBytes, HEURISTIC_FACTOR), imageBytes)
            return MnnMemoryEstimate(megabytes(totalBytes), megabytes(tileOutputBytes),
                MnnMemoryEstimateSource.HEURISTIC)
        } catch (_: ArithmeticException) {
            return null
        }
    }

    private fun product(vararg values: Long): Long = values.fold(1L) { result, value ->
        Math.multiplyExact(result, value)
    }

    private fun sum(vararg values: Long): Long = values.fold(0L) { result, value ->
        Math.addExact(result, value)
    }

    private fun megabytes(bytes: Long): Long =
        bytes / BYTES_PER_MB + if (bytes % BYTES_PER_MB == 0L) 0L else 1L

    private val SUPPORTED_BACKENDS = setOf(0, 3, 7)
    private val SUPPORTED_COLORS = setOf(1, 5, 6, 10, 11, 12)
}
