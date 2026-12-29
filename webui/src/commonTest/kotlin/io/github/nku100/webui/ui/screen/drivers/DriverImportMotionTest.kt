package io.github.nku100.webui.ui.screen.drivers

import io.github.nku100.webui.data.DriverImportPhase
import io.github.nku100.webui.data.DriverImportProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DriverImportMotionTest {
    @Test
    fun unknownStageOnlyFillsOnSuccessfulTransition() {
        val reading = DriverImportProgress(DriverImportPhase.READING, 15)
        assertNull(reading.fraction)
        assertNull(reading.targetBefore(DriverImportUiState("file", reading)))
        val extracting = DriverImportProgress(DriverImportPhase.EXTRACTING)
        assertEquals(1f, reading.targetBefore(DriverImportUiState("file", extracting)))
        assertNull(extracting.fraction)
    }

    @Test
    fun progressIsMonotonicAndFailureDoesNotCompleteTheFailedStage() {
        val extracting = DriverImportProgress(DriverImportPhase.EXTRACTING, 35, 100)
        val stale = extracting.copy(completedBytes = 10)
        assertEquals(.35f, extracting.targetBefore(DriverImportUiState("file", stale)))
        val failed = DriverImportUiState("file", extracting, error = io.github.nku100.webui.data.DriverArchiveError.INVALID_ZIP)
        assertEquals(.35f, extracting.targetBefore(failed))
        val downloading = DriverImportProgress(DriverImportPhase.DOWNLOADING, 1, 500)
        assertEquals(1f, downloading.targetBefore(failed))
    }

    @Test
    fun savingStartsFullAndFinishedBytesStayWithTheirOwnStage() {
        val downloading = DriverImportProgress(DriverImportPhase.DOWNLOADING, 1, 500)
        val saving = DriverImportProgress(DriverImportPhase.SAVING)
        assertEquals(1f, saving.fraction)
        assertEquals(1f, downloading.targetBefore(DriverImportUiState("file", saving)))
        assertEquals("17.4 MB", importSize(17_390_721))
        assertEquals("2.6 MB", importSize(2_590_074))
        assertEquals("1 KB", importSize(1_000))
    }
}
