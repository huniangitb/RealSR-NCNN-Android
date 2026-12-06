package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskOutputShareTest {
    private fun canShare(
        success: Boolean = true,
        benchmark: Boolean = false,
        directoryExport: Boolean = false,
        commandProducesImage: Boolean = true,
        inputIsGif: Boolean = false,
        outputFileExists: Boolean = true,
        outputGifExists: Boolean = false,
        savedOutputExists: Boolean = false,
    ) = canShareTaskOutput(
        success, benchmark, directoryExport, commandProducesImage, inputIsGif,
        outputFileExists, outputGifExists, savedOutputExists,
    )

    @Test
    fun gifInputWithoutGeneratedOrSavedGifCannotBeShared() {
        assertFalse(canShare(inputIsGif = true, outputFileExists = false))
    }

    @Test
    fun gifCanBeSharedWhenAnOutputFileExists() {
        assertTrue(canShare(
            inputIsGif = true,
            outputFileExists = false,
            outputGifExists = true,
        ))
        assertTrue(canShare(
            inputIsGif = true,
            outputFileExists = false,
            savedOutputExists = true,
        ))
    }

    @Test
    fun ordinaryImageRequiresAFileAndOnlyImageTasksCanBeShared() {
        assertTrue(canShare())
        assertFalse(canShare(outputFileExists = false))
        assertFalse(canShare(success = false))
        assertFalse(canShare(benchmark = true))
        assertFalse(canShare(directoryExport = true))
        assertFalse(canShare(commandProducesImage = false))
    }
}
