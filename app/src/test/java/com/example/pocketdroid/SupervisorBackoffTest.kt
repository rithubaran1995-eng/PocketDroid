package com.example.pocketdroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupervisorBackoffTest {

    @Test
    fun computeBackoffFollowsExponentialCurveAndCapsAtMax() {
        assertEquals(5_000L, SupervisorService.computeBackoffMs(-2))
        assertEquals(5_000L, SupervisorService.computeBackoffMs(0))
        assertEquals(10_000L, SupervisorService.computeBackoffMs(1))
        assertEquals(20_000L, SupervisorService.computeBackoffMs(2))
        assertEquals(40_000L, SupervisorService.computeBackoffMs(3))
        assertEquals(60_000L, SupervisorService.computeBackoffMs(4))
        assertEquals(60_000L, SupervisorService.computeBackoffMs(50))
    }

    @Test
    fun crashLoopProtectionTripsAtFiveConsecutiveFailures() {
        assertFalse(SupervisorService.shouldTripCrashLoop(0))
        assertFalse(SupervisorService.shouldTripCrashLoop(4))
        assertTrue(SupervisorService.shouldTripCrashLoop(5))
        assertTrue(SupervisorService.shouldTripCrashLoop(8))
    }

    @Test
    fun startupGraceRequiresAtLeast600Seconds() {
        assertEquals(600_000L, Module.DEFAULT_STARTUP_GRACE_MS)
        assertFalse(SupervisorService.isStartupGraceExpired(startedAtMs = 1_000L, nowMs = 600_999L))
        assertTrue(SupervisorService.isStartupGraceExpired(startedAtMs = 1_000L, nowMs = 601_000L))
    }
}
