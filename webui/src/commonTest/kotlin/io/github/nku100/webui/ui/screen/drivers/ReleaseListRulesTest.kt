package io.github.nku100.webui.ui.screen.drivers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseListRulesTest {
    @Test
    fun scrollAnchorUsesReleaseIdentityAndFallsBackToAdjacentSurvivor() {
        val original = listOf(3L, 4L, 5L, 6L)
        assertEquals(3, releaseAnchor(original, 1, listOf(1L, 2L) + original))
        assertEquals(1, releaseAnchor(original, 1, listOf(3L, 5L, 6L)))
        assertEquals(0, releaseAnchor(original, 2, listOf(4L, 3L)))
        assertEquals(0, releaseAnchor(original, 2, listOf(9L)))
        assertNull(releaseAnchor(original, 1, emptyList()))
    }

    @Test
    fun prefetchWithinFiveVisibleReleasesNotRawGitHubIds() {
        assertFalse(shouldLoadNext(49, 42))
        assertTrue(shouldLoadNext(49, 43))
        assertTrue(shouldLoadNext(50, 80))
        assertFalse(shouldLoadNext(null, 81))
        assertFalse(shouldLoadNext(2, null))
        assertTrue(shouldLoadNext(0, null))
    }
}
