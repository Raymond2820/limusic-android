package com.simohypers.limusic.expect

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterFullStyle
import platform.Foundation.NSDateFormatterLongStyle
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.dateWithTimeIntervalSince1970
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
private fun nsDate(dateTime: LocalDateTime): NSDate =
    NSDate.dateWithTimeIntervalSince1970(dateTime.toInstant(TimeZone.currentSystemDefault()).epochSeconds.toDouble())

private fun nsDate(date: LocalDate): NSDate = nsDate(LocalDateTime(date.year, date.month, date.day, 12, 0))

actual fun formatLocalDate(
    date: LocalDate,
    style: DateStyle,
): String =
    NSDateFormatter()
        .apply {
            dateStyle =
                when (style) {
                    DateStyle.SHORT -> NSDateFormatterShortStyle
                    DateStyle.MEDIUM -> NSDateFormatterMediumStyle
                    DateStyle.LONG -> NSDateFormatterLongStyle
                    DateStyle.FULL -> NSDateFormatterFullStyle
                }
            timeStyle = NSDateFormatterNoStyle
        }.stringFromDate(nsDate(date))

actual fun formatMonthYear(date: LocalDate): String =
    NSDateFormatter().apply { setLocalizedDateFormatFromTemplate("MMMMyyyy") }.stringFromDate(nsDate(date))

actual fun formatLocalTime(
    hour: Int,
    minute: Int,
): String =
    NSDateFormatter()
        .apply {
            dateStyle = NSDateFormatterNoStyle
            timeStyle = NSDateFormatterShortStyle
        }.stringFromDate(nsDate(LocalDateTime(2000, 1, 1, hour, minute)))

actual fun weekdayName(
    isoDay: Int,
    full: Boolean,
): String {
    val f = NSDateFormatter()
    // Foundation's symbols start on Sunday.
    val symbols = if (full) f.standaloneWeekdaySymbols else f.shortStandaloneWeekdaySymbols
    return symbols[isoDay % 7] as String
}

actual fun monthName(month: Int): String = NSDateFormatter().standaloneMonthSymbols[month - 1] as String

actual fun formatGrouped(n: Long): String =
    NSNumberFormatter()
        .apply {
            numberStyle = NSNumberFormatterDecimalStyle
            usesGroupingSeparator = true
        }.stringFromNumber(NSNumber(longLong = n)) ?: n.toString()

actual fun formatDecimal(
    value: Double,
    digits: Int,
): String =
    NSNumberFormatter()
        .apply {
            numberStyle = NSNumberFormatterDecimalStyle
            usesGroupingSeparator = false
            minimumFractionDigits = digits.toULong()
            maximumFractionDigits = digits.toULong()
        }.stringFromNumber(NSNumber(double = value)) ?: value.toString()
