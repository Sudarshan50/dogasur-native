package com.anonymous.bleunlock.services

import android.content.Context
import com.anonymous.bleunlock.domain.interfaces.Logger
import com.anonymous.bleunlock.domain.interfaces.RideGateway
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

private const val STATUS_WATCH_EVERY_MS = 8_000L
private const val RETRY_BASE_MS = 2_000L
private const val RETRY_MAX_MS = 60_000L
private const val MATCH_START_WINDOW_MS = 2 * 60 * 1_000L

/**
 * The backend reporting fact (decision 1): a durable outbox of per-ride ordered
 * events with stable event IDs for server dedup. Events survive process death
 * and are sent in order — a STOPPED never precedes its STARTED. Nothing here
 * claims anything about the physical lock; it only reports what the rider did.
 */
class ReportOutbox(
    context: Context,
    private val rides: RideGateway,
    private val logger: Logger,
    private val scope: CoroutineScope,
) {
    sealed class Event {
        abstract val eventID: String
        abstract val rideID: String
        abstract val occurredAtUtc: Long

        data class Started(
            override val eventID: String,
            override val rideID: String,
            override val occurredAtUtc: Long,
            val deviceName: String,
            val deviceId: String,
            val serverRideID: String? = null,
        ) : Event()

        data class Stopped(
            override val eventID: String,
            override val rideID: String,
            override val occurredAtUtc: Long,
            val sent: Boolean = false,
        ) : Event()
    }

    private val file = File(context.filesDir, "report-outbox.json")
    private val lock = Mutex()
    private val events = ArrayList<Event>()
    private var drainer: Job? = null
    private var watcher: Job? = null

    /** Fires once when the server says this ride was ended (e.g. by an admin). */
    var onEndedRemotely: ((rideID: String) -> Unit)? = null

    /** Exactly-once initialization (finding 14), then resumes observation of any open ride (finding 5). */
    @Synchronized
    fun start() {
        if (drainer?.isActive == true) return
        load()
        drainer = scope.launch { drainLoop() }
        kickWatcher()
    }

    suspend fun recordStarted(rideID: String, deviceName: String, deviceId: String, occurredAtUtc: Long) {
        lock.withLock {
            if (events.any { it is Event.Started && it.rideID == rideID }) return
            events.add(Event.Started(UUID.randomUUID().toString(), rideID, occurredAtUtc, deviceName, deviceId))
            persist()
            logger.info("ride report: queued STARTED ride=$rideID")
        }
        kickWatcher()
    }

    suspend fun recordStopped(rideID: String, occurredAtUtc: Long) {
        lock.withLock {
            if (events.any { it is Event.Stopped && it.rideID == rideID }) return
            events.add(Event.Stopped(UUID.randomUUID().toString(), rideID, occurredAtUtc))
            persist()
            logger.info("ride report: queued STOPPED ride=$rideID")
        }
        watcher?.cancel()
    }

    /** The server ride id for `rideID`, when the STARTED event has been accepted. */
    suspend fun serverRideID(rideID: String): String? = lock.withLock {
        events.filterIsInstance<Event.Started>().firstOrNull { it.rideID == rideID }?.serverRideID
    }

    /**
     * Whether the server currently has this ride open: TRUE = authorized to
     * hold, FALSE = definitively closed, NULL = unknown (offline or ambiguous).
     * Recovery requires a definitive answer before any holding mutation
     * (finding 5).
     */
    suspend fun isOpenOnServer(rideID: String, deviceName: String, startedAtUtc: Long): Boolean? {
        return try {
            val known = serverRideID(rideID)
            if (known != null) {
                rides.status(known).endedAt == null
            } else {
                val log = rides.mine()
                val matches = log.active.filter { isCurrentRide(it, rideID, deviceName, startedAtUtc) }
                when (matches.size) {
                    1 -> true
                    0 -> false
                    else -> null
                }
            }
        } catch (error: Exception) {
            logger.warn("ride report: authorization check failed (${error.message})")
            null
        }
    }

    /**
     * Closes the ride on the server NOW and awaits confirmation (server-only
     * end while away from an already-off bike). Resolves EXACTLY ONE server
     * identity — an empty or ambiguous match is a failure, never a success
     * (finding 17). The pending STOP stays durable until confirmed.
     */
    suspend fun stopNow(rideID: String, occurredAtUtc: Long) {
        val known = serverRideID(rideID)
        if (known != null) {
            rides.stop(known, occurredAtUtc)
        } else {
            val started = lock.withLock {
                events.filterIsInstance<Event.Started>().firstOrNull { it.rideID == rideID }
            } ?: throw IllegalStateException("No active ride to stop")
            val log = rides.mine()
            val targetName = started.deviceName.uppercase()
            val matching = log.active.filter { open ->
                open.deviceName.uppercase() == targetName &&
                    kotlin.math.abs(parseIso(open.startedAt) - started.occurredAtUtc) <= MATCH_START_WINDOW_MS
            }
            if (matching.size != 1) {
                throw IllegalStateException(
                    if (matching.isEmpty()) "No open ride on the server matches this bike." else "More than one open ride matches this bike.",
                )
            }
            rides.stop(matching[0].id, occurredAtUtc)
        }
        lock.withLock {
            markStopped(rideID)
            persist()
        }
        logger.info("ride report: stopped on server ride=$rideID")
        watcher?.cancel()
    }

    /** True when `record` looks like the server record of the ride held on this phone. */
    fun isCurrentRide(record: com.anonymous.bleunlock.domain.models.RideRecord, rideID: String?, deviceName: String, startedAtUtc: Long): Boolean {
        if (rideID == null) return false
        if (record.deviceName.uppercase() != deviceName.uppercase()) return false
        val serverStart = parseIso(record.startedAt)
        return serverStart > 0 && kotlin.math.abs(serverStart - startedAtUtc) <= MATCH_START_WINDOW_MS
    }

    // ------------------------------------------------------------ internals

    private fun kickWatcher() {
        watcher?.cancel()
        watcher = scope.launch { watchLoop() }
    }

    /** Calls `onEndedRemotely` once when the server says this ride ended. */
    private suspend fun watchLoop() {
        while (true) {
            delay(STATUS_WATCH_EVERY_MS)
            val open = lock.withLock {
                val started = events.filterIsInstance<Event.Started>().lastOrNull { it.serverRideID != null }
                val stopped = started?.let { s -> events.any { it is Event.Stopped && it.rideID == s.rideID } }
                if (started == null || stopped == true) null else started
            } ?: return
            try {
                val record = rides.status(open.serverRideID!!)
                if (record.endedAt != null) {
                    logger.info("ride report: the server ended ride ${open.rideID}")
                    lock.withLock {
                        markStopped(open.rideID)
                        persist()
                    }
                    onEndedRemotely?.invoke(open.rideID)
                    return
                }
            } catch (error: Exception) {
                logger.warn("ride report: status check failed (${error.message})")
            }
        }
    }

    private suspend fun drainLoop() {
        var backoff = RETRY_BASE_MS
        while (true) {
            val pending = lock.withLock {
                events.filter { event ->
                    when (event) {
                        is Event.Started -> event.serverRideID == null
                        is Event.Stopped -> !event.sent
                    }
                }
            }
            if (pending.isEmpty()) {
                delay(RETRY_BASE_MS)
                continue
            }
            var failed = false
            for (event in pending) {
                try {
                    when (event) {
                        is Event.Started -> {
                            val serverId = rides.start(
                                com.anonymous.bleunlock.domain.models.RideStart(event.deviceName, event.deviceId, event.occurredAtUtc),
                            )
                            lock.withLock {
                                replace(Event.Started(event.eventID, event.rideID, event.occurredAtUtc, event.deviceName, event.deviceId, serverId))
                                persist()
                            }
                            logger.info("ride report: started $serverId")
                            kickWatcher()
                        }
                        is Event.Stopped -> {
                            val started = lock.withLock {
                                events.filterIsInstance<Event.Started>().firstOrNull { it.rideID == event.rideID }
                            }
                            val serverId = started?.serverRideID
                            if (serverId == null) {
                                // STARTED is still pending — order is preserved by trying it first next pass.
                                failed = true
                                continue
                            }
                            rides.stop(serverId, event.occurredAtUtc)
                            lock.withLock {
                                replace(Event.Stopped(event.eventID, event.rideID, event.occurredAtUtc, sent = true))
                                persist()
                            }
                            logger.info("ride report: stopped $serverId")
                        }
                    }
                    backoff = RETRY_BASE_MS
                } catch (error: Exception) {
                    if (error is com.anonymous.bleunlock.domain.models.AuthRejected && event is Event.Stopped) {
                        // Terminal refusal (e.g. the server already closed it): never retry forever.
                        lock.withLock {
                            replace(Event.Stopped(event.eventID, event.rideID, event.occurredAtUtc, sent = true))
                            persist()
                        }
                        logger.warn("ride report: STOPPED ${event.rideID} refused by the server — marked sent (${error.message})")
                        continue
                    }
                    logger.warn("ride report: ${event.javaClass.simpleName} ${event.rideID} failed (${error.message})")
                    failed = true
                }
            }
            if (failed) {
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(RETRY_MAX_MS)
            }
        }
    }

    /** Caller must hold `lock`. */
    private fun markStopped(rideID: String) {
        val index = events.indexOfFirst { it is Event.Stopped && it.rideID == rideID }
        if (index >= 0) {
            val event = events[index] as Event.Stopped
            events[index] = event.copy(sent = true)
        } else {
            events.add(Event.Stopped(UUID.randomUUID().toString(), rideID, System.currentTimeMillis(), sent = true))
        }
    }

    /** Caller must hold `lock`. */
    private fun replace(event: Event) {
        val index = events.indexOfFirst { it.eventID == event.eventID }
        if (index >= 0) events[index] = event
    }

    /** Caller must hold `lock`. */
    private fun persist() {
        try {
            val array = JSONArray()
            for (event in events) {
                val json = JSONObject()
                    .put("eventID", event.eventID)
                    .put("rideID", event.rideID)
                    .put("occurredAtUtc", event.occurredAtUtc)
                when (event) {
                    is Event.Started -> {
                        json.put("type", "started")
                            .put("deviceName", event.deviceName)
                            .put("deviceId", event.deviceId)
                        event.serverRideID?.let { json.put("serverRideID", it) }
                    }
                    is Event.Stopped -> {
                        json.put("type", "stopped").put("sent", event.sent)
                    }
                }
                array.put(json)
            }
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(array.toString())
            if (!temp.renameTo(file)) {
                file.writeText(array.toString())
                temp.delete()
            }
        } catch (error: Exception) {
            logger.error("ride report: persist failed (${error.message})")
        }
    }

    private fun load() {
        try {
            if (!file.exists()) return
            val array = JSONArray(file.readText())
            for (i in 0 until array.length()) {
                val json = array.getJSONObject(i)
                when (json.getString("type")) {
                    "started" -> events.add(
                        Event.Started(
                            eventID = json.getString("eventID"),
                            rideID = json.getString("rideID"),
                            occurredAtUtc = json.getLong("occurredAtUtc"),
                            deviceName = json.getString("deviceName"),
                            deviceId = json.getString("deviceId"),
                            serverRideID = if (json.has("serverRideID")) json.getString("serverRideID") else null,
                        ),
                    )
                    "stopped" -> events.add(
                        Event.Stopped(
                            eventID = json.getString("eventID"),
                            rideID = json.getString("rideID"),
                            occurredAtUtc = json.getLong("occurredAtUtc"),
                            sent = json.optBoolean("sent", false),
                        ),
                    )
                }
            }
        } catch (error: Exception) {
            logger.warn("ride report: unreadable outbox (${error.message}) — starting clean")
        }
    }
}

private fun parseIso(value: String): Long =
    try {
        java.time.Instant.parse(value).toEpochMilli()
    } catch (_: Exception) {
        -1L
    }
