package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MnnMemoryEstimatorTest {
    private val planLine = "MNN_MEMORY_PLAN v2 3 256 150.0 786432 12582912 12582912 1024 1024 3 1"

    @Test
    fun planNeedsNoHistoricalProfileAndUsesActualNativeOutput() {
        val plan = MnnMemoryEstimator.parsePlan(planLine)!!
        val result = MnnMemoryEstimator.estimatePlan(1000, 1000, 2, 1_000_000L, true, plan)!!
        // 150 MiB backend + retained storage + 15-byte native-output conversion peak.
        assertEquals(284L, result.totalMb)
        assertEquals(13L, result.tileOutputMb)
        assertEquals(MnnMemoryEstimateSource.BACKEND_PLAN, result.source)
    }

    @Test
    fun rejectsInvalidNativePlanReports() {
        for (line in listOf("", planLine.replace("v2", "v1"), "$planLine extra",
            planLine.substringBeforeLast(' '), planLine.replace("150.0", "NaN"),
            planLine.replace("150.0", "Infinity"), planLine.replace("150.0", "0"),
            planLine.replace("150.0", "-1"), planLine.replace("v2 3", "v2 4"),
            planLine.replace("256", "0"), planLine.replace("786432", "-1"),
            planLine.replace("12582912", "9223372036854775808"))) {
            assertNull(line, MnnMemoryEstimator.parsePlan(line))
        }
    }

    @Test
    fun planAccountsForBlendReflectionAndPrefetchSeparately() {
        val plan = MnnMemoryEstimator.parsePlan(planLine)!!
        fun total(blend: Boolean = true, reflect: Boolean = true, prefetch: Boolean = false) =
            MnnMemoryEstimator.estimatePlan(1000, 1000, 2, 1_000_000L, blend, plan,
                reflectPadding = reflect, prefetch = prefetch)!!.totalMb
        assertEquals(284L, total())
        assertEquals(220L, total(blend = false))
        assertEquals(280L, total(reflect = false))
        assertEquals(285L, total(prefetch = true))
    }

    @Test
    fun planRejectsOverflowAndCanReportCpuFallback() {
        val plan = MnnMemoryEstimator.parsePlan(planLine.replace("v2 3", "v2 0"))!!
        assertEquals(0, plan.backend)
        assertNull(MnnMemoryEstimator.estimatePlan(Int.MAX_VALUE, Int.MAX_VALUE, 16, 1L, true, plan))
        assertNull(MnnMemoryEstimator.estimatePlan(1000, 1000, 2, Long.MAX_VALUE, true, plan))
        assertNull(MnnMemoryEstimator.estimatePlan(1000, 1000, 2, 1L, true,
            plan.copy(inputHostBytes = Long.MAX_VALUE), prefetch = true))
        assertNull(MnnMemoryEstimator.estimatePlan(1000, 1000, 2, 1L, true,
            plan.copy(sessionMemoryMiB = Double.MAX_VALUE)))
    }

    @Test
    fun nativePlanRequiresConsistentPositiveOutputShape() {
        fun field(index: Int, value: String) = planLine.split(' ').toMutableList().apply {
            this[index] = value
        }.joinToString(" ")
        for (line in listOf(field(8, "0"), field(9, "-1"), field(10, "0"), field(10, "2"),
            field(6, "12582911"), field(8, "2147483648"),
            "MNN_MEMORY_PLAN v2 3 256 150.0 1 1 0 2147483647 2147483647 2147483647 1")) {
            assertNull(line, MnnMemoryEstimator.parsePlan(line))
        }
        val rectangular = MnnMemoryEstimator.parsePlan(
            "MNN_MEMORY_PLAN v2 3 256 150.0 786432 6291456 6291456 512 1024 3 1")!!
        assertEquals(512, rectangular.outputWidth)
        assertEquals(1024, rectangular.outputHeight)
        val fourChannels = MnnMemoryEstimator.parsePlan(
            "MNN_MEMORY_PLAN v2 3 256 150.0 786432 16777216 16777216 1024 1024 4 1")!!
        assertEquals(4, fourChannels.outputChannels)
        assertNull(MnnMemoryEstimator.estimatePlan(1000, 1000, 2, 1L, true,
            rectangular.copy(outputHeight = 512)))
    }

    @Test
    fun rgbConversionRetainsFloatSourceAndByteDestination() {
        val plan = MnnMemoryEstimator.parsePlan(planLine)!!
        val estimate = MnnMemoryEstimator.estimatePlan(1000, 1000, 4, 1_000_000L, false,
            plan, padding = 0, reflectPadding = false)!!
        // 184,238,656 retained + 4,000,000 input/decode + 48,000,000 output + 15,728,640 conversion.
        assertEquals(252L, estimate.totalMb)
    }

    @Test
    fun opaqueInputReservesGrayDecodeUntilLoaderReleasesIt() {
        val plan = MnnMemoryEstimator.parsePlan(
            "MNN_MEMORY_PLAN v2 3 256 150.0 786432 786432 786432 256 256 3 1")!!
        val estimate = MnnMemoryEstimator.estimatePlan(4000, 4000, 1, 1_000_000L, false,
            plan, padding = 0, reflectPadding = false, hasAlpha = false)!!
        // Gray decode, BGR input/output and tile conversion can coexist after loader handoff.
        assertEquals(274L, estimate.totalMb)
    }

    @Test
    fun targetUpscaleUsesBothSourceAndTargetByteTiles() {
        val plan = MnnMemoryEstimator.parsePlan(
            "MNN_MEMORY_PLAN v2 3 256 150.0 786432 786432 786432 256 256 3 1")!!
        val estimate = MnnMemoryEstimator.estimatePlan(1000, 1000, 16, 1_000_000L, false,
            plan, padding = 0, reflectPadding = false)!!
        // Resampling needs 50,528,256 bytes while the native float merge needs only 983,040.
        assertEquals(984L, estimate.totalMb)
        assertEquals(1L, estimate.tileOutputMb)
    }

    @Test
    fun grayOutputConversionUsesActualChannelCount() {
        val plan = MnnMemoryEstimator.parsePlan(
            "MNN_MEMORY_PLAN v2 3 256 150.0 262144 4194304 4194304 1024 1024 1 10")!!
        val estimate = MnnMemoryEstimator.estimatePlan(1000, 1000, 4, 1_000_000L, false,
            plan, padding = 0, reflectPadding = false)!!
        // Gray8 and BGR8 coexist; the persistent float host tensor is counted separately.
        assertEquals(224L, estimate.totalMb)
        assertEquals(5L, estimate.tileOutputMb)
    }

    @Test
    fun nativePlanRequiresResolvedSupportedColor() {
        val prefix = planLine.substringBeforeLast(' ')
        for (color in listOf("0", "2", "3", "9", "13", "-1", "2147483648", "RGB")) {
            assertNull(color, MnnMemoryEstimator.parsePlan("$prefix $color"))
        }
        for (color in listOf(1, 5, 6, 10, 11, 12)) {
            assertEquals(color, MnnMemoryEstimator.parsePlan("$prefix $color")!!.color)
        }
        val plan = MnnMemoryEstimator.parsePlan(planLine)!!
        assertNull(MnnMemoryEstimator.estimatePlan(1000, 1000, 4, 1L, false, plan.copy(color = 0)))
    }

    @Test
    fun grayChromaModesRetainFullImageReconstructionBuffers() {
        for (color in listOf(11, 12)) {
            val plan = MnnMemoryEstimator.parsePlan(
                "MNN_MEMORY_PLAN v2 3 256 150.0 262144 4194304 4194304 1024 1024 1 $color")!!
            val estimate = MnnMemoryEstimator.estimatePlan(1000, 1000, 4, 1_000_000L, false,
                plan, padding = 0, reflectPadding = false)!!
            // 166,937,152 retained + input/decode4 MB + output48 MB + chromaIn3 MB + chromaUp/outYcc96 MB.
            assertEquals(318L, estimate.totalMb)
        }
    }

    @Test
    fun nativeResolvedChromaColorDeterminesPhaseWithoutModelNameLookup() {
        val plan = MnnMemoryEstimator.parsePlan(
            "MNN_MEMORY_PLAN v2 3 256 150.0 262144 4194304 4194304 1024 1024 1 11")!!
        fun total(color: Int) = MnnMemoryEstimator.estimatePlan(1000, 1000, 4, 1_000_000L,
            false, plan.copy(color = color), padding = 0, reflectPadding = false)!!.totalMb
        assertEquals(224L, total(10))
        assertEquals(318L, total(11))
        assertEquals(318L, total(12))
    }

    @Test
    fun chromaPhaseRetainsBlendReflectionAndPossibleDecodedAlphaOverlap() {
        for (color in listOf(11, 12)) {
            val plan = MnnMemoryEstimator.parsePlan(
                "MNN_MEMORY_PLAN v2 3 256 150.0 262144 4194304 4194304 1024 1024 1 $color")!!
            val estimate = MnnMemoryEstimator.estimatePlan(1000, 1000, 4, 1_000_000L, true,
                plan, hasAlpha = true)!!
            // Chroma peak 414,145,728 exceeds inference/alpha-save; tile conversion is already released.
            assertEquals(582L, estimate.totalMb)
        }
    }

    @Test
    fun chromaPhaseRejectsOverflowBeyondOtherwiseRepresentableInference() {
        val plan = MnnMemoryEstimator.parsePlan(
            "MNN_MEMORY_PLAN v2 3 256 150.0 262144 262144 262144 256 256 1 10")!!
        assertNotNull(MnnMemoryEstimator.estimatePlan(1_100_000_000, 1_100_000_000, 1,
            1L, false, plan, padding = 0, reflectPadding = false))
        for (color in listOf(11, 12)) {
            assertNull(MnnMemoryEstimator.estimatePlan(1_100_000_000, 1_100_000_000, 1,
                1L, false, plan.copy(color = color), padding = 0, reflectPadding = false))
        }
    }

    @Test
    fun prefetchedPaddedInputCanOverlapOutputConversion() {
        val plan = MnnMemoryEstimator.parsePlan(
            "MNN_MEMORY_PLAN v2 3 1024 150.0 12582912 12582912 12582912 1024 1024 3 1")!!
        fun total(prefetch: Boolean, reflect: Boolean) = MnnMemoryEstimator.estimatePlan(
            2000, 2000, 1, 1_000_000L, false, plan, padding = 0,
            reflectPadding = reflect, prefetch = prefetch)!!.totalMb
        // With prefetch, the next 3,145,728-byte padded input exists alongside the current output.
        assertEquals(240L, total(false, false))
        assertEquals(256L, total(true, false))
        // A zero-width reflection border still needs padding when square shape snapping extends a tile.
        assertEquals(total(true, false), total(true, true))
    }

    @Test
    fun transparentHardPasteIncludesFullImageAlphaReconstruction() {
        val plan = MnnMemoryEstimator.parsePlan(planLine)!!
        val estimate = MnnMemoryEstimator.estimatePlan(1000, 1000, 4, 1_000_000L, false,
            plan, hasAlpha = true)!!
        // 184,238,656 retained + 4,000,000 BGR/input alpha + 176,000,000 alpha-save peak.
        assertEquals(365L, estimate.totalMb)
    }

    @Test
    fun transparentBlendUsesPhaseMaximumInsteadOfAddingSaveBuffers() {
        val plan = MnnMemoryEstimator.parsePlan(planLine)!!
        val estimate = MnnMemoryEstimator.estimatePlan(1000, 1000, 4, 1_000_000L, true,
            plan, hasAlpha = true)!!
        // The inference peak (including possible decoded BGRA overlap) exceeds the separate save peak.
        assertEquals(516L, estimate.totalMb)
    }

    @Test
    fun alphaAndNativeShapeArithmeticRejectsOverflow() {
        val plan = MnnMemoryEstimator.parsePlan(planLine)!!
        assertNull(MnnMemoryEstimator.estimatePlan(Int.MAX_VALUE, Int.MAX_VALUE, 1, 1L,
            false, plan, hasAlpha = true))
        assertNull(MnnMemoryEstimator.estimatePlan(1000, 1000, 4, 1L, false,
            plan.copy(outputWidth = Int.MAX_VALUE, outputHeight = Int.MAX_VALUE,
                outputChannels = Int.MAX_VALUE), hasAlpha = true))
    }
    private val validProfile =
        "v3 3 256 1000000 1700000000 device/fingerprint 50.0 150.0 256 14155776 12582912"
    private val validTileCache =
        "v5 512 1 64:10,128:20,192:30,256:40,320:50,384:60,448:70,512:80"

    private fun parse(
        text: String = validProfile,
        backend: Int = 3,
        tile: Int = 256,
        bytes: Long = 1_000_000L,
        mtime: Long = 1_700_000_000L,
        fingerprint: String = "device/fingerprint",
    ) = MnnMemoryEstimator.parseCompatibleProfile(text, backend, tile, bytes, mtime, fingerprint)

    private fun changedField(index: Int, value: String): String =
        validProfile.split(' ').toMutableList().apply { this[index] = value }.joinToString(" ")

    private fun estimate(
        blend: Boolean = true,
        profile: MnnMemoryProfile? = null,
        modelScale: Int = 4,
        reflect: Boolean = true,
        padding: Int = 12,
        prefetch: Boolean = false,
    ) = MnnMemoryEstimator.estimate(
        width = 1000, height = 1000, scale = 2, tile = 256, modelBytes = 1_000_000L,
        blendEnabled = blend, profile = profile, modelScale = modelScale,
        padding = padding, reflectPadding = reflect, prefetch = prefetch,
    )!!

    @Test
    fun backendSelectionMatchesNativeStickyCpuOverrides() {
        for (command in listOf(
            "./mnnsr-ncnn -g -1 -b 3", "./mnnsr-ncnn -b7 -g-1",
            "./mnnsr-ncnn -g -1,0 -b 7", "./mnnsr-ncnn -b0 -b3",
            "./mnnsr-ncnn -b 7 -b 0 -b 3", "./mnnsr-ncnn -g-1 -g0 -b7",
        )) assertEquals(command, 0, MnnMemoryEstimator.effectiveBackend(command))
        assertEquals(3, MnnMemoryEstimator.effectiveBackend("./mnnsr-ncnn"))
        assertEquals(7, MnnMemoryEstimator.effectiveBackend("./mnnsr-ncnn -b3 -g0 -b7"))
        assertEquals(3, MnnMemoryEstimator.effectiveBackend("./mnnsr-ncnn -g-10 -b7 -b3"))
    }

    @Test
    fun forceCpuSurvivesActualCommandInjection() {
        val command = CommandParams.buildMnnsrCommand(
            "./mnnsr-ncnn -m models-test/x4.mnn -g -1",
            CommandParams.MnnsrOptions(mnnBackend = 3),
        )
        assertTrue(command.contains(" -b 3"))
        assertEquals(0, MnnMemoryEstimator.effectiveBackend(command))
    }

    @Test
    fun modelDirectoryLookupPrefersTargetThenNativeFallbackOrder() {
        assertEquals(
            listOf("models-test/x3.mnn", "models-test/x4.mnn", "models-test/x2.mnn",
                "models-test/x1.mnn", "models-test/x8.mnn"),
            MnnMemoryEstimator.modelCandidates("models-test", 3),
        )
        val available = setOf("models-test/x4.mnn", "models-test/x2.mnn")
        assertEquals("models-test/x4.mnn",
            MnnMemoryEstimator.modelCandidates("models-test", 3).firstOrNull { it in available })
        assertEquals("models-test/x2.mnn",
            MnnMemoryEstimator.modelCandidates("models-test", 2).firstOrNull { it in available })
        assertEquals("/models-test/x4.mnn",
            MnnMemoryEstimator.modelCandidates("/models-test/x4.mnn", 2).first())
    }

    @Test
    fun reflectionSelectionUsesLastExplicitFlag() {
        assertTrue(MnnMemoryEstimator.reflectionEnabled("./mnnsr-ncnn"))
        assertFalse(MnnMemoryEstimator.reflectionEnabled("./mnnsr-ncnn -R -r"))
        assertTrue(MnnMemoryEstimator.reflectionEnabled("./mnnsr-ncnn -r -R"))
        assertFalse(MnnMemoryEstimator.reflectionEnabled("./mnnsr-ncnn -r -R -r"))
    }

    @Test
    fun acceptsExactVersionedProfileWithNativeHostAllocation() {
        val profile = parse()
        assertNotNull(profile)
        assertEquals(150.0, profile!!.backendPeakMemoryMiB, 0.0)
        assertEquals(14_155_776L, profile.hostTensorBytes)
        assertEquals(12_582_912L, profile.tileOutputBytes)
    }

    @Test
    fun rejectsOldTruncatedAndExtraProfileFields() {
        for (text in listOf(
            "", validProfile.replace("v3", "v2"), validProfile.substringBeforeLast(' '),
            "$validProfile extra", validProfile.replace("14155776", "not-bytes"),
        )) assertNull(text, parse(text))
    }

    @Test
    fun rejectsChangedOrUnsupportedProfileIdentity() {
        assertNull(parse(backend = 7))
        assertNull(parse(backend = 4))
        assertNull(parse(tile = 128))
        assertNull(parse(tile = 32))
        assertNull(parse(bytes = 1_000_001L))
        assertNull(parse(bytes = 0L))
        assertNull(parse(mtime = 1_700_000_001L))
        assertNull(parse(mtime = -1L))
        assertNull(parse(fingerprint = "another/device"))
        assertNull(parse(fingerprint = "unknown"))
        assertNull(parse(fingerprint = ""))
        assertNull(parse(changedField(1, "4"), backend = 4))
    }

    @Test
    fun rejectsNonfiniteNegativeOrAbsentMeasurements() {
        for (field in listOf(6, 7)) {
            for (value in listOf("NaN", "Infinity", "-Infinity", "1e309", "-0.1")) {
                assertNull("field $field = $value", parse(changedField(field, value)))
            }
        }
        assertNull(parse(validProfile.replace("50.0 150.0", "0.0 0.0")))
    }

    @Test
    fun rejectsIncompleteTileAndInvalidHostSizes() {
        assertNull(parse(changedField(8, "128")))
        assertNull(parse(changedField(8, "512")))
        for (field in listOf(9, 10)) {
            for (value in listOf("0", "-1", "9223372036854775808")) {
                assertNull("field $field = $value", parse(changedField(field, value)))
            }
        }
        assertNull(parse(changedField(10, "14155777")))
    }

    @Test
    fun measuredTotalIncludesMiBModelImageReflectionAndHostAllocations() {
        val estimate = estimate(profile = parse()!!)
        // 157,286,400 measured bytes + 1,000,000 model + 82,145,728 image buffers
        // + 14,155,776 host tensors + 12,582,912 float merge = 267,170,816 bytes.
        assertEquals(268L, estimate.totalMb)
        assertEquals(13L, estimate.tileOutputMb)
        assertEquals(MnnMemoryEstimateSource.MEASURED_BACKEND_PEAK, estimate.source)
    }

    @Test
    fun acceptsRealOpenClDeviceProfileAndAccountsForNativeX4OutputAtTargetX2() {
        val fingerprint =
            "OnePlus/OPD2404/OP5D77L1:16/UKQ1.231108.001/U.282bbbb-6b78e5-6f4b5c:user/release-keys"
        val profile = parse(
            text = "v3 3 256 33570136 1796505093 $fingerprint 928.657 928.657 256 14155776 12582912",
            bytes = 33_570_136L,
            mtime = 1_796_505_093L,
            fingerprint = fingerprint,
        )
        assertNotNull(profile)
        val estimate = MnnMemoryEstimator.estimate(
            width = 800, height = 600, scale = 2, tile = 256, modelBytes = 33_570_136L,
            blendEnabled = true, profile = profile, modelScale = 4, padding = 12,
        )!!
        // The device's 928.657 MiB contributes 973,767,443 bytes; all buffers total 1,073,538,795.
        assertEquals(1074L, estimate.totalMb)
        assertEquals(13L, estimate.tileOutputMb)
        assertEquals(MnnMemoryEstimateSource.MEASURED_BACKEND_PEAK, estimate.source)
    }

    @Test
    fun largerSessionMeasurementIsKeptWhenPeakIsSmaller() {
        val profile = parse(validProfile.replace("50.0 150.0", "150.0 50.0"))!!
        assertEquals(268L, estimate(profile = profile).totalMb)
    }

    @Test
    fun sessionMeasurementIsUsedWhenBackendPeakIsUnavailable() {
        val profile = parse(validProfile.replace("50.0 150.0", "42.5 0.0"))!!
        val estimate = estimate(blend = false, profile = profile)
        assertEquals(91L, estimate.totalMb)
        assertEquals(MnnMemoryEstimateSource.MEASURED_SESSION, estimate.source)
    }

    @Test
    fun blendBuffersAreAddedOnceForBothMeasuredAndHeuristicEstimates() {
        for (profile in listOf(null, parse()!!)) {
            val withBlend = estimate(profile = profile)
            val withoutBlend = estimate(blend = false, profile = profile)
            assertEquals(64L, withBlend.totalMb - withoutBlend.totalMb)
        }
    }

    @Test
    fun heuristicUsesModelScaleForTileAndTargetScaleForWholeImage() {
        val estimate = estimate()
        assertEquals(246L, estimate.totalMb)
        assertEquals(13L, estimate.tileOutputMb)
        assertEquals(MnnMemoryEstimateSource.HEURISTIC, estimate.source)
        assertEquals(133L, estimate(modelScale = 2).totalMb)
        assertEquals(4L, estimate(modelScale = 2).tileOutputMb)
    }

    @Test
    fun measuredTileOutputUsesRecordedModelAllocationRegardlessOfTargetScale() {
        assertEquals(13L, estimate(profile = parse()!!, modelScale = 2).tileOutputMb)
    }

    @Test
    fun largePhotoHeuristicDoesNotMultiplyWholeImageStorageByTwelve() {
        val estimate = MnnMemoryEstimator.estimate(
            width = 4000, height = 3000, scale = 4, tile = 256, modelBytes = 1_000_000L,
            blendEnabled = true, profile = null,
        )!!
        assertEquals(3885L, estimate.totalMb)
    }

    @Test
    fun reflectionCanBeDisabledOrHaveZeroPadding() {
        assertEquals(243L, estimate(reflect = false).totalMb)
        assertEquals(estimate(reflect = false), estimate(padding = 0))
    }

    @Test
    fun heuristicPrefetchAddsAnInputWhileMeasuredBudgetAlreadyReservesBoth() {
        assertEquals(247L, estimate(prefetch = true).totalMb)
        assertEquals(estimate(profile = parse()!!), estimate(profile = parse()!!, prefetch = true))
    }

    @Test
    fun defaultModelScaleMatchesTargetScale() {
        val estimate = MnnMemoryEstimator.estimate(
            width = 1000, height = 1000, scale = 2, tile = 256, modelBytes = 1_000_000L,
            blendEnabled = true, profile = null,
        )!!
        assertEquals(133L, estimate.totalMb)
        assertEquals(4L, estimate.tileOutputMb)
    }

    @Test
    fun invalidAndOverflowingSizesNeverProduceWrappedEstimates() {
        assertNull(MnnMemoryEstimator.estimate(0, 1000, 2, 256, 1L, true, null))
        assertNull(MnnMemoryEstimator.estimate(1000, 1000, 0, 256, 1L, true, null))
        assertNull(MnnMemoryEstimator.estimate(1000, 1000, 2, 0, 1L, true, null))
        assertNull(MnnMemoryEstimator.estimate(1000, 1000, 2, 256, -1L, true, null))
        assertNull(MnnMemoryEstimator.estimate(1000, 1000, 2, 256, 1L, true, null, modelScale = 0))
        assertNull(MnnMemoryEstimator.estimate(1000, 1000, 2, 256, 1L, true, null, padding = -1))
        assertNull(MnnMemoryEstimator.estimate(Int.MAX_VALUE, Int.MAX_VALUE, 4, 256, 1L, true, null))
        assertNull(MnnMemoryEstimator.estimate(1000, 1000, 2, Int.MAX_VALUE, 1L, true, null))
        assertNull(MnnMemoryEstimator.estimate(1000, 1000, 2, 256, Long.MAX_VALUE, true, null))
        assertNull(MnnMemoryEstimator.estimate(1000, 1000, 2, 256, 1_000_000L, true,
            parse()!!.copy(backendPeakMemoryMiB = Double.MAX_VALUE)))
        assertNull(MnnMemoryEstimator.estimate(1000, 1000, 2, 256, 1_000_000L, true,
            parse()!!.copy(hostTensorBytes = Long.MAX_VALUE)))
    }

    @Test
    fun tileNormalizationMatchesCliEdgeAndPixelBudgetRules() {
        for ((requested, expected) in listOf(
            0 to 256, 32 to 64, 64 to 64, 300 to 300, 1024 to 1024,
            2048 to 64, 16300 to 128, 65536 to 256, 262144 to 512, Int.MAX_VALUE to 1024,
        )) assertEquals("requested $requested", expected, MnnMemoryEstimator.normalizedTile(requested))
        for (requested in listOf(-1, 1025, 2047)) assertNull(MnnMemoryEstimator.normalizedTile(requested))
    }

    @Test
    fun autoTileUsesCurrentMarginAndThenAppliesCap() {
        assertEquals(448, MnnMemoryEstimator.resolveAutoTile(validTileCache, 512, -1))
        assertEquals(512, MnnMemoryEstimator.resolveAutoTile(validTileCache, 512, 0))
        assertEquals(384, MnnMemoryEstimator.resolveAutoTile(validTileCache, 512, 2))
        assertEquals(256, MnnMemoryEstimator.resolveAutoTile(validTileCache, 256, 1))
        assertEquals(384, MnnMemoryEstimator.resolveAutoTile(validTileCache, 400, 1))
        assertEquals(448, MnnMemoryEstimator.resolveAutoTile(validTileCache, 0, -1))
        assertNull(MnnMemoryEstimator.resolveAutoTile(validTileCache, 512, 8))
        assertNull(MnnMemoryEstimator.resolveAutoTile(validTileCache, 32, 0))
    }

    @Test
    fun autoTileSupportsV4HolesAndUnknownAdaptiveMarginWithExplicitOverride() {
        assertEquals(256, MnnMemoryEstimator.resolveAutoTile("v4 512 1 64,128,256,512", 512, -1))
        assertEquals(128, MnnMemoryEstimator.resolveAutoTile("v4 512 1 64,128,256,512", 192, -1))
        assertEquals(512, MnnMemoryEstimator.resolveAutoTile("v5 512 -1 64:-1,512", 512, 0))
        assertNull(MnnMemoryEstimator.resolveAutoTile("v5 512 -1 64:-1,512", 512, -1))
    }

    @Test
    fun autoTileRejectsOldMalformedOrIncompleteCaches() {
        for (text in listOf(
            "", "256", "v2 256 0 64,256", "v3 256 0 64,256", "v5 256 0",
            "v5 256 0 64,128", "v5 256 0 64,128,128,256", "v5 256 0 128,64,256",
            "v5 256 0 32,256", "v5 256 0 64,192,320,256", "v5 300 0 64,300",
            "v5 16384 0 64,16384", "v5 256 -2 64,256", "v5 256 17 64,256",
            "v5 256 0 64:NaN,256", "v5 256 0 64:Infinity,256", "v5 256 0 64:,256",
            "v5 256 0 64:1:2,256", "v5 256 0 64,256 garbage", "v5 256 0 64,256" + " ".repeat(65536),
        )) assertNull(text.take(100), MnnMemoryEstimator.resolveAutoTile(text, 512, -1))
    }
}
