package com.sysadmindoc.alarmclock.domain

import org.junit.Assert.assertEquals
import org.junit.Test

// Expectations updated for the new requirements. Not executed in the user's
// explicitly test-skipped 2026-12-01 update.
class AlarmMusicStopPolicyTest {
    @Test fun acceptsEveryIntegerMinuteIncludingSixtyToOneTwenty() {
        for (minutes in (1..1440)) {
            assertEquals(minutes, AlarmMusicStopPolicy.sanitize(minutes))
        }
        assertEquals(0, AlarmMusicStopPolicy.sanitize(0))
    }

    @Test fun invalidDurationFallsBackToNoExtraCutoff() {
        for (minutes in listOf(-1, 1441, Int.MAX_VALUE)) {
            assertEquals(0, AlarmMusicStopPolicy.sanitize(minutes))
        }
    }

    @Test fun songCountBoundaryIsClamped() {
        assertEquals(1, AlarmMusicStopPolicy.sanitizeCompletedTracks(0))
        assertEquals(3, AlarmMusicStopPolicy.sanitizeCompletedTracks(3))
        assertEquals(999, AlarmMusicStopPolicy.sanitizeCompletedTracks(1000))
    }
}
