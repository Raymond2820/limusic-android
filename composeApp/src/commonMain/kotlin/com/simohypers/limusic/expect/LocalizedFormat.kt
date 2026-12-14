package com.simohypers.limusic.expect

import kotlinx.datetime.LocalDate

// Locale-aware number and date formatting. java.time / String.format on Android, Foundation on iOS.

enum class DateStyle { SHORT, MEDIUM, LONG, FULL }

/** [date] in the user's locale, e.g. "Dec 14, 2026" for [DateStyle.MEDIUM]. */
expect fun formatLocalDate(
    date: LocalDate,
    style: DateStyle,
): String

/** Month and year in the user's locale, e.g. "December 2026". */
expect fun formatMonthYear(date: LocalDate): String

/** A clock time in the user's locale's short style, e.g. "3:00 PM" or "15:00". */
expect fun formatLocalTime(
    hour: Int,
    minute: Int,
): String

/** The weekday's name, [isoDay] 1 = Monday .. 7 = Sunday, full ("Monday") or short ("Mon"). */
expect fun weekdayName(
    isoDay: Int,
    full: Boolean,
): String

/** The month's standalone full name, [month] 1..12. */
expect fun monthName(month: Int): String

/** [n] with the locale's grouping separators, like `"%,d"`. */
expect fun formatGrouped(n: Long): String

/** [value] with exactly [digits] decimals in the user's locale, like `"%.1f"`. */
expect fun formatDecimal(
    value: Double,
    digits: Int,
): String
