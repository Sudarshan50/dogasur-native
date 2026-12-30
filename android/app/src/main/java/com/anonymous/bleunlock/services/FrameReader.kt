package com.anonymous.bleunlock.services

import com.anonymous.bleunlock.data.crypto.toHex
import com.anonymous.bleunlock.data.protocol.Yc
import com.anonymous.bleunlock.domain.interfaces.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

private const val MAX_FRAME_BYTES = 1024

/** The expected application-reply class, verified post-parse by the caller (the reader cannot decrypt). */
enum class ReplyClass { ANY, SESSION, CONTROL, STATUS }

/**
 * Buffers BLE notifications until a complete "YB…ED" frame arrives.
 *
 * Queue semantics (decision 3 / findings 7+13): the expected reply is armed
 * BEFORE the write; a frame that arrives with no waiter armed is unsolicited —
 * it is routed to `onUnsolicited`, never mistaken for the next command's reply.
 * Candidates are boundary-checked with the session's CRC validator (wired in by
 * the owner), the byte buffer is bounded, and waiters are removed on every exit.
 *
 * All state is guarded by `lock`; callbacks arrive on GATT binder threads while
 * waiters suspend on coroutine dispatchers.
 */
class FrameReader(
    private val logger: Logger? = null,
    private val validate: ((candidate: ByteArray) -> Boolean)? = null,
) {
    private val lock = Any()
    private val buffer = ArrayList<Byte>()
    private val waiters = ArrayDeque<CompletableDeferred<ByteArray>>()

    /** Unsolicited frames (no waiter armed) are routed here, never queued as a future reply. */
    var onUnsolicited: ((frame: ByteArray) -> Unit)? = null

    /** A pre-installed expected reply. Awaited with the application-reply deadline. */
    inner class ArmTicket internal constructor(
        private val deferred: CompletableDeferred<ByteArray>,
    ) {
        suspend fun await(timeoutMs: Long): ByteArray {
            try {
                return withTimeout(timeoutMs) { deferred.await() }
            } catch (error: TimeoutCancellationException) {
                cancel()
                synchronized(lock) {
                    val message = "BLE response timeout after ${timeoutMs}ms (buffer=${buffer.size} bytes)"
                    logger?.error(message)
                    throw FrameTimeoutException(message)
                }
            }
        }

        fun cancel() {
            synchronized(lock) {
                waiters.remove(deferred)
                deferred.cancel()
            }
        }
    }

    fun push(bytes: ByteArray) {
        synchronized(lock) {
            for (byte in bytes) buffer.add(byte)
            drain()
        }
    }

    /** Drops buffered bytes, so stale wire data is not treated as this command's response. */
    fun flush() {
        synchronized(lock) {
            if (buffer.isNotEmpty()) {
                logger?.warn("BLE: reader dropping ${buffer.size} buffered byte(s)")
                buffer.clear()
            }
        }
    }

    /** Installs the expected reply BEFORE the write is submitted. */
    fun arm(): ArmTicket {
        val deferred = CompletableDeferred<ByteArray>()
        val ticket = ArmTicket(deferred)
        synchronized(lock) {
            waiters.addLast(deferred)
            drain()
        }
        return ticket
    }

    /** Immediately completes any pending waiters exceptionally (e.g. when Stop interrupts a renewal). */
    fun abort(reason: String) {
        synchronized(lock) {
            if (waiters.isEmpty()) return
            logger?.warn("BLE: aborting ${waiters.size} pending frame waiter(s) ($reason)")
            while (waiters.isNotEmpty()) {
                waiters.removeFirst().completeExceptionally(FrameAbortedException(reason))
            }
        }
    }

    /** Caller must hold `lock`. */
    private fun drain() {
        while (true) {
            val start = indexOf(Yc.MSG_START_RESPONSE, 0)
            if (start == -1) {
                // Bound unframed bytes: nothing here can ever become a frame.
                if (buffer.size > MAX_FRAME_BYTES) {
                    logger?.warn("BLE: reader dropping ${buffer.size} unframed byte(s)")
                    buffer.clear()
                }
                return
            }
            if (start > 0) {
                repeat(start) { buffer.removeAt(0) }
            }
            var searchFrom = Yc.MSG_START_RESPONSE.size
            var matchedEnd = -1
            while (searchFrom <= buffer.size - Yc.MSG_END.size) {
                val end = indexOf(Yc.MSG_END, searchFrom)
                if (end == -1) break
                val candidate = slice(0, end + Yc.MSG_END.size)
                if (validate == null || validate(candidate)) {
                    matchedEnd = end
                    break
                }
                searchFrom = end + 1
            }
            if (matchedEnd == -1) {
                if (buffer.size > MAX_FRAME_BYTES) {
                    // No valid end in sight: drop the header and keep scanning.
                    repeat(Yc.MSG_START_RESPONSE.size) { buffer.removeAt(0) }
                    continue
                }
                return
            }
            // Discard through the absolute matched end — never re-scan consumed bytes.
            val frame = slice(0, matchedEnd + Yc.MSG_END.size)
            repeat(matchedEnd + Yc.MSG_END.size) { buffer.removeAt(0) }
            val waiter = waiters.removeFirstOrNull()
            if (waiter != null) {
                logger?.cmd("BLE: frame ${frame.toHex()} (${frame.size} bytes) delivered to waiter")
                waiter.complete(frame)
            } else {
                logger?.info("BLE: unsolicited frame (${frame.size} bytes) — routed separately")
                onUnsolicited?.invoke(frame)
            }
        }
    }

    /** Caller must hold `lock`. */
    private fun indexOf(needle: ByteArray, from: Int): Int {
        var i = from
        outer@ while (i <= buffer.size - needle.size) {
            for (j in needle.indices) {
                if (buffer[i + j] != needle[j]) {
                    i += 1
                    continue@outer
                }
            }
            return i
        }
        return -1
    }

    /** Caller must hold `lock`. */
    private fun slice(start: Int, end: Int): ByteArray {
        val out = ByteArray(end - start)
        for (i in start until end) out[i - start] = buffer[i]
        return out
    }
}

class FrameTimeoutException(message: String) : Exception(message)
class FrameAbortedException(reason: String) : Exception(reason)
