package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandChoicesTest {
    @Test fun scaleOptionsContainOnlyExecutableCombinations() {
        val dims = listOf(
            parseLabelDims("real-cugan-x2-noise0"),
            parseLabelDims("real-cugan-x2-noise1"),
            parseLabelDims("real-cugan-x4-noise0"),
            parseLabelDims("real-cugan-pro-x3-noise0"),
        )
        assertEquals(listOf("x2", "x4"), commandScaleOptions(dims, "real-cugan"))
        assertEquals(listOf("x3"), commandScaleOptions(dims, "real-cugan-pro"))
        commandScaleOptions(dims, "real-cugan").forEach { scale ->
            assertTrue(dims.any { it.first == "real-cugan" && it.second == scale })
        }
    }

    @Test fun customCommandsWithoutScaleRemainSelectable() {
        val dims = listOf(parseLabelDims("custom", "./magick input.png output.png"))
        assertEquals(listOf(""), commandScaleOptions(dims, "custom"))
    }

    @Test fun tileSizeRejectsInvalidTextWithoutReplacingItWithZero() {
        assertEquals(0, parseTileSizeInput("0"))
        assertEquals(32, parseTileSizeInput("32"))
        assertEquals(null, parseTileSizeInput("31"))
        assertEquals(null, parseTileSizeInput("-1"))
        assertEquals(null, parseTileSizeInput("not a number"))
        assertEquals(null, parseTileSizeInput("99999999999999999"))
    }
}
