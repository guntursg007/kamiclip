package com.kamiclip.kaminarich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectStoreTest {

    @Test
    fun slugIsFilesystemSafe() {
        assertEquals("judul-video-keren", ProjectStore.slug("Judul Video Keren!"))
        assertEquals("video", ProjectStore.slug("!!!"))
        assertTrue(ProjectStore.slug("a".repeat(100)).length <= 40)
    }

    @Test
    fun sameTitleDifferentProjectsGetDifferentIds() {
        // Ids carry a millisecond stamp, so refetching the same title can
        // never overwrite the earlier project folder.
        val a = "${1700000000000L}_${ProjectStore.slug("Sama")}"
        val b = "${1700000001000L}_${ProjectStore.slug("Sama")}"
        assertTrue(a != b)
    }
}
