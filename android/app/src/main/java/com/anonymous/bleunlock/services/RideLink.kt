package com.anonymous.bleunlock.services

import com.anonymous.bleunlock.data.protocol.YcResponse
import com.anonymous.bleunlock.data.protocol.YcSession
import com.anonymous.bleunlock.domain.interfaces.BleLink
import com.anonymous.bleunlock.domain.interfaces.BleRadio
import com.anonymous.bleunlock.domain.interfaces.Logger
import com.anonymous.bleunlock.domain.models.BleDevice
import com.anonymous.bleunlock.domain.models.BleWriteTarget
import com.anonymous.bleunlock.domain.models.BleWriteType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class BleConfig(
    val target: BleWriteTarget,
    val readCharacteristicUuid: String,
    val writeType: BleWriteType,
    val scanTimeoutMs: Long,
    val responseTimeoutMs: Long,
    val notifySetupDelayMs: Long,
)

/** Every piece of work on a link is stamped so stale-epoch callbacks are ignored. */
data class OpStamp(
    val rideID: String,
    val intentRevision: Long,
    val linkEpoch: Long,
    val operationID: Long,
)

sealed interface TransactResult {
    /** A well-formed application reply of the expected class, stamped with the operation that produced it. */
    data class Reply(val response: YcResponse, val stamp: OpStamp) : TransactResult

    /** Local rejection — the command was never submitted (no link, API refused, fenced race). Safe to retry. */
    data class Rejected(val cause: Exception) : TransactResult

    /**
     * Submitted, outcome unknown: ATT failed after submission, the reply expired,
     * or the wire can't disambiguate the reply class. For a mutating command the
     * lock may or may not have actuated — the stream is poisoned: clean session
     * boundary + status query before any further mutation.
     */
    data class Ambiguous(val cause: String) : TransactResult

    /** The dispatch fence was latched before the physical write — never sent. */
    data object Fenced : TransactResult
}

/**
 * One link epoch: the physical `BleLink`, its `YcSession` (the session key
 * evolves on handshake), and its `FrameReader`. All commands serialize on
 * `commandLock` — one outstanding application command per link.
 */
class RideLink(
    val device: BleDevice,
    val epoch: Long,
    private val gatt: BleLink,
    val session: YcSession,
    private val config: BleConfig,
    private val logger: Logger,
) {
    val reader = FrameReader(logger, session::isValidResponseFrame)
    private val commandLock = Mutex()

    var onDropped: ((reason: String) -> Unit)?
        get() = gatt.onDropped
        set(value) {
            gatt.onDropped = value
        }

    suspend fun subscribe() {
        gatt.enableNotifications(config.target.serviceUuid, config.readCharacteristicUuid) { bytes ->
            reader.push(bytes)
        }
    }

    /**
     * One request/reply exchange. The expected reply is armed BEFORE the write
     * is submitted; ATT completion and the application reply have separate
     * deadlines; the fence is rechecked at the point of GATT submission (after
     * arming, immediately before the write), and the waiter is removed on every
     * exit. The exchange serializes on `commandLock`, so a submitted exchange
     * always drains under its own identity before another write is admitted.
     */
    suspend fun transact(
        payload: ByteArray,
        mutating: Boolean,
        replyDeadlineMs: Long,
        stamp: OpStamp,
        expect: ReplyClass,
        fence: () -> Boolean,
    ): TransactResult {
        if (mutating && !fence()) return TransactResult.Fenced
        commandLock.withLock {
            reader.flush()
            val frame = session.buildCommand(payload)
            logger.cmd("BLE: transact ${device.id} op=${stamp.operationID} write ${frame.size} bytes, reply deadline ${replyDeadlineMs}ms")
            val ticket = reader.arm()
            // The fence is rechecked HERE — at the point of GATT submission.
            if (mutating && !fence()) {
                ticket.cancel()
                return TransactResult.Fenced
            }
            val started = System.currentTimeMillis()
            try {
                gatt.write(
                    config.target.serviceUuid,
                    config.target.characteristicUuid,
                    frame,
                    config.writeType == BleWriteType.WITH_RESPONSE,
                )
            } catch (error: com.anonymous.bleunlock.data.ble.BleWriteRejectedException) {
                ticket.cancel()
                return TransactResult.Rejected(error)
            } catch (error: com.anonymous.bleunlock.data.ble.BleWriteAmbiguousException) {
                ticket.cancel()
                return TransactResult.Ambiguous("ATT outcome unknown (${error.message})")
            } catch (error: Exception) {
                ticket.cancel()
                return TransactResult.Rejected(error as? Exception ?: Exception(error))
            }
            val responseFrame = try {
                ticket.await(replyDeadlineMs)
            } catch (error: FrameTimeoutException) {
                // Submitted, reply unknown. A late reply drains as unsolicited, never as the next reply.
                return TransactResult.Ambiguous("reply expired after ${replyDeadlineMs}ms")
            }
            return try {
                val parsed = session.parseResponse(responseFrame)
                if (!classMatches(expect, parsed.packetType)) {
                    // The wire can't disambiguate this exchange — treat as ambiguous.
                    return TransactResult.Ambiguous("unexpected reply class 0x${parsed.packetType.toString(16)} (expected $expect)")
                }
                logger.ok("BLE: transact ${device.id} op=${stamp.operationID} response ${responseFrame.size} bytes in ${System.currentTimeMillis() - started}ms")
                TransactResult.Reply(parsed, stamp)
            } catch (error: Exception) {
                TransactResult.Ambiguous("malformed reply (${error.message})")
            }
        }
    }

    fun close(reason: String) = gatt.close(reason)
}

private fun classMatches(expect: ReplyClass, packetType: Int): Boolean = when (expect) {
    ReplyClass.ANY -> true
    ReplyClass.SESSION -> packetType == com.anonymous.bleunlock.data.protocol.Yc.PACKET_TYPE_GET_SESSION_KEY
    ReplyClass.CONTROL -> packetType == com.anonymous.bleunlock.data.protocol.Yc.PACKET_TYPE_CONTROL_COMMAND
    ReplyClass.STATUS ->
        packetType == com.anonymous.bleunlock.data.protocol.Yc.PACKET_TYPE_GET_STATUS_4 ||
            packetType == com.anonymous.bleunlock.data.protocol.Yc.PACKET_TYPE_GET_STATUS_12
}
