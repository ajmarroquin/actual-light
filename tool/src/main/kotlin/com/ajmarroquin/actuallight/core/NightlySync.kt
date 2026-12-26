package com.ajmarroquin.actuallight.core

import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * When the one nightly sync is due. The Light SDK can only repeat a job every so often, not start
 * it at a set time, so each run works out from the phone's own clock how long to wait for the next
 * one. That also puts it right again after a time zone or daylight saving change.
 */
object NightlySync {
    private val START: LocalTime = LocalTime.of(4, 0)

    /** A night missed (phone off, server away) is tried again until this time, then left alone. */
    private val GIVE_UP: LocalTime = LocalTime.of(10, 0)

    private val RETRY: Duration = Duration.ofHours(1)

    /** The shortest wait Android allows between runs of a repeating job. */
    private val SHORTEST: Duration = Duration.ofMinutes(15)

    /** True in the early morning when nothing has synced since 4am. */
    fun isDue(now: ZonedDateTime, lastSyncMillis: Long): Boolean {
        val time = now.toLocalTime()
        if (time < START || time >= GIVE_UP) return false
        val start = now.with(START).toInstant().toEpochMilli()
        // A last sync in the future means the clock was changed, so it says nothing.
        return lastSyncMillis < start || lastSyncMillis > now.toInstant().toEpochMilli()
    }

    /** How long until the job should run again: 4am, or an hour when [retry] is worth it. */
    fun untilNext(now: ZonedDateTime, retry: Boolean = false): Duration {
        if (retry && now.plus(RETRY).let { it.toLocalDate() == now.toLocalDate() && it.toLocalTime() < GIVE_UP }) {
            return RETRY
        }
        val today = now.with(START)
        val next = if (today.isAfter(now)) today else now.plusDays(1).with(START)
        return maxOf(Duration.between(now, next), SHORTEST)
    }
}
