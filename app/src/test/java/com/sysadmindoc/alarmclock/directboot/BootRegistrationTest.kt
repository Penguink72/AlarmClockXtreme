package com.sysadmindoc.alarmclock.directboot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BootRegistrationTest {
    @Test fun acceptedClockDoesNotAlsoScheduleTheFallback() {
        var calls = 0
        registerBootAlarm(clock = { calls++ }, exact = { error("duplicate") })
        assertEquals(1, calls)
    }

    @Test fun securityDenialCanRecoverWithExactWakeup() {
        var calls = 0
        registerBootAlarm(clock = { throw SecurityException() }, exact = { calls++ })
        assertEquals(1, calls)
    }

    @Test fun dualRefusalAndUnexpectedFailuresPropagateToTheCache() {
        val denied = SecurityException()
        val failure = IllegalStateException()
        val both = runCatching { registerBootAlarm({ throw denied }, { throw failure }) }
        assertSame(failure, both.exceptionOrNull())
        assertSame(denied, failure.suppressed.single())
        val unexpected = runCatching { registerBootAlarm({ throw failure }, { error("unexpected retry") }) }
        assertSame(failure, unexpected.exceptionOrNull())
    }

    @Test fun matchingInexactRegistrationKeepsBackupAndEditRetiresObsoleteTime() {
        assertFalse(shouldRetireBootAlarm(9, 1000, 9, 1000, exact = false))
        assertTrue(shouldRetireBootAlarm(9, 1000, 9, 1000, exact = true))
        assertTrue(shouldRetireBootAlarm(9, 1000, 9, 2000, exact = false))
        assertFalse(shouldRetireBootAlarm(9, 1000, 10, 1000, exact = true))
    }
}
