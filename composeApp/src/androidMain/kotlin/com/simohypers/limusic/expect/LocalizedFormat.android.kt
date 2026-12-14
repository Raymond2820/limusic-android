package com.simohypers.limusic.expect

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.datetime.LocalDate

private fun LocalDate.toJava() = java.time.LocalDate.of(year, month.ordinal + 1, day)

actual fun formatLocalDate(
    date: LocalDate,
    style: DateStyle,
): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.valueOf(style.name)).format(date.toJava())

actual fun formatMonthYear(date: LocalDate): String = DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault()).format(date.toJava())

actual fun formatLocalTime(
    hour: Int,
    minute: Int,
): String = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(LocalTime.of(hour, minute))

actual fun weekdayName(
    isoDay: Int,
    full: Boolean,
): String = DayOfWeek.of(isoDay).getDisplayName(if (full) TextStyle.FULL else TextStyle.SHORT, Locale.getDefault())

actual fun monthName(month: Int): String = Month.of(month).getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault())

actual fun formatGrouped(n: Long): String = "%,d".format(n)

actual fun formatDecimal(
    value: Double,
    digits: Int,
): String = "%.${digits}f".format(value)
