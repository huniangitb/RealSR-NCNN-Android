package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProcessingProgressTest {
    @Test fun machineAndNativeProgressReachTheIndicator() {
        assertEquals(0.3f, processingFraction(ProgressLogHelper.getProgressTextFor("PROGRESS:3/10")))
        assertEquals(0.355f, processingFraction(ProgressLogHelper.getProgressTextFor(" 35.5%  [ETA]")))
        assertEquals(1f, processingFraction("100%"))
        assertEquals(0f, processingFraction("0%"))
    }

    @Test fun invalidOrUnknownProgressKeepsTheSpinner() {
        for (text in listOf("", "NaN%", "101%", "-1%", "PROGRESS:2/0", "3 sessions")) {
            assertNull(processingFraction(text))
        }
    }

    @Test fun largeCountersStayConsistentAcrossLiveAndBufferedProgress() {
        val line = "PROGRESS:50000000/100000000"
        val helper = ProgressLogHelper().apply { appendLine(line) }
        assertEquals("50%", ProgressLogHelper.getProgressTextFor(line))
        assertEquals("50%", helper.getProgressText())
    }
}
