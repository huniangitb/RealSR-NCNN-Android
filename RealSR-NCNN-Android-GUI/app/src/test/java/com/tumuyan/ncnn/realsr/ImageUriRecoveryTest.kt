package com.tumuyan.ncnn.realsr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImageUriRecoveryTest {
    @Test
    fun numericTailFromUnrelatedProviderIsNotTreatedAsMediaStoreId() {
        assertNull(
            mediaStoreImageTargetForRecovery(
                "content",
                "some.provider",
                listOf("document", "9695"),
            ),
        )
    }

    @Test
    fun numericTailFromUnrecognizedMediaPathIsNotTreatedAsAnImageId() {
        assertNull(
            mediaStoreImageTargetForRecovery(
                "content",
                "media",
                listOf("documents", "9695"),
            ),
        )
    }

    @Test
    fun nonContentUriCannotUseMediaStoreRecovery() {
        assertNull(
            mediaStoreImageTargetForRecovery(
                "file",
                "media",
                listOf("external", "images", "media", "9695"),
            ),
        )
    }

    @Test
    fun photoPickerImageIdCanBeRecovered() {
        assertEquals(
            MediaStoreImageRecoveryTarget(null, 9695L),
            mediaStoreImageTargetForRecovery(
                "content",
                "media",
                listOf("picker_get_content", "0", "com.example.app", "media", "9695"),
            ),
        )
    }

    @Test
    fun mediaStoreImageIdKeepsItsVolumeName() {
        assertEquals(
            MediaStoreImageRecoveryTarget("ABCD-1234", 9695L),
            mediaStoreImageTargetForRecovery(
                "content",
                "media",
                listOf("ABCD-1234", "images", "media", "9695"),
            ),
        )
    }

    @Test
    fun externalMediaStoreImageKeepsExternalVolume() {
        assertEquals(
            MediaStoreImageRecoveryTarget("external", 9695L),
            mediaStoreImageTargetForRecovery(
                "content",
                "media",
                listOf("external", "images", "media", "9695"),
            ),
        )
    }
}
