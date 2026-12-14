// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** F-LIB-16 time buckets. Text is produced by the UI from string resources with placeholders. */
sealed interface RelativeTime {
    data object Never : RelativeTime
    data object JustNow : RelativeTime
    data class Minutes(val n: Long) : RelativeTime
    data class Hours(val n: Long) : RelativeTime
    data object Yesterday : RelativeTime
    data class Days(val n: Long) : RelativeTime
    data class Date(val date: LocalDate) : RelativeTime

    companion object {
        fun of(thenMillis: Long?, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): RelativeTime {
            if (thenMillis == null) return Never
            val diff = nowMillis - thenMillis
            if (diff < 60_000) return JustNow
            if (diff < 3_600_000) return Minutes(diff / 60_000)
            val thenDate = Instant.ofEpochMilli(thenMillis).atZone(zone).toLocalDate()
            val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
            val days = ChronoUnit.DAYS.between(thenDate, today)
            if (days == 0L) return Hours(diff / 3_600_000)
            if (days == 1L) return Yesterday
            if (days in 2..6) return Days(days)
            return Date(thenDate)
        }
    }
}
