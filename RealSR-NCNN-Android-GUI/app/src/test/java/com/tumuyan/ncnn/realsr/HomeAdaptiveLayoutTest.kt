package com.tumuyan.ncnn.realsr

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAdaptiveLayoutTest {
    @Test fun twoColumnsRequireUsablePreviewWidth() {
        assertFalse(shouldUseTwoColumnHome(isWideScreen = true, availableWidth = 727.dp))
        assertTrue(shouldUseTwoColumnHome(isWideScreen = true, availableWidth = 728.dp))
        assertFalse(shouldUseTwoColumnHome(isWideScreen = false, availableWidth = 1000.dp))
    }
}
