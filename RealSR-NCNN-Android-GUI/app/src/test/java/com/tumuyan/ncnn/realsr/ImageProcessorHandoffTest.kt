package com.tumuyan.ncnn.realsr

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageProcessorHandoffTest {
    private class StopBeforeCommand : RuntimeException("handoff observed")

    @Test
    fun acceptedTaskOwnsItsBarrierAfterCallerReturns() {
        val processor = ImageProcessor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val terminal = CountDownLatch(1)
        val errors = AtomicInteger()
        val callback = object : ImageProcessor.ProcessCallback {
            override fun onProgress(line: String) = Unit
            override fun onCompleted(result: String, success: Boolean) = Unit
            override fun onError(error: String) {
                assertTrue(error.contains("handoff observed"))
                errors.incrementAndGet()
                terminal.countDown()
            }
        }
        fun submitFromCaller() {
            processor.executeCommand("unused", null, callback, Runnable {
                entered.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                // Stop at the command boundary so the JVM test needs no Android/native runtime.
                throw StopBeforeCommand()
            })
        }
        try {
            submitFromCaller()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertTrue(processor.isRunning)
            assertEquals(1L, terminal.count)
            release.countDown()
            assertTrue(terminal.await(3, TimeUnit.SECONDS))
            assertEquals(1, errors.get())
        } finally {
            release.countDown()
            processor.shutdown()
        }
    }

    @Test
    fun stopInterruptsPendingBarrierAndSuppressesItsCallbacks() {
        val processor = ImageProcessor()
        val entered = CountDownLatch(1)
        val exited = CountDownLatch(1)
        val callbacks = AtomicInteger()
        val callback = object : ImageProcessor.ProcessCallback {
            override fun onProgress(line: String) { callbacks.incrementAndGet() }
            override fun onCompleted(result: String, success: Boolean) { callbacks.incrementAndGet() }
            override fun onError(error: String) { callbacks.incrementAndGet() }
        }
        try {
            processor.executeCommand("unused", null, callback, Runnable {
                entered.countDown()
                try { CountDownLatch(1).await() } finally { exited.countDown() }
            })
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            processor.cancelCurrentTask()
            assertTrue(exited.await(3, TimeUnit.SECONDS))
            assertFalse(processor.isRunning)
            assertEquals(0, callbacks.get())
        } finally {
            processor.shutdown()
        }
    }
}
