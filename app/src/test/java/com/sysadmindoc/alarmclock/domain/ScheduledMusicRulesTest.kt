package com.sysadmindoc.alarmclock.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Pure rule tests; does not start a foreground service or Android alarm. */
class ScheduledMusicRulesTest {
    private val tz = ZoneId.of("Asia/Taipei")
    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(tz).toInstant().toEpochMilli()

    @Test fun clockStopEarlierThanStartMeansTomorrow() {
        val rule = AlarmMusicStopRule(
            mode = AlarmMusicStopMode.AT_LOCAL_TIME, stopHour = 0, stopMinute = 20
        )
        assertEquals(at(2026, 12, 2, 0, 20), rule.stopDeadlineAfter(at(2026, 12, 1, 23, 30), tz))
    }

    @Test fun exactlySameMinuteMeansNextDay() {
        val rule = AlarmMusicStopRule(
            mode = AlarmMusicStopMode.AT_LOCAL_TIME, stopHour = 11, stopMinute = 20
        )
        assertEquals(at(2026, 12, 2, 11, 20), rule.stopDeadlineAfter(at(2026, 12, 1, 11, 20), tz))
    }

    @Test fun futureClockStopOnSameDay() {
        val rule = AlarmMusicStopRule(
            mode = AlarmMusicStopMode.AT_LOCAL_TIME, stopHour = 18, stopMinute = 45
        )
        assertEquals(at(2026, 12, 1, 18, 45), rule.stopDeadlineAfter(at(2026, 12, 1, 11, 20), tz))
    }

    @Test fun lateStartDoesNotRollFixedStopToTomorrow() {
        val plan = ScheduledMusicPlan("test", "all", at(2026, 12, 1, 11, 19),
            AlarmMusicStopRule(mode = AlarmMusicStopMode.AT_LOCAL_TIME, stopHour = 11, stopMinute = 20))
        assertEquals(at(2026, 12, 1, 11, 20), plan.clockDeadline(tz))
        assertTrue(!plan.clockWindowExpired(at(2026, 12, 1, 11, 19), tz))
        assertTrue(plan.clockWindowExpired(at(2026, 12, 1, 11, 20), tz))
        assertTrue(plan.clockWindowExpired(at(2026, 12, 1, 11, 21), tz))
    }

    @Test fun scheduledClockWindowCanCrossMidnightWithoutExtending() {
        val plan = ScheduledMusicPlan("test", "all", at(2026, 12, 1, 23, 50),
            AlarmMusicStopRule(mode = AlarmMusicStopMode.AT_LOCAL_TIME, stopHour = 0, stopMinute = 10))
        assertEquals(at(2026, 12, 2, 0, 10), plan.clockDeadline(tz))
        assertTrue(!plan.clockWindowExpired(at(2026, 12, 2, 0, 9), tz))
        assertTrue(plan.clockWindowExpired(at(2026, 12, 2, 0, 11), tz))
    }

    @Test fun durationAndTrackRulesDoNotProduceWallClockDeadline() {
        assertNull(AlarmMusicStopRule(mode = AlarmMusicStopMode.AFTER_COMPLETED_TRACKS)
            .stopDeadlineAfter(at(2026, 12, 1, 11, 20), tz))
        assertNull(AlarmMusicStopRule(mode = AlarmMusicStopMode.AFTER_ELAPSED_MINUTES)
            .stopDeadlineAfter(at(2026, 12, 1, 11, 20), tz))
    }

    @Test fun anyIntegerMinuteSixtyThroughOneTwentyIsAccepted() {
        for (minutes in 60..120) assertEquals(minutes, AlarmMusicStopPolicy.sanitize(minutes))
    }

    @Test fun ruleSanitizesNumberInputsWithoutReplacingSelectedMode() {
        val rule = AlarmMusicStopRule(
            mode = AlarmMusicStopMode.AFTER_COMPLETED_TRACKS,
            completedTracks = -1,
            elapsedMinutes = 9999,
            stopHour = 24,
            stopMinute = -1
        ).sanitized()
        assertEquals(AlarmMusicStopMode.AFTER_COMPLETED_TRACKS, rule.mode)
        assertEquals(1, rule.completedTracks)
        assertEquals(1440, rule.elapsedMinutes)
        assertEquals(23, rule.stopHour)
        assertEquals(0, rule.stopMinute)
        assertTrue(rule.completedTracks > 0)
    }
}
