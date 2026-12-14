package com.ajmarroquin.actuallight.core

import java.time.LocalDate

/** Months are ints like 202612 and days are ints like 20261214, as in Actual's database. */
object Months {
    fun of(date: LocalDate) = date.year * 100 + date.monthValue

    fun day(date: LocalDate) = date.year * 10000 + date.monthValue * 100 + date.dayOfMonth

    fun prev(m: Int) = if (m % 100 == 1) (m / 100 - 1) * 100 + 12 else m - 1

    fun next(m: Int) = if (m % 100 == 12) (m / 100 + 1) * 100 + 1 else m + 1

    fun minus(m: Int, n: Int): Int {
        var r = m
        repeat(n) { r = prev(r) }
        return r
    }
}
