package com.ajmarroquin.actuallight.core

import java.time.Duration
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NightlySyncTest {
    private fun at(s: String) = ZonedDateTime.parse("$s[America/New_York]")

    private fun ms(s: String) = at(s).toInstant().toEpochMilli()

    @Test
    fun dueOnlyInTheEarlyMorningAndOnlyOnce() {
        val yesterday = ms("2026-12-25T21:00:00-05:00")
        assertFalse(NightlySync.isDue(at("2026-12-26T03:59:00-05:00"), yesterday))
        assertTrue(NightlySync.isDue(at("2026-12-26T04:00:00-05:00"), yesterday))
        assertTrue(NightlySync.isDue(at("2026-12-26T09:59:00-05:00"), yesterday))
        assertFalse(NightlySync.isDue(at("2026-12-26T10:00:00-05:00"), yesterday))
        assertFalse(NightlySync.isDue(at("2026-12-26T18:00:00-05:00"), yesterday))
        // Already synced since 4am, by this job or by opening the app.
        assertFalse(NightlySync.isDue(at("2026-12-26T05:00:00-05:00"), ms("2026-12-26T04:10:00-05:00")))
        // The clock was moved back since the last sync.
        assertTrue(NightlySync.isDue(at("2026-12-26T05:00:00-05:00"), ms("2026-12-27T12:00:00-05:00")))
    }

    @Test
    fun nextRunAimsForFour() {
        assertEquals(Duration.ofHours(6), NightlySync.untilNext(at("2026-12-25T22:00:00-05:00")))
        assertEquals(Duration.ofHours(24), NightlySync.untilNext(at("2026-12-26T04:00:00-05:00")))
        assertEquals(Duration.ofMinutes(23 * 60 + 40), NightlySync.untilNext(at("2026-12-26T04:20:00-05:00")))
        assertEquals(Duration.ofMinutes(15), NightlySync.untilNext(at("2026-12-26T03:59:00-05:00")))
    }

    @Test
    fun nextRunFollowsDaylightSaving() {
        // 2026: clocks go forward on March 8 and back on November 1.
        assertEquals(Duration.ofHours(23), NightlySync.untilNext(at("2026-03-07T04:00:00-05:00")))
        assertEquals(Duration.ofHours(25), NightlySync.untilNext(at("2026-10-31T04:00:00-04:00")))
    }

    @Test
    fun aMissedNightRetriesHourlyUntilTen() {
        assertEquals(Duration.ofHours(1), NightlySync.untilNext(at("2026-12-26T04:05:00-05:00"), retry = true))
        assertEquals(Duration.ofHours(1), NightlySync.untilNext(at("2026-12-26T08:30:00-05:00"), retry = true))
        assertEquals(Duration.ofHours(19), NightlySync.untilNext(at("2026-12-26T09:00:00-05:00"), retry = true))
    }
}
