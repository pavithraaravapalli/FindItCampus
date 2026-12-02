package com.lpu.finditcampus.core.common

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object ReportedDateUtils {

    /**
     * Converts a local epoch millisecond timestamp (stored in Firestore/Room as `reportedDate`)
     * into UTC midnight milliseconds expected by Material 3 DatePicker without shifting the calendar day.
     */
    fun localEpochToUtcPickerMillis(
        localMillis: Long,
        localTimeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val localCal = Calendar.getInstance(localTimeZone).apply {
            timeInMillis = localMillis
        }
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(
                localCal.get(Calendar.YEAR),
                localCal.get(Calendar.MONTH),
                localCal.get(Calendar.DAY_OF_MONTH),
                0,
                0,
                0
            )
            set(Calendar.MILLISECOND, 0)
        }
        return utcCal.timeInMillis
    }

    /**
     * Converts a Material 3 DatePicker UTC midnight selection into local noon (12:00:00.000)
     * on the exact same calendar day so local date formatting and day-range filters stay consistent.
     */
    fun utcPickerMillisToLocalDayMillis(
        utcPickerMillis: Long,
        localTimeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = utcPickerMillis
        }
        val localCal = Calendar.getInstance(localTimeZone).apply {
            clear()
            set(
                utcCal.get(Calendar.YEAR),
                utcCal.get(Calendar.MONTH),
                utcCal.get(Calendar.DAY_OF_MONTH),
                12,
                0,
                0
            )
            set(Calendar.MILLISECOND, 0)
        }
        return localCal.timeInMillis
    }

    fun formatReportedDate(
        epochMillis: Long,
        pattern: String = "dd MMM yyyy",
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val formatter = SimpleDateFormat(pattern, locale).apply {
            this.timeZone = timeZone
        }
        return formatter.format(Date(epochMillis))
    }
}
