package com.anonymous.bleunlock.infrastructure.logging

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.anonymous.bleunlock.domain.interfaces.Logger
import com.anonymous.bleunlock.domain.models.LogEntry
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val FILE_NAME = "unlock-log.txt"
private const val MAX_BYTES = 64L * 1024 * 1024
private const val TRIM_KEEP_BYTES = 32L * 1024 * 1024
private const val TRIM_CHUNK_BYTES = 1024 * 1024

private val DAY_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
}

/**
 * Appends every log line to a text file in filesDir. "Share logs" sends the file
 * through the system share sheet via FileProvider (streaming the URI, so the
 * contents never cross the binder as inline text).
 */
class FileLogStore(
    private val context: Context,
    logger: Logger,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val file = File(context.filesDir, FILE_NAME)
    private val queue = Channel<LogEntry>(capacity = 2048)
    private val writeLock = Mutex()

    init {
        scope.launch {
            for (entry in queue) {
                appendLine(entry)
            }
        }
        scope.launch {
            (logger as? LogBus)?.lines?.collect { offer(it) }
        }
    }

    /** Persists one log line. Never throws. */
    fun offer(entry: LogEntry) {
        queue.trySend(entry)
    }

    private suspend fun appendLine(entry: LogEntry) {
        writeLock.withLock {
            try {
                val line = "${DAY_FORMAT.get()!!.format(Date())} ${entry.timestamp} ${entry.level.name} ${entry.message}\n"
                file.appendBytes(line.toByteArray(Charsets.UTF_8))
                trimIfNeeded()
            } catch (_: Exception) {
            }
        }
    }

    /** Keeps the newest TRIM_KEEP_BYTES, copying the tail chunk-by-chunk so a huge file never loads into memory. */
    private fun trimIfNeeded() {
        val size = file.length()
        if (size <= MAX_BYTES) return
        val temp = File(context.cacheDir, "$FILE_NAME.trim")
        try {
            RandomAccessFile(file, "r").use { source ->
                temp.outputStream().use { out ->
                    var offset = maxOf(0L, size - TRIM_KEEP_BYTES)
                    var skippedPartialLine = false
                    val chunk = ByteArray(TRIM_CHUNK_BYTES)
                    while (offset < size) {
                        source.seek(offset)
                        val read = source.read(chunk, 0, minOf(TRIM_CHUNK_BYTES.toLong(), size - offset).toInt())
                        if (read <= 0) break
                        if (!skippedPartialLine) {
                            var newline = -1
                            for (i in 0 until read) {
                                if (chunk[i] == '\n'.code.toByte()) {
                                    newline = i
                                    break
                                }
                            }
                            if (newline == -1) {
                                offset += read
                                continue
                            }
                            out.write(chunk, newline + 1, read - newline - 1)
                            skippedPartialLine = true
                        } else {
                            out.write(chunk, 0, read)
                        }
                        offset += read
                    }
                }
            }
            if (file.delete()) {
                temp.renameTo(file)
            }
        } catch (_: Exception) {
            temp.delete()
        }
    }

    /** Opens the system share sheet with the saved log FILE. Dismissing the sheet is not an error. */
    fun share(): Boolean {
        if (!file.exists() || file.length() == 0L) return false
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Dogasur unlock logs")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "Unlock logs").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
        return true
    }

    fun hasLogs(): Boolean = file.exists() && file.length() > 0L
}
