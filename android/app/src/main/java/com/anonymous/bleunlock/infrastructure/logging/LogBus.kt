package com.anonymous.bleunlock.infrastructure.logging

import android.util.Log
import com.anonymous.bleunlock.domain.interfaces.Logger
import com.anonymous.bleunlock.domain.models.LogEntry
import com.anonymous.bleunlock.domain.models.LogLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

private val TIME_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
}

/**
 * In-memory log bus (pub/sub): notifies subscribers (the on-device log file)
 * in real time and mirrors each line to logcat.
 */
class LogBus : Logger {

    private val nextId = AtomicLong(1)

    private val _lines = MutableSharedFlow<LogEntry>(extraBufferCapacity = 512)
    val lines: SharedFlow<LogEntry> = _lines

    override fun info(message: String) = log(LogLevel.INFO, message)
    override fun cmd(message: String) = log(LogLevel.CMD, message)
    override fun ok(message: String) = log(LogLevel.OK, message)
    override fun warn(message: String) = log(LogLevel.WARN, message)
    override fun error(message: String) = log(LogLevel.ERROR, message)

    private fun log(level: LogLevel, message: String) {
        val entry = LogEntry(
            id = nextId.getAndIncrement(),
            timestamp = TIME_FORMAT.get()!!.format(Date()),
            level = level,
            message = message,
        )
        _lines.tryEmit(entry)
        Log.println(priority(level), "Dogasur", "[${entry.timestamp}] [$level] $message")
    }

    private fun priority(level: LogLevel): Int = when (level) {
        LogLevel.INFO, LogLevel.CMD -> Log.INFO
        LogLevel.OK -> Log.INFO
        LogLevel.WARN -> Log.WARN
        LogLevel.ERROR -> Log.ERROR
    }
}
