package com.tumuyan.ncnn.realsr

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class InputFileTransactionTest {
    @Test fun cancelledImportPreservesCurrentImage() = inDirectory { directory ->
        val input = File(directory, "input.png").apply { writeText("original") }
        InputFileTransaction(input).use { it.stage.writeText("partial") }
        assertEquals("original", input.readText())
        assertEquals(listOf("input.png"), directory.list()!!.toList())
    }

    @Test fun batchCanReplaceSingleImageAndReleaseBackup() = inDirectory { directory ->
        val input = File(directory, "input.png").apply { writeText("old") }
        InputFileTransaction(input).use {
            it.stage.mkdir()
            File(it.stage, "image.png").writeText("new")
            it.commit()
        }
        assertTrue(input.isDirectory)
        assertEquals("new", File(input, "image.png").readText())
        assertEquals(listOf("input.png"), directory.list()!!.toList())
    }

    @Test fun missingStageCannotRemoveInput() = inDirectory { directory ->
        val input = File(directory, "input.png").apply { writeText("original") }
        InputFileTransaction(input).use {
            try { it.commit(); fail("Missing stage should fail") } catch (_: IOException) { }
        }
        assertEquals("original", input.readText())
    }

    @Test fun savingDoesNotOverwriteOriginalOrEarlierExports() = inDirectory { directory ->
        val original = File(directory, "image.png").apply { writeText("original") }
        File(directory, "image_1.png").writeText("earlier export")
        assertEquals(File(directory, "image_2.png"), availableOutputFile(original))
        assertEquals("original", original.readText())
    }

    private fun inDirectory(block: (File) -> Unit) {
        val directory = Files.createTempDirectory("input-transaction").toFile()
        try { block(directory) } finally { directory.deleteRecursively() }
    }
}
