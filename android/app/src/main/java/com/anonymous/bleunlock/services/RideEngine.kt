package com.anonymous.bleunlock.services

import android.os.SystemClock
import com.anonymous.bleunlock.data.ble.BleException
import com.anonymous.bleunlock.data.crypto.toHex
import com.anonymous.bleunlock.data.protocol.CryptoMode
import com.anonymous.bleunlock.data.protocol.Yc
import com.anonymous.bleunlock.data.protocol.YcResponse
import com.anonymous.bleunlock.data.protocol.YcSession
import com.anonymous.bleunlock.domain.interfaces.BleRadio
import com.anonymous.bleunlock.domain.interfaces.ConnectPhase
import com.anonymous.bleunlock.domain.interfaces.Logger
import com.anonymous.bleunlock.domain.models.ActiveRide
import com.anonymous.bleunlock.domain.models.BleDevice
import com.anonymous.bleunlock.domain.models.LockNotice
import com.anonymous.bleunlock.domain.models.UnlockResult
import com.anonymous.bleunlock.domain.models.VehicleTelemetry
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val SETTLE_VERIFY_MS = 12_000L
private const val SETTLE_POLL_MS = 1_000L
private const val STATUS_TIMEOUT_MS = 4_000L

/** Bounded stop: installed link, then bounded fresh attempts with short backoffs. */
private val STOP_RETRY_DELAYS_MS = longArrayOf(0, 1_000, 2_000)

/** Reconnect policy (finding 12): one outstanding attempt, exponential backoff with jitter, bounded per recovery episode. */
private const val RECONNECT_BASE_MS = 1_000L
private const val RECONNECT_CAP_MS = 30_000L
private const val RECONNECT_MAX_ATTEMPTS_PER_EPISODE = 6

/** Drift recovery: ≤2 verify loops per episode; repeated episodes are actionable. */
private const val DRIFT_MAX_LOOPS = 2
private const val DRIFT_MAX_EPISODES = 2

private class CommandFencedException : Exception("Command superseded by a higher intent")
private class StreamPoisonedException(message: String) : Exception(message)

private fun ycLabel(value: String?): String? =
    if (value != null && Regex("^YC[0-9A-F]{12}$", RegexOption.IGNORE_CASE).matches(value)) value else null

private fun macForNonce(device: BleDevice): String {
    val match = Regex("^YC([0-9A-F]{12})$", RegexOption.IGNORE_CASE).find(device.name ?: "")
    return match?.groupValues?.get(1) ?: device.id
}

private fun describeDevice(device: BleDevice): String =
    "${device.name ?: "unnamed"} id=${device.id} rssi=${device.rssi ?: "n/a"}"

private fun isPermanentFailure(error: Exception): Boolean =
    error.message?.contains("Unknown device") == true

/**
 * The single ride engine (decision 2, findings 1–18): the serialized coroutine
 * event consumer is the SOLE owner of state transitions and journal commits.
 * Workers perform GATT exchanges and return STAMPED outcomes; the consumer
 * applies an outcome only when ride/revision/epoch/operation still match, and
 * workers close only links they own. UI, notification, and reporting never
 * touch a GATT object.
 */
