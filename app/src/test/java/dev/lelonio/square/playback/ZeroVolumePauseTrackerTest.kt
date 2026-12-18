package dev.lelonio.square.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class ZeroVolumePauseTrackerTest {

    @Test
    fun pausesAtZeroAndResumesWhenVolumeRaised() {
        val tracker = ZeroVolumePauseTracker(initialVolume = 5)
        assertEquals(ZeroVolumeAction.NONE, tracker.onVolume(3, isPlaying = true))
        assertEquals(ZeroVolumeAction.NONE, tracker.onVolume(1, isPlaying = true))
        assertEquals(ZeroVolumeAction.PAUSE, tracker.onVolume(0, isPlaying = true))
        // Duplicate 0 event does not pause twice.
        assertEquals(ZeroVolumeAction.NONE, tracker.onVolume(0, reportedPrevious = 1, isPlaying = false))
        // Turning volume back up resumes once.
        assertEquals(ZeroVolumeAction.RESUME, tracker.onVolume(1, isPlaying = false))
        assertEquals(ZeroVolumeAction.NONE, tracker.onVolume(2, isPlaying = true))
    }

    @Test
    fun doesNotAutoResumeIfPausedManuallyBeforeLoweringToZero() {
        val tracker = ZeroVolumePauseTracker(initialVolume = 4)
        assertEquals(ZeroVolumeAction.NONE, tracker.onVolume(0, isPlaying = false))
        assertEquals(ZeroVolumeAction.NONE, tracker.onVolume(3, isPlaying = false))
    }

    @Test
    fun doesNotPauseOrResumeWhenStartedAtZero() {
        val tracker = ZeroVolumePauseTracker(initialVolume = 0)
        assertEquals(ZeroVolumeAction.NONE, tracker.onVolume(0, isPlaying = true))
        assertEquals(ZeroVolumeAction.NONE, tracker.onVolume(2, isPlaying = false))
    }

    @Test
    fun respectsDisabledSetting() {
        val tracker = ZeroVolumePauseTracker(initialVolume = 3)
        assertEquals(ZeroVolumeAction.PAUSE, tracker.onVolume(0, isPlaying = true, enabled = true))
        assertEquals(ZeroVolumeAction.NONE, tracker.onVolume(2, isPlaying = false, enabled = false))
    }
}
