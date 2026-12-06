package com.tumuyan.ncnn.realsr

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MnnMemoryPlannerTest {
    @get:Rule val folder = TemporaryFolder()

    private fun setup(script: String): Pair<File, File> {
        val dir = folder.newFolder()
        File(dir, "nsrun").apply {
            writeText("#!/bin/sh\nshift 2\nexec \"\u0024@\"\n")
            setExecutable(true)
        }
        File(dir, "mnnsr-ncnn").apply {
            writeText("#!/bin/sh\n$script\n")
            setExecutable(true)
        }
        return dir to File(dir, "model.mnn").apply { writeText("model") }
    }

    @Test
    fun cachesOnlyMatchingModelAndSettings() = runBlocking {
        val (dir, model) = setup("echo run >> runs\necho 'MNN_MEMORY_PLAN v2 3 256 150.0 786432 12582912 12582912 1024 1024 3 1'")
        val planner = MnnMemoryPlanner()
        assertNotNull(planner.prepare(dir, model, 3, 256, 1))
        assertNotNull(planner.prepare(dir, model, 3, 256, 1))
        assertEquals(1, File(dir, "runs").readLines().size)
        model.appendText("changed")
        assertNotNull(planner.prepare(dir, model, 3, 256, 1))
        assertEquals(2, File(dir, "runs").readLines().size)
        assertNotNull(planner.prepare(dir, model, 0, 256, 1))
        assertEquals(3, File(dir, "runs").readLines().size)
    }

    @Test
    fun nonzeroExitNeverCachesAReport() = runBlocking {
        val (dir, model) = setup("echo run >> runs\necho 'MNN_MEMORY_PLAN v2 3 256 150.0 786432 12582912 12582912 1024 1024 3 1'\nexit 1")
        val planner = MnnMemoryPlanner()
        repeat(2) { assertNull(planner.prepare(dir, model, 3, 256, 1)) }
        assertEquals(2, File(dir, "runs").readLines().size)
    }

    @Test
    fun cancellationTerminatesAProcessBlockedBeforeItsReport() = runBlocking {
        val (dir, model) = setup("echo \u0024\u0024 > started\nexec sleep 20")
        val planner = MnnMemoryPlanner()
        val request = async { planner.prepare(dir, model, 3, 256, 1) }
        withTimeout(3_000) { while (!File(dir, "started").exists()) delay(10) }
        withTimeout(3_000) { request.cancelAndJoin() }
        assertEquals(true, request.isCancelled)
        assertExited(File(dir, "started").readText().trim())
    }

    @Test
    fun timeoutAlsoStopsAProcessBlockedBeforeItsReport() = runBlocking {
        val (dir, model) = setup("echo \u0024\u0024 > started\nexec sleep 20")
        val planner = MnnMemoryPlanner(timeoutMillis = 250L)
        withTimeout(3_000) { assertNull(planner.prepare(dir, model, 3, 256, 1)) }
        assertExited(File(dir, "started").readText().trim())
    }

    @Test
    fun processingHandoffWaitsForPlannerExit() = runBlocking {
        val (dir, model) = setup(
            "trap 'trap \"\" TERM; sleep 0.15; echo exited > exited; exit 0' TERM\n" +
                "echo \u0024\u0024 > started\nwhile :; do :; done",
        )
        val planner = MnnMemoryPlanner()
        val request = async { runCatching { planner.prepare(dir, model, 3, 256, 1) } }
        withTimeout(3_000) { while (!File(dir, "started").exists()) delay(10) }
        withTimeout(3_000) {
            planner.cancelAndAwait()
            // This is the barrier used immediately before the service starts inference.
            assertTrue(File(dir, "exited").isFile)
            assertExited(File(dir, "started").readText().trim())
            request.await()
            Unit
        }
    }

    private fun assertExited(pid: String) {
        assertTrue(ProcessBuilder("kill", "-0", pid).start().waitFor() != 0)
    }
}