class RideEngine(
    private val scope: CoroutineScope,
    private val radio: BleRadio,
    private val config: BleConfig,
    private val journal: IntentJournal,
    private val outbox: ReportOutbox,
    private val logger: Logger,
) {
    enum class State { IDLE, SCANNING, CONNECTING, DISCOVERING, HANDSHAKING, COMMANDED, HELD, RECONNECTING, STOPPING, CLOSED }

    sealed interface StartOutcome {
        data class Success(val link: RideLink) : StartOutcome
        data class Failure(val error: Exception, val fenced: Boolean) : StartOutcome
    }

    sealed interface ReconnectOutcome {
        data class Verified(val link: RideLink) : ReconnectOutcome
        data class Transient(val reason: String) : ReconnectOutcome
        data class Permanent(val reason: String) : ReconnectOutcome
        data object BluetoothOff : ReconnectOutcome
        data object Unauthorized : ReconnectOutcome
    }

    sealed interface EngineEvent {
        data class Start(val device: BleDevice, val result: CompletableDeferred<UnlockResult>) : EngineEvent
        data class Stop(val result: CompletableDeferred<UnlockResult>, val expectedRideID: String? = null) : EngineEvent
        data class EndRemotely(val rideID: String, val result: CompletableDeferred<Unit>) : EngineEvent
        data class Drop(val result: CompletableDeferred<Unit>) : EngineEvent
        data class Fleet(val device: BleDevice, val unlock: Boolean, val result: CompletableDeferred<UnlockResult>) : EngineEvent
        data class LinkDropped(val epoch: Long, val reason: String) : EngineEvent
        data class Deadline(val kind: DeadlineKind, val stamp: Long) : EngineEvent
        data class OpProgress(val stamp: OpStamp, val state: State) : EngineEvent
        data class OpFinished(val kind: OpKind) : EngineEvent
        data class StartDone(val stamp: OpStamp, val startIntent: IntentJournal.Intent, val outcome: StartOutcome) : EngineEvent
        data class StopDone(val stamp: OpStamp, val reportStop: Boolean, val bestEffort: Boolean, val openedLink: RideLink?, val verified: Boolean, val error: String?) : EngineEvent
        data class ReconnectDone(val stamp: OpStamp, val episode: Long, val outcome: ReconnectOutcome) : EngineEvent
        data class OpFailed(val stamp: OpStamp, val kind: OpKind, val error: String, val poisoned: Boolean) : EngineEvent
        data class TelemetryEvidence(val stamp: OpStamp, val telemetry: VehicleTelemetry) : EngineEvent
        data class UnsolicitedFrame(val epoch: Long, val frame: ByteArray) : EngineEvent
        data class ReconnectTick(val episode: Long) : EngineEvent
    }

    enum class OpKind { RENEWAL, TELEMETRY, DRIFT }

    private val events = Channel<EngineEvent>(Channel.UNLIMITED)

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state

    private val _ride = MutableStateFlow<ActiveRide?>(null)
    val ride: StateFlow<ActiveRide?> = _ride

    private val _notice = MutableStateFlow<LockNotice?>(null)
    val notice: StateFlow<LockNotice?> = _notice

    private val _actionableError = MutableStateFlow<String?>(null)
    val actionableError: StateFlow<String?> = _actionableError

    private val _reconnecting = MutableStateFlow(false)
    /** True only while an actual reconnect attempt is in flight (never while parked). */
    val reconnecting: StateFlow<Boolean> = _reconnecting

    private val _linkLive = MutableStateFlow(false)
    val linkLive: StateFlow<Boolean> = _linkLive

    /** "Stop pending, retry available" — a durable STOPPING intent with no attempt running (finding 8). */
    private val _stopPending = MutableStateFlow(false)
    val stopPending: StateFlow<Boolean> = _stopPending

    val observations = ObservationBuffer()

    private val scheduler = HoldScheduler(scope, logger) { kind, stamp ->
        submit(EngineEvent.Deadline(kind, stamp))
    }

    /** The installed current link — only the consumer installs or releases it. */
    @Volatile private var link: RideLink? = null
    private val epochCounter = AtomicLong(0)
    @Volatile private var linkEpoch = 0L
    @Volatile private var intentRevision = 0L
    /** The dispatch fence (decision 4): latched the instant STOP arrives, before the higher revision commits. */
    @Volatile private var stopFence = false
    private val operationCounter = AtomicLong(0)
    private var currentOp: Job? = null
    private var startJob: Job? = null
    private var stopJob: Job? = null
    private val stopLock = Any()
    private var stopCallers = ArrayList<CompletableDeferred<UnlockResult>>()
    private var reconnectJob: Job? = null
    private var reconnectTimer: Job? = null
    private var btWatcher: Job? = null
    private var reconnectAttempt = 0
    private var reconnectEpisode = 0L
    private var reconnectNotBefore = 0L
    private var linkUpMonotonic = 0L
    private var driftEpisodes = 0
    private var freshnessJob: Job? = null
    private var fleetJob: Job? = null
    private var pendingRenewal = false
    private var pendingDrift: OpStamp? = null
    private var pendingDriftTelemetry: VehicleTelemetry? = null
    /** Restored HOLDING rides are pending-reconciliation: no holding mutation before current authorization (finding 5). */
    @Volatile private var needsAuthorization = false

    // ------------------------------------------------------------------ API

    fun start() {
        outbox.onEndedRemotely = { rideID ->
            val result = CompletableDeferred<Unit>()
            submit(EngineEvent.EndRemotely(rideID, result))
        }
        outbox.start()
        scope.launch { consume() }
        restoreFromJournal()
    }

    suspend fun startRide(device: BleDevice): UnlockResult {
        val result = CompletableDeferred<UnlockResult>()
        submit(EngineEvent.Start(device, result))
        return result.await()
    }

    suspend fun stopRide(expectedRideID: String? = null): UnlockResult {
        val result = CompletableDeferred<UnlockResult>()
        submit(EngineEvent.Stop(result, expectedRideID))
        return result.await()
    }

    /** Server-only end: the bike is already off; no BLE lock command is sent. */
    suspend fun dropRide() {
        val result = CompletableDeferred<Unit>()
        submit(EngineEvent.Drop(result))
        result.await()
    }

    suspend fun fleetOp(device: BleDevice, unlock: Boolean): UnlockResult {
        val result = CompletableDeferred<UnlockResult>()
        submit(EngineEvent.Fleet(device, unlock, result))
        return result.await()
    }

    fun setAppActive(active: Boolean) {
        scheduler.setAppActive(active)
        if (active && _state.value == State.HELD) {
            submit(EngineEvent.Deadline(DeadlineKind.TELEMETRY, scheduler.currentStamp))
        }
    }

    /** Service teardown (finding 14): every untransferred link closes in finally. */
    suspend fun shutdown() {
        scheduler.stop()
        freshnessJob?.cancel()
        currentOp?.cancel()
        startJob?.cancel()
        reconnectJob?.cancel()
        reconnectTimer?.cancel()
        btWatcher?.cancel()
        stopJob?.cancel()
        fleetJob?.cancel()
        try {
            releaseInstalledLink("service destroyed")
        } finally {
            events.close()
        }
    }

    private fun submit(event: EngineEvent) {
        events.trySend(event)
    }

    // -------------------------------------------------------------- consumer

    private suspend fun consume() {
        for (event in events) {
            try {
                dispatch(event)
            } catch (error: Exception) {
                // One bad event must never kill the consumer (the engine stays alive).
                logger.error("engine: event ${event.javaClass.simpleName} failed (${error.message})")
            }
        }
    }

    private suspend fun dispatch(event: EngineEvent) {
        when (event) {
            is EngineEvent.Start -> handleStart(event.device, event.result)
            is EngineEvent.Stop -> handleStop(event.result, event.expectedRideID)
            is EngineEvent.EndRemotely -> handleEndRemotely(event.rideID, event.result)
            is EngineEvent.Drop -> handleDrop(event.result)
            is EngineEvent.Fleet -> handleFleet(event.device, event.unlock, event.result)
            is EngineEvent.LinkDropped -> handleLinkDropped(event.epoch, event.reason)
            is EngineEvent.Deadline -> handleDeadline(event.kind, event.stamp)
            is EngineEvent.OpProgress -> handleOpProgress(event.stamp, event.state)
            is EngineEvent.OpFinished -> handleOpFinished(event.kind)
            is EngineEvent.StartDone -> handleStartDone(event.stamp, event.startIntent, event.outcome)
            is EngineEvent.StopDone -> handleStopDone(event)
            is EngineEvent.ReconnectDone -> handleReconnectDone(event.stamp, event.episode, event.outcome)
            is EngineEvent.OpFailed -> handleOpFailed(event.stamp, event.kind, event.error, event.poisoned)
            is EngineEvent.TelemetryEvidence -> handleTelemetryEvidence(event.stamp, event.telemetry)
            is EngineEvent.UnsolicitedFrame -> handleUnsolicitedFrame(event.epoch, event.frame)
            is EngineEvent.ReconnectTick -> handleReconnectTick(event.episode)
        }
    }

    private fun restoreFromJournal() {
        if (journal.broken) {
            // Fail closed (finding 15): an unreadable journal is never silently replaced.
            logger.error("engine: the intent journal is unreadable — restore skipped, no ride will be assumed")
            return
        }
        val record = journal.load() ?: return
        intentRevision = record.intentRevision
        val device = BleDevice(record.deviceID, record.deviceName, null)
        _ride.value = ActiveRide(record.rideID, device, record.deviceName, record.startedAt)
        observations.beginRide(record.rideID)
        when (record.intent) {
            IntentJournal.Intent.STOPPING -> {
                // Pending STOP has precedence over everything, and stays separately recoverable (finding 5+8).
                stopFence = true
                _state.value = State.STOPPING
                updateStopPending()
                logger.warn("engine: restored a durable STOPPING intent rev=$intentRevision — pending STOP has precedence")
                dispatchStopWorker(_ride.value!!, reportStop = true, bestEffort = false)
            }
            IntentJournal.Intent.STARTING -> {
                // Died mid-start: never verified. Drive the START flow fresh (finding 6).
                logger.warn("engine: restored a durable STARTING intent rev=$intentRevision — restarting the start flow")
                val result = CompletableDeferred<UnlockResult>()
                submit(EngineEvent.Start(_ride.value!!.device, result))
            }
            IntentJournal.Intent.HOLDING -> {
                // Pending-reconciliation: authorization is required before any holding mutation (finding 5).
                needsAuthorization = true
                logger.warn("engine: restored a durable HOLDING intent rev=$intentRevision — pending reconciliation")
                startReconnect("restored HOLDING intent")
            }
        }
    }

    // -------------------------------------------------------------- helpers

    private fun stampFor(ride: ActiveRide): OpStamp =
        OpStamp(ride.rideID, intentRevision, linkEpoch, operationCounter.incrementAndGet())

    /** Rechecked at the point of GATT submission (finding 2): the committed intent must still be this op's revision. */
    private fun fenceFor(revision: Long, allowed: Set<IntentJournal.Intent>): () -> Boolean = {
        val record = journal.current
        record != null && record.intentRevision == revision && record.intent in allowed
    }

    /** Finding 1: an outcome applies only when ride/revision/intent still match at application time. */
    private fun outcomeApplies(stamp: OpStamp, intent: IntentJournal.Intent): Boolean {
        val record = journal.current
        return record != null &&
            record.rideID == stamp.rideID &&
            record.intentRevision == stamp.intentRevision &&
            record.intent == intent
    }

    private fun currentIntentIs(intent: IntentJournal.Intent, ride: ActiveRide): Boolean {
        val record = journal.current
        return record != null && record.rideID == ride.rideID && record.intent == intent && !stopFence
    }

    private fun updateStopPending() {
        val stopping = journal.current?.intent == IntentJournal.Intent.STOPPING
        _stopPending.value = stopping && stopJob?.isActive != true
    }

    /** Finding 6: entering verified HELD always goes through here — exactly one scheduler + freshness deadline. */
    private suspend fun enterHeld(ride: ActiveRide, newLink: RideLink) {
        link = newLink
        newLink.reader.onUnsolicited = { frame -> submit(EngineEvent.UnsolicitedFrame(newLink.epoch, frame)) }
        _state.value = State.HELD
        _linkLive.value = true
        scheduler.start()
        if (freshnessJob?.isActive != true) {
            freshnessJob = scope.launch {
                while (isActive) {
                    delay(1_000)
                    observations.publish()
                    _linkLive.value = link != null && _state.value == State.HELD && observations.isLive()
                }
            }
        }
    }

    private fun leaveHeldJobs() {
        scheduler.stop()
        freshnessJob?.cancel()
        freshnessJob = null
        _linkLive.value = false
    }

    private fun releaseInstalledLink(reason: String) {
        val dead = link ?: return
        link = null
        linkEpoch = epochCounter.incrementAndGet()
        logger.info("BLE: release ${describeDevice(dead.device)} epoch=${dead.epoch} reason=$reason")
        dead.reader.abort(reason)
        dead.onDropped = null
        dead.close(reason)
    }

    /** Workers allocate epoch NAMESPACE only; the consumer alone installs/releases the current link (finding 1). */
    private fun nextEpoch(transient: Boolean): Long =
        if (transient) -epochCounter.incrementAndGet() else epochCounter.incrementAndGet().also { linkEpoch = it }

    /** Opens a link: connect → subscribe → notify-settle → sSK handshake. The CALLER owns the result. */
    private suspend fun openLink(
        device: BleDevice,
        ride: ActiveRide,
        stamp: OpStamp,
        transient: Boolean = false,
        onProgress: ((State) -> Unit)? = null,
    ): RideLink {
        val gatt = radio.openConnection(device.id) { phase ->
            if (onProgress != null) {
                onProgress(
                    when (phase) {
                        ConnectPhase.CONNECTING -> State.CONNECTING
                        ConnectPhase.DISCOVERING -> State.DISCOVERING
                    },
                )
            }
        }
        val epoch = nextEpoch(transient)
        val session = YcSession(macForNonce(device), CryptoMode.WORKING)
        logger.cmd("BLE: nonce ${session.getNonce().toHex()}")
        val newLink = RideLink(device, epoch, gatt, session, config, logger)
        try {
            newLink.onDropped = { reason -> submit(EngineEvent.LinkDropped(epoch, reason)) }
            newLink.subscribe()
            if (config.notifySetupDelayMs > 0) {
                delay(config.notifySetupDelayMs)
            }
            onProgress?.invoke(State.HANDSHAKING)
            logger.info("BLE: session-key handshake")
            when (
                val result = newLink.transact(
                    Yc.SESSION_KEY_DATA,
                    mutating = false,
                    replyDeadlineMs = config.responseTimeoutMs,
                    stamp = stamp,
                    expect = ReplyClass.SESSION,
                    fence = { true },
                )
            ) {
                is TransactResult.Reply -> {
                    if (!result.response.isSessionResponse) {
                        throw BleException("BLE: handshake did not return a session key")
                    }
                    logger.ok("BLE: session key agreed")
                }
                is TransactResult.Rejected -> throw BleException("BLE: handshake rejected (${result.cause.message})")
                is TransactResult.Ambiguous -> throw BleException("BLE: handshake ambiguous (${result.cause})")
                TransactResult.Fenced -> throw CommandFencedException()
            }
        } catch (error: Exception) {
            newLink.close("openLink failed: ${error.message}")
            throw error
        }
        linkUpMonotonic = SystemClock.elapsedRealtime()
        return newLink
    }

    private suspend fun sendControl(
        link: RideLink,
        payload: ByteArray,
        label: String,
        stamp: OpStamp,
        fence: () -> Boolean,
        deadlineMs: Long = config.responseTimeoutMs,
    ): YcResponse {
        logger.info("BLE: send $label")
        return when (
            val result = link.transact(payload, mutating = true, replyDeadlineMs = deadlineMs, stamp = stamp, expect = ReplyClass.CONTROL, fence = fence)
        ) {
            is TransactResult.Reply -> {
                val response = result.response
                ingestIfTelemetry(response, result.stamp)
                val status = response.statusCode
                if (status != null && status !in Yc.CONTROL_SUCCESS_STATUSES) {
                    throw BleException("BLE: $label failed (status=$status, packetType=0x${response.packetType.toString(16)})")
                }
                logger.ok("BLE: $label ${if (status != null) "acknowledged ($status)" else "ok"}")
                response
            }
            is TransactResult.Rejected -> throw BleException("BLE: $label rejected (${result.cause.message})")
            is TransactResult.Ambiguous -> throw StreamPoisonedException("BLE: $label ambiguous — ${result.cause}")
            TransactResult.Fenced -> throw CommandFencedException()
        }
    }

    private suspend fun queryStatus(link: RideLink, stamp: OpStamp, deadlineMs: Long = STATUS_TIMEOUT_MS): YcResponse {
        return when (
            val result = link.transact(Yc.GET_STATUS_DATA, mutating = false, replyDeadlineMs = deadlineMs, stamp = stamp, expect = ReplyClass.STATUS, fence = { true })
        ) {
            is TransactResult.Reply -> {
                ingestIfTelemetry(result.response, result.stamp)
                result.response
            }
            is TransactResult.Rejected -> throw BleException("BLE: status rejected (${result.cause.message})")
            is TransactResult.Ambiguous -> throw BleException("BLE: status ambiguous (${result.cause})")
            TransactResult.Fenced -> throw CommandFencedException()
        }
    }

    /** Telemetry is never ingested in-line: evidence is posted to the consumer (finding 11). */
    private fun ingestIfTelemetry(response: YcResponse, stamp: OpStamp) {
        val t = response.telemetry ?: return
        submit(EngineEvent.TelemetryEvidence(stamp, t))
    }

    // -------------------------------------------------------------- sequences

    /** COMMANDED: power-on CI1 → unlock CW0 → settle-verify wheel unlocked. */
    private suspend fun openSequence(link: RideLink, stamp: OpStamp, fence: () -> Boolean) {
        sendControl(link, Yc.POWER_ON_DATA, "power-on \"CI1\"", stamp, fence)
        sendControl(link, Yc.UNLOCK_DATA, "unlock \"CW0\"", stamp, fence)
        verifyWheelSettled(link, expectedWheel = 0, label = "unlock", stamp = stamp)
    }

    /**
     * One STOP attempt (finding 3): starts with a STATUS query, never a mutation;
     * the actuation is journaled BEFORE its submission with this attempt's fresh stamp.
     */
    private suspend fun stopAttemptOnce(link: RideLink, stamp: OpStamp, fence: () -> Boolean): Boolean {
        val probe = queryStatus(link, stamp)
        if (probe.wheel == 1) {
            logger.ok("BLE: stop verified — wheel already locked")
            return true
        }
        // Journal the possible actuation BEFORE dispatch (decision 4 / finding 3).
        journal.journalActuation("CI0", link.epoch, stamp.operationID)
        sendControl(link, Yc.POWER_ON_DATA, "power-on \"CI1\"", stamp, fence)
        sendControl(link, Yc.LOCK_DATA, "lock \"CI0\"", stamp, fence)
        verifyWheelSettled(link, expectedWheel = 1, label = "stop", stamp = stamp)
        return true
    }

    /** Renewal (keep-alive): CI1 + CW0 reset the lock's idle timer. Idempotent; no settle verify. */
    private suspend fun renewalSequence(link: RideLink, stamp: OpStamp, fence: () -> Boolean) {
        sendControl(link, Yc.POWER_ON_DATA, "keep-alive power \"CI1\"", stamp, fence, STATUS_TIMEOUT_MS)
        sendControl(link, Yc.UNLOCK_DATA, "keep-alive unlock \"CW0\"", stamp, fence, STATUS_TIMEOUT_MS)
    }

    /**
     * Status-first reconcile (findings 3+4+6): status → CI1 if off → verify on →
     * CW0 if locked → verify unlocked+on. Verification requires POSITIVE
     * current-operation evidence (ignition == 1 AND wheel == 0); missing values
     * remain unknown and never authorize the next mutation.
     */
    private suspend fun reconcileHold(link: RideLink, stamp: OpStamp, fence: () -> Boolean) {
        var loops = 0
        while (loops < DRIFT_MAX_LOOPS) {
            loops += 1
            val status = queryStatus(link, stamp)
            val off = status.ignition == 0
            val locked = status.wheel == 1
            if (status.ignition == 1 && status.wheel == 0) {
                logger.ok("BLE: reconcile verified — powered and unlocked (positive evidence)")
                return
            }
            if (off) {
                sendControl(link, Yc.POWER_ON_DATA, "recover power \"CI1\"", stamp, fence, STATUS_TIMEOUT_MS)
                val verify = queryStatus(link, stamp)
                if (verify.ignition != 1) continue
            }
            if (locked) {
                sendControl(link, Yc.UNLOCK_DATA, "recover unlock \"CW0\"", stamp, fence, STATUS_TIMEOUT_MS)
                val verify = queryStatus(link, stamp)
                if (verify.wheel != 0) continue
            }
            val settled = queryStatus(link, stamp)
            if (settled.ignition == 1 && settled.wheel == 0) {
                logger.ok("BLE: reconcile verified — powered and unlocked (positive evidence)")
                return
            }
        }
        throw BleException("BLE: reconcile did not produce positive evidence after $DRIFT_MAX_LOOPS loops")
    }

    /**
     * The wheel bolt is slow and asynchronous — CI0/CW0 ack before it lands.
     * Poll IGS until the wheel byte settles at the target or the window closes.
     */
    private suspend fun verifyWheelSettled(link: RideLink, expectedWheel: Int, label: String, stamp: OpStamp) {
        val deadline = System.currentTimeMillis() + SETTLE_VERIFY_MS
        var wheel: Int? = null
        logger.info("BLE: $label waiting for wheel=${if (expectedWheel == 1) "locked" else "unlocked"} — polling IGS")
        while (System.currentTimeMillis() < deadline) {
            delay(SETTLE_POLL_MS)
            val response = queryStatus(link, stamp)
            if (response.wheel != null) wheel = response.wheel
            if (wheel == expectedWheel) {
                logger.ok("BLE: $label wheel settled at ${if (expectedWheel == 1) "locked" else "unlocked"}")
                return
            }
        }
        logger.error("BLE: $label verify failed — wheel=$wheel after ${SETTLE_VERIFY_MS}ms")
        throw BleException("That did not finish. Move closer and try again.")
    }

    private suspend fun warmScan(device: BleDevice) {
        val target = device.name ?: device.id
        try {
            radio.scanAndFind(target, 4_000)
        } catch (error: Exception) {
            logger.info("BLE: warm scan for $target did not hear an ad (${error.message}) — continuing")
        }
    }

    // -------------------------------------------------------------- start

    private suspend fun handleStart(device: BleDevice, result: CompletableDeferred<UnlockResult>) {
        // Finding 8: starts are gated on the durable intent BEFORE any cleanup.
        if (journal.current?.intent == IntentJournal.Intent.STOPPING) {
            result.completeExceptionally(BleException("A stop is pending. Finish or retry the stop first."))
            return
        }
        if (startJob?.isActive == true) {
            result.completeExceptionally(BleException("An unlock is already in progress."))
            return
        }
        val existing = _ride.value
        if (existing != null && existing.device.id != device.id) {
            abandonHold("replaced by ${device.id}")
        }
        val sameRide = existing != null && existing.device.id == device.id
        stopFence = false
        currentOp?.cancel()
        reconnectJob?.cancel()
        reconnectTimer?.cancel()
        leaveHeldJobs()
        // The consumer releases the installed link; the worker opens and owns the new one (finding 1).
        releaseInstalledLink(if (sameRide) "unlock again" else "start")

        val rideID = if (sameRide) existing!!.rideID else UUID.randomUUID().toString()
        val name = if (sameRide) existing!!.name else ycLabel(device.name) ?: device.name ?: "Dogasur"
        val startedAt = if (sameRide) existing!!.startedAt else System.currentTimeMillis()
        // An "unlock again" re-commits HOLDING; every other start (fresh or restored) commits STARTING (finding 6).
        val startIntent = if (sameRide && journal.current?.intent == IntentJournal.Intent.HOLDING) {
            IntentJournal.Intent.HOLDING
        } else {
            IntentJournal.Intent.STARTING
        }
        intentRevision += 1
        try {
            if (sameRide) {
                journal.commit(rideID, device.id, name, startedAt, startIntent, intentRevision)
            } else {
                observations.beginRide(rideID)
                journal.commit(rideID, device.id, name, startedAt, startIntent, intentRevision)
                _ride.value = ActiveRide(rideID, device, name, startedAt)
                _notice.value = null
            }
        } catch (error: JournalPersistException) {
            // Finding 15: a transition whose commit is not durable is never acknowledged.
            intentRevision -= 1
            result.completeExceptionally(BleException("Could not durably record the ride. Try again."))
            return
        }
        _actionableError.value = null
        val ride = _ride.value!!
        val revision = intentRevision
        val stamp = stampFor(ride)
        val fence = fenceFor(revision, setOf(startIntent))
        driftEpisodes = 0
        needsAuthorization = false
        startResult = result

        startJob = scope.launch {
            val outcome = runStartWorker(device, ride, stamp, fence)
            submit(EngineEvent.StartDone(stamp, startIntent, outcome))
        }
    }

    private suspend fun runStartWorker(device: BleDevice, ride: ActiveRide, stamp: OpStamp, fence: () -> Boolean): StartOutcome {
        return try {
            submit(EngineEvent.OpProgress(stamp, State.CONNECTING))
            val newLink = openLink(device, ride, stamp) { state -> submit(EngineEvent.OpProgress(stamp, state)) }
            submit(EngineEvent.OpProgress(stamp, State.COMMANDED))
            openSequence(newLink, stampFor(ride), fence)
            // Finding 4: HELD publishes only on POSITIVE current-operation evidence.
            val final = queryStatus(newLink, stampFor(ride))
            if (final.ignition != 1 || final.wheel != 0) {
                newLink.close("start verification failed")
                throw BleException("Could not verify the bike is powered and unlocked. Move closer and try again.")
            }
            StartOutcome.Success(newLink)
        } catch (error: CommandFencedException) {
            StartOutcome.Failure(error, fenced = true)
        } catch (error: Exception) {
            StartOutcome.Failure(error, fenced = false)
        }
    }

    private suspend fun handleStartDone(stamp: OpStamp, startIntent: IntentJournal.Intent, outcome: StartOutcome) {
        startJob = null
        if (!outcomeApplies(stamp, startIntent)) {
            // Stale (STOP committed or a newer start): close what the worker delivered; never touch journal/ride (finding 1).
            (outcome as? StartOutcome.Success)?.link?.close("stale start outcome")
            completeStart(result = Result.failure(BleException("The ride state changed underneath. Check the bike.")))
            return
        }
        val ride = _ride.value ?: return
        when (outcome) {
            is StartOutcome.Success -> {
                if (startIntent == IntentJournal.Intent.STARTING) {
                    // Finding 16: the pending report is durable BEFORE the HOLDING commit.
                    outbox.recordStarted(ride.rideID, ride.name, ride.device.id, ride.startedAt)
                    intentRevision += 1
                    journal.commit(ride.rideID, ride.device.id, ride.name, ride.startedAt, IntentJournal.Intent.HOLDING, intentRevision)
                }
                enterHeld(ride, outcome.link)
                reconnectAttempt = 0
                logger.ok("BLE: unlock held ${describeDevice(ride.device)} — keep-alive armed")
                completeStart(result = Result.success(UnlockResult(ride.device.id, ride.device.name)))
            }
            is StartOutcome.Failure -> {
                logger.error("BLE: unlock failed (${outcome.error.message})")
                if (startIntent == IntentJournal.Intent.HOLDING) {
                    // "Unlock again" on a held ride — the ride stays held; rebuild through the reconnect path.
                    startReconnect("unlock again failed")
                } else {
                    journal.clear()
                    _state.value = State.IDLE
                    _ride.value = null
                }
                completeStart(result = Result.failure(outcome.error))
            }
        }
    }

    private var startResult: CompletableDeferred<UnlockResult>? = null

    private fun completeStart(result: Result<UnlockResult>) {
        val deferred = startResult ?: return
        startResult = null
        result.onSuccess { deferred.complete(it) }.onFailure { deferred.completeExceptionally(it) }
    }

    // -------------------------------------------------------------- stop

    private suspend fun handleStop(result: CompletableDeferred<UnlockResult>, expectedRideID: String?) {
        val ride = _ride.value
        if (ride == null) {
            result.completeExceptionally(BleException("No ride to stop"))
            return
        }
        // Finding 18: the carried ride ID is compared against the durable intent at acceptance.
        if (expectedRideID != null && journal.current?.rideID != expectedRideID) {
            result.completeExceptionally(BleException("The ride changed. Check the bike before stopping."))
            return
        }
        synchronized(stopLock) {
            val active = stopJob
            if (active != null && active.isActive) {
                // Finding 9: duplicate STOPs join the one operation — one shared terminal result.
                logger.info("BLE: duplicate stop — joining the in-flight stop")
                stopCallers.add(result)
                return
            }
            // Latch the dispatch fence, then commit the higher intent revision BEFORE
            // any mutating write can be dispatched (decision 4). STOP preempts any start.
            stopFence = true
            intentRevision += 1
            try {
                journal.commit(ride.rideID, ride.device.id, ride.name, ride.startedAt, IntentJournal.Intent.STOPPING, intentRevision)
            } catch (error: JournalPersistException) {
                stopFence = false
                intentRevision -= 1
                result.completeExceptionally(BleException("Could not durably record the stop. Try again."))
                return
            }
            _state.value = State.STOPPING
            updateStopPending()
            currentOp?.cancel()
            startJob?.cancel()
            reconnectJob?.cancel()
            reconnectTimer?.cancel()
            leaveHeldJobs()
            stopCallers = arrayListOf(result)
            dispatchStopWorker(ride, reportStop = true, bestEffort = false)
        }
    }

    private fun dispatchStopWorker(ride: ActiveRide, reportStop: Boolean, bestEffort: Boolean) {
        updateStopPending()
        stopJob = scope.launch {
            val outcome = runStopWorker(ride)
            submit(EngineEvent.StopDone(stampFor(ride), reportStop, bestEffort, outcome.first, outcome.second, outcome.third))
        }
    }

    /** Returns (openedLink, verified, error). */
    private suspend fun runStopWorker(ride: ActiveRide): Triple<RideLink?, Boolean, String?> {
        var openedLink: RideLink? = null
        var lastError: String? = null
        for (attempt in STOP_RETRY_DELAYS_MS.indices) {
            if (journal.current?.intent != IntentJournal.Intent.STOPPING) break
            if (STOP_RETRY_DELAYS_MS[attempt] > 0) delay(STOP_RETRY_DELAYS_MS[attempt])
            val revision = intentRevision
            val fence = fenceFor(revision, setOf(IntentJournal.Intent.STOPPING))
            var live: RideLink? = null
            try {
                live = link
                if (live == null) {
                    submit(EngineEvent.OpProgress(stampFor(ride), State.SCANNING))
                    warmScan(ride.device)
                    live = openLink(ride.device, ride, stampFor(ride))
                    openedLink = live
                }
                submit(EngineEvent.OpProgress(stampFor(ride), State.STOPPING))
                // Finding 3: each attempt starts with status and gets a FRESH stamp.
                val verified = stopAttemptOnce(live, stampFor(ride), fence)
                if (verified) return Triple(openedLink, true, null)
            } catch (error: CommandFencedException) {
                break
            } catch (error: Exception) {
                lastError = error.message
                logger.warn("BLE: stop attempt ${attempt + 1} failed (${error.message})")
                val failed = live
                if (failed != null && failed !== link) {
                    failed.close("stop attempt ${attempt + 1} failed")
                    openedLink = null
                } else {
                    releaseInstalledLink("stop attempt ${attempt + 1} failed")
                }
            }
        }
        return Triple(openedLink, false, lastError)
    }

    private suspend fun handleStopDone(event: EngineEvent.StopDone) {
        val ride = _ride.value
        event.openedLink?.close("stop done")
        stopJob = null
        val callers = synchronized(stopLock) {
            val drained = stopCallers.toList()
            stopCallers.clear()
            drained
        }
        val stopping = journal.current?.intent == IntentJournal.Intent.STOPPING
        when {
            event.verified && stopping && ride != null -> {
                finishClosed(ride, reportStop = event.reportStop)
                for (caller in callers) caller.complete(UnlockResult(ride.device.id, ride.device.name))
            }
            event.bestEffort && ride != null -> {
                // Remote end (finding 9): server closure is NOT verified physical closure.
                finishClosed(ride, reportStop = false)
                for (caller in callers) caller.complete(UnlockResult(ride.device.id, ride.device.name))
            }
            else -> {
                // The durable STOPPING intent survives — pending STOP, retry available (finding 8).
                if (stopping) {
                    _actionableError.value = "Could not confirm the lock. The bike may still be unlocked — move closer and tap stop again."
                    logger.error("BLE: stop could not be verified — the STOPPING intent stays durable (${event.error})")
                }
                updateStopPending()
                for (caller in callers) caller.completeExceptionally(BleException(event.error ?: "That did not finish. Move closer and try again."))
            }
        }
    }

    /** The server ended this ride (admin): route through the same STOP owner; server closure ≠ verified physical closure. */
    private suspend fun handleEndRemotely(rideID: String, result: CompletableDeferred<Unit>) {
        val ride = _ride.value
        if (ride == null || ride.rideID != rideID) {
            result.complete(Unit)
            return
        }
        logger.info("BLE: the server ended ride $rideID — releasing the link through the stop owner")
        synchronized(stopLock) {
            if (stopJob?.isActive == true) {
                // A stop is already running through the same owner — it drops the link.
                result.complete(Unit)
                return
            }
            stopFence = true
            intentRevision += 1
            try {
                journal.commit(ride.rideID, ride.device.id, ride.name, ride.startedAt, IntentJournal.Intent.STOPPING, intentRevision)
            } catch (error: JournalPersistException) {
                stopFence = false
                intentRevision -= 1
                result.completeExceptionally(error)
                return
            }
            _state.value = State.STOPPING
            currentOp?.cancel()
            startJob?.cancel()
            reconnectJob?.cancel()
            reconnectTimer?.cancel()
            leaveHeldJobs()
            stopCallers = arrayListOf()
            dispatchStopWorker(ride, reportStop = false, bestEffort = true)
        }
        result.complete(Unit)
    }

    /** Server-only end while away from an already-off bike: no BLE lock command. */
    private suspend fun handleDrop(result: CompletableDeferred<Unit>) {
        val ride = _ride.value
        stopFence = false
        currentOp?.cancel()
        startJob?.cancel()
        reconnectJob?.cancel()
        reconnectTimer?.cancel()
        stopJob?.cancel()
        leaveHeldJobs()
        releaseInstalledLink("server-only end")
        journal.clear()
        updateStopPending()
        _state.value = State.CLOSED
        if (ride != null) {
            _notice.value = LockNotice(ride.device.id, ride.name)
            _ride.value = null
        }
        result.complete(Unit)
    }

    // -------------------------------------------------------------- deadlines / ops

    private fun handleDeadline(kind: DeadlineKind, stamp: Long) {
        if (stamp != scheduler.currentStamp) return
        when (kind) {
            DeadlineKind.RENEWAL -> {
                if (currentOp?.isActive == true) {
                    // Finding 10: overdue renewal is RETAINED until serviced (never burst).
                    pendingRenewal = true
                    return
                }
                launchRenewal()
            }
            DeadlineKind.TELEMETRY -> {
                if (currentOp?.isActive == true) return
                launchTelemetry()
            }
        }
    }

    private fun launchRenewal() {
        if (_state.value != State.HELD || stopFence) return
        val ride = _ride.value ?: return
        if (journal.current?.intent != IntentJournal.Intent.HOLDING) return
        val live = link ?: return
        val revision = intentRevision
        currentOp = scope.launch {
            try {
                renewalSequence(live, stampFor(ride), fenceFor(revision, setOf(IntentJournal.Intent.HOLDING)))
            } catch (error: CommandFencedException) {
                logger.info("BLE: renewal fenced")
            } catch (error: StreamPoisonedException) {
                submit(EngineEvent.OpFailed(stampFor(ride), OpKind.RENEWAL, error.message ?: "poisoned", poisoned = true))
            } catch (error: Exception) {
                submit(EngineEvent.OpFailed(stampFor(ride), OpKind.RENEWAL, error.message ?: "failed", poisoned = false))
            } finally {
                submit(EngineEvent.OpFinished(OpKind.RENEWAL))
            }
        }
    }

    private fun launchTelemetry() {
        if (_state.value != State.HELD || stopFence) return
        val ride = _ride.value ?: return
        val live = link ?: return
        currentOp = scope.launch {
            try {
                queryStatus(live, stampFor(ride))
            } catch (error: Exception) {
                logger.warn("BLE: telemetry read failed (${error.message})")
            } finally {
                submit(EngineEvent.OpFinished(OpKind.TELEMETRY))
            }
        }
    }

    private fun handleOpFinished(kind: OpKind) {
        if (kind == OpKind.RENEWAL || kind == OpKind.TELEMETRY || kind == OpKind.DRIFT) {
            currentOp = null
        }
        // Finding 10: service the retained overdue renewal FIRST — telemetry never starves it.
        if (pendingRenewal) {
            pendingRenewal = false
            launchRenewal()
            return
        }
        // Finding 11: deferred drift evidence is evaluated after the transaction completes.
        val evidence = pendingDriftTelemetry
        val stamp = pendingDrift
        if (evidence != null && stamp != null) {
            pendingDriftTelemetry = null
            pendingDrift = null
            evaluateDrift(stamp, evidence)
        }
    }

    private fun handleOpFailed(stamp: OpStamp, kind: OpKind, error: String, poisoned: Boolean) {
        if (poisoned) {
            logger.warn("BLE: ${kind.name.lowercase()} poisoned the stream ($error) — clean session boundary")
            startReconnect("poisoned ${kind.name.lowercase()}")
        } else {
            logger.warn("BLE: ${kind.name.lowercase()} failed ($error) — reconnecting")
            startReconnect("${kind.name.lowercase()} failed")
        }
    }

    private fun handleOpProgress(stamp: OpStamp, state: State) {
        // Progress is cosmetic; apply only while the operation is still the live one.
        if (stamp.rideID != _ride.value?.rideID) return
        if (state == State.STOPPING || state == State.SCANNING) {
            if (_state.value != State.STOPPING) _state.value = state
        } else {
            _state.value = state
        }
    }

    // -------------------------------------------------------------- telemetry / drift

    private fun handleTelemetryEvidence(stamp: OpStamp, t: VehicleTelemetry) {
        val ride = _ride.value ?: return
        if (stamp.rideID != ride.rideID || stamp.linkEpoch != linkEpoch) return
        observations.ingest(t, ride.rideID, stamp.linkEpoch)
        // Finding 11: episodes reset ONLY on positive settled evidence.
        if (t.ignitionOn == true && t.wheelLocked == false) {
            driftEpisodes = 0
        }
        if (currentOp?.isActive == true) {
            // Evaluated after the current transaction completes.
            pendingDrift = stamp
            pendingDriftTelemetry = t
            return
        }
        evaluateDrift(stamp, t)
    }

    /** Recover-on-drift (finding 6/11): same authorized unexpired holding ride, current-epoch evidence, no stop fence. */
    private fun evaluateDrift(stamp: OpStamp, t: VehicleTelemetry) {
        if (_state.value != State.HELD || stopFence) return
        val ride = _ride.value ?: return
        if (stamp.rideID != ride.rideID || stamp.linkEpoch != linkEpoch) return
        if (journal.current?.intent != IntentJournal.Intent.HOLDING) return
        val drifted = t.ignitionOn == false || t.wheelLocked == true
        if (!drifted) return
        if (currentOp?.isActive == true) return
        if (driftEpisodes >= DRIFT_MAX_EPISODES) {
            _actionableError.value = "The bike keeps re-locking itself mid-ride. Stay close and check it."
            return
        }
        driftEpisodes += 1
        val revision = intentRevision
        val live = link ?: return
        logger.warn("BLE: drift evidence (ignition=${t.ignitionOn} wheel=${t.wheelLocked}) — recovering")
        currentOp = scope.launch {
            try {
                reconcileHold(live, stampFor(ride), fenceFor(revision, setOf(IntentJournal.Intent.HOLDING)))
            } catch (error: CommandFencedException) {
                logger.info("BLE: drift recovery fenced")
            } catch (error: StreamPoisonedException) {
                submit(EngineEvent.OpFailed(stampFor(ride), OpKind.DRIFT, error.message ?: "poisoned", poisoned = true))
            } catch (error: Exception) {
                logger.warn("BLE: drift recovery failed (${error.message})")
            } finally {
                submit(EngineEvent.OpFinished(OpKind.DRIFT))
            }
        }
    }

    private fun handleUnsolicitedFrame(epoch: Long, frame: ByteArray) {
        val live = link ?: return
        if (epoch != live.epoch) return
        try {
            val parsed = live.session.parseResponse(frame)
            if (parsed.telemetry != null) {
                ingestIfTelemetry(parsed, stampFor(_ride.value ?: return))
            } else {
                logger.info("BLE: unsolicited control frame (status=${parsed.statusCode ?: "-"})")
            }
        } catch (error: Exception) {
            // The wire can't disambiguate this epoch — abandon it (finding 7).
            logger.warn("BLE: unparseable unsolicited frame (${error.message}) — abandoning the epoch")
            startReconnect("unparseable unsolicited frame")
        }
    }

    // -------------------------------------------------------------- reconnect

    private fun handleLinkDropped(epoch: Long, reason: String) {
        if (epoch != linkEpoch) {
            logger.info("BLE: link drop ignored epoch=$epoch live=$linkEpoch ($reason)")
            return
        }
        if (stopFence || _state.value != State.HELD) {
            logger.info("BLE: link drop ignored in state=${_state.value} ($reason)")
            return
        }
        logger.warn("BLE: held link dropped epoch=$epoch ($reason) — reconnecting")
        startReconnect(reason)
    }

    /**
     * Finding 12: one outstanding attempt; monotonic not-before with exponential
     * backoff + jitter (supervision window); bounded per recovery episode; the
     * counter resets only after positive verification.
     */
    private fun startReconnect(reason: String) {
        if (_state.value == State.STOPPING || stopFence) return
        if (reconnectJob?.isActive == true) return
        val ride = _ride.value ?: return
        observations.invalidateEpoch(linkEpoch)
        releaseInstalledLink("reconnect: $reason")
        _state.value = State.RECONNECTING
        _reconnecting.value = false
        reconnectEpisode += 1
        dispatchReconnectAttempt(ride, reconnectEpisode)
    }

    private fun dispatchReconnectAttempt(ride: ActiveRide, episode: Long) {
        _reconnecting.value = true
        reconnectJob = scope.launch {
            val outcome = runReconnectAttempt(ride)
            submit(EngineEvent.ReconnectDone(stampFor(ride), episode, outcome))
        }
    }

    private suspend fun runReconnectAttempt(ride: ActiveRide): ReconnectOutcome {
        if (!radio.adapterOn.value) return ReconnectOutcome.BluetoothOff
        if (needsAuthorization) {
            // Finding 5: current authorization for THIS ride before any holding mutation.
            when (outbox.isOpenOnServer(ride.rideID, ride.name, ride.startedAt)) {
                null -> return ReconnectOutcome.Transient("authorization unknown")
                false -> return ReconnectOutcome.Unauthorized
                true -> Unit
            }
        }
        return try {
            val newLink = openLink(ride.device, ride, stampFor(ride))
            // Status-first: reconcile before any further mutation; requires positive evidence (finding 4).
            reconcileHold(newLink, stampFor(ride), fenceFor(intentRevision, setOf(IntentJournal.Intent.HOLDING)))
            ReconnectOutcome.Verified(newLink)
        } catch (error: CommandFencedException) {
            ReconnectOutcome.Permanent("superseded")
        } catch (error: Exception) {
            if (isPermanentFailure(error)) {
                ReconnectOutcome.Permanent(error.message ?: "permanent failure")
            } else {
                ReconnectOutcome.Transient(error.message ?: "transient failure")
            }
        }
    }

    private suspend fun handleReconnectDone(stamp: OpStamp, episode: Long, outcome: ReconnectOutcome) {
        reconnectJob = null
        val ride = _ride.value
        if (ride == null || stamp.rideID != ride.rideID || episode != reconnectEpisode || stopFence) {
            (outcome as? ReconnectOutcome.Verified)?.link?.close("stale reconnect outcome")
            return
        }
        when (outcome) {
            is ReconnectOutcome.Verified -> {
                needsAuthorization = false
                observations.beginEpoch()
                reconnectAttempt = 0
                driftEpisodes = 0
                _reconnecting.value = false
                enterHeld(ride, outcome.link)
                logger.ok("BLE: reconnect verified — session stable (positive evidence)")
            }
            ReconnectOutcome.BluetoothOff -> {
                // Bluetooth off parks retries (background contract).
                _reconnecting.value = false
                logger.info("BLE: reconnect parked — Bluetooth is off")
                btWatcher?.cancel()
                btWatcher = scope.launch {
                    radio.adapterOn.first { it }
                    if (currentIntentIs(IntentJournal.Intent.HOLDING, ride)) {
                        submit(EngineEvent.ReconnectTick(episode))
                    }
                }
            }
            ReconnectOutcome.Unauthorized -> {
                // Finding 5: the server closed this ride — close locally, NEVER re-open it.
                needsAuthorization = false
                _reconnecting.value = false
                logger.warn("BLE: the server reports this ride closed — closing locally without re-opening")
                releaseInstalledLink("authorization lost")
                journal.clear()
                _state.value = State.CLOSED
                _notice.value = LockNotice(ride.device.id, ride.name)
                _ride.value = null
            }
            is ReconnectOutcome.Transient -> {
                reconnectAttempt += 1
                _reconnecting.value = false
                if (reconnectAttempt > RECONNECT_MAX_ATTEMPTS_PER_EPISODE) {
                    _actionableError.value = "Connection to ${ride.name} keeps failing. Move closer — the ride is still on."
                    logger.error("BLE: reconnect episode bound after $reconnectAttempt attempts — parked")
                    return
                }
                val base = (RECONNECT_BASE_MS shl minOf(reconnectAttempt - 1, 5)).coerceAtMost(RECONNECT_CAP_MS)
                val jittered = (base * (0.75 + Random.nextDouble() * 0.5)).toLong()
                reconnectNotBefore = SystemClock.elapsedRealtime() + jittered
                reconnectTimer?.cancel()
                reconnectTimer = scope.launch {
                    delay(jittered)
                    submit(EngineEvent.ReconnectTick(episode))
                }
            }
            is ReconnectOutcome.Permanent -> {
                _reconnecting.value = false
                _actionableError.value = "Could not reach ${ride.name} (${outcome.reason}). Move closer and unlock again."
                logger.error("BLE: reconnect gave up permanently (${outcome.reason})")
            }
        }
    }

    private fun handleReconnectTick(episode: Long) {
        if (episode != reconnectEpisode) return
        if (_state.value != State.RECONNECTING || stopFence) return
        if (SystemClock.elapsedRealtime() < reconnectNotBefore) return
        val ride = _ride.value ?: return
        if (!currentIntentIs(IntentJournal.Intent.HOLDING, ride)) return
        dispatchReconnectAttempt(ride, episode)
    }

    // -------------------------------------------------------------- fleet

    /** Finding 25: admission is enforced HERE per item — not held, not fenced, serialized, tracked through teardown. */
    private suspend fun handleFleet(device: BleDevice, unlock: Boolean, result: CompletableDeferred<UnlockResult>) {
        val held = _ride.value
        if (held != null && held.device.id == device.id) {
            result.completeExceptionally(BleException("This is your active ride. Use the Ride screen to control it."))
            return
        }
        if (stopFence) {
            result.completeExceptionally(BleException("A stop is in progress. Wait for it to finish."))
            return
        }
        if (fleetJob?.isActive == true) {
            result.completeExceptionally(BleException("Another bike is being handled. Try again in a moment."))
            return
        }
        // Refresh the held link before a foreign op, like the source app.
        launchRenewal()
        fleetJob = scope.launch {
            var transient: RideLink? = null
            try {
                val fleetRide = ActiveRide("fleet-${device.id}", device, device.name ?: "Dogasur", System.currentTimeMillis())
                transient = openLink(device, fleetRide, stampFor(fleetRide), transient = true)
                val stamp = stampFor(fleetRide)
                if (unlock) {
                    openSequence(transient, stamp) { true }
                } else {
                    // Fleet stop starts with status, like the ride stop (finding 3).
                    val verified = stopAttemptOnce(transient, stamp) { true }
                    if (!verified) throw BleException("That did not finish. Move closer and try again.")
                }
                result.complete(UnlockResult(device.id, device.name))
            } catch (error: Exception) {
                result.completeExceptionally(error)
            } finally {
                transient?.close("fleet op done")
            }
        }
    }

    // -------------------------------------------------------------- close paths

    private fun abandonHold(reason: String) {
        logger.warn("BLE: abandon held ride ($reason)")
        stopFence = false
        currentOp?.cancel()
        reconnectJob?.cancel()
        reconnectTimer?.cancel()
        leaveHeldJobs()
        releaseInstalledLink(reason)
        journal.clear()
        updateStopPending()
        _ride.value = null
    }

    /** Finding 16: the STOPPED report is durable BEFORE the journal clears. */
    private suspend fun finishClosed(ride: ActiveRide, reportStop: Boolean) {
        stopFence = false
        releaseInstalledLink("ride closed")
        if (reportStop) {
            outbox.recordStopped(ride.rideID, System.currentTimeMillis())
        }
        journal.clear()
        leaveHeldJobs()
        _notice.value = LockNotice(ride.device.id, ride.name)
        _actionableError.value = null
        _ride.value = null
        _state.value = State.CLOSED
        logger.ok("BLE: ride closed for ${describeDevice(ride.device)}")
    }
}
