package com.sysadmindoc.alarmclock.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmMusicStopPolicyTest {
    @Test fun acceptsOnlyExplicitMinutes() {
        for (minutes in listOf(0, 5, 10, 15, 30, 60)) {
            assertEquals(minutes, AlarmMusicStopPolicy.sanitize(minutes))
        }
    }

    @Test fun invalidDurationFallsBackToNoExtraCutoff() {
        for (minutes in listOf(-1, 1, 7, 61, 240, Int.MAX_VALUE)) {
            assertEquals(0, AlarmMusicStopPolicy.sanitize(minutes))
        }
    }
}
