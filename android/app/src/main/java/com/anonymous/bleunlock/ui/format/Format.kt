package com.anonymous.bleunlock.ui.format

import com.anonymous.bleunlock.domain.models.RideLog
import com.anonymous.bleunlock.domain.models.RideRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.round

/** Stopwatch style: 04:09, then 1:02:09 with zero-padded hours. */
fun formatElapsed(ms: Long): String {
    val total = max(0L, ms / 1000)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}

/** 45s, 35m, 1h 05m. */
fun formatDuration(ms: Long): String {
    val seconds = max(0L, ms / 1000)
    if (seconds < 60) return "${seconds}s"
    val minutes = seconds / 60
    if (minutes < 60) return "${minutes}m"
    return "${minutes / 60}h %02dm".format(minutes % 60)
}

fun formatClock(iso: String): String =
    try {
        val instant = java.time.Instant.parse(iso)
        SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(instant.toEpochMilli()))
    } catch (_: Exception) {
        iso
    }

fun parseIsoMs(iso: String): Long =
    try {
        java.time.Instant.parse(iso).toEpochMilli()
    } catch (_: Exception) {
        0L
    }

fun rideMs(ride: RideRecord, now: Long): Long {
    val end = if (ride.endedAt != null) parseIsoMs(ride.endedAt) else now
    return max(0L, end - parseIsoMs(ride.startedAt))
}

class RideTotals(val riding: Int, val ridesToday: Int, val timeTodayMs: Long)

private fun startOfDay(ms: Long): Long {
    val day = Date(ms)
    day.hours = 0
    day.minutes = 0
    day.seconds = 0
    @Suppress("DEPRECATION")
    return Date(day.year, day.month, day.date).time
}

fun totals(log: RideLog, now: Long): RideTotals {
    val today = startOfDay(now)
    val rides = log.active + log.history
    val activeToday = rides.filter { ride ->
        val start = parseIsoMs(ride.startedAt)
        val end = if (ride.endedAt != null) parseIsoMs(ride.endedAt) else now
        start <= now && end >= today
    }
    return RideTotals(
        riding = log.active.size,
        ridesToday = activeToday.size,
        timeTodayMs = activeToday.sumOf { ride ->
            val start = parseIsoMs(ride.startedAt)
            val end = if (ride.endedAt != null) parseIsoMs(ride.endedAt) else now
            max(0L, minOf(end, now) - maxOf(start, today))
        },
    )
}

class RideDay(val key: Long, val label: String, val rides: List<RideRecord>, val totalMs: Long)

/** Finished rides, newest first, grouped by the day they started. */
fun groupByDay(rides: List<RideRecord>, now: Long): List<RideDay> {
    val sorted = rides.sortedByDescending { parseIsoMs(it.startedAt) }
    val days = ArrayList<RideDay>()
    for (ride in sorted) {
        val started = parseIsoMs(ride.startedAt)
        val key = startOfDay(started)
        val last = days.lastOrNull()
        if (last == null || last.key != key) {
            days.add(RideDay(key, dayLabel(started, now), listOf(ride), rideMs(ride, now)))
        } else {
            days[days.size - 1] = RideDay(key, last.label, last.rides + ride, last.totalMs + rideMs(ride, now))
        }
    }
    return days
}

private fun dayLabel(ms: Long, now: Long): String {
    val day = startOfDay(ms)
    val today = startOfDay(now)
    if (day == today) return "Today"
    if (day == startOfDay(today - 86_400_000L)) return "Yesterday"
    val sameYear = run {
        val a = Date(day)
        val b = Date(today)
        @Suppress("DEPRECATION")
        a.year == b.year
    }
    val pattern = if (sameYear) "EEE, d MMM" else "EEE, d MMM yyyy"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(day))
}

fun signalLevel(rssi: Int?): Int = when {
    rssi == null -> 0
    rssi >= -60 -> 4
    rssi >= -75 -> 3
    rssi >= -85 -> 2
    else -> 1
}

fun signalLabel(rssi: Int?): String = when {
    rssi == null -> "Signal unknown"
    rssi >= -60 -> "Strong signal"
    rssi >= -75 -> "Fair signal"
    else -> "Weak signal"
}

fun groupThousands(value: Long): String =
    value.toString().replace(Regex("\\B(?=(\\d{3})+(?!\\d))"), ",")

fun formatPercent(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else "%.1f".format(value)

fun round1(value: Double): Double = round(value * 10) / 10

private val PLAIN_ERRORS = mapOf(
    "No Dogasur found nearby" to "No Dogasur found nearby. Move closer and scan again.",
    "Bluetooth permission denied" to "Allow Bluetooth for Dogasur in Settings, then try again.",
)

/** Bluetooth and protocol errors carry technical detail for the logs; riders get `fallback` instead. */
fun plainBleError(caught: Throwable, fallback: String): String =
    PLAIN_ERRORS[caught.message] ?: fallback
