package com.anonymous.bleunlock.ui

import com.anonymous.bleunlock.domain.interfaces.RideGateway
import com.anonymous.bleunlock.domain.models.AuthRejected
import com.anonymous.bleunlock.domain.models.AuthUnavailable
import com.anonymous.bleunlock.domain.models.RideLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private const val REFRESH_MS = 15_000L

/** A ride log (`mine` = the signed-in rider's own rides; otherwise the admin's full log). Polls while enabled. */
class RideLogController(
    private val rides: RideGateway,
    private val scope: CoroutineScope,
    private val mine: Boolean,
) {
    val log = MutableStateFlow<RideLog?>(null)

    /** Server clock minus this phone's clock, so live timers stay right on a phone set to the wrong time. */
    val clockOffsetMs = MutableStateFlow(0L)
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    private var pollJob: Job? = null
    private var inFlight = false
    private var queued = false

    fun setEnabled(enabled: Boolean) {
        if (enabled && pollJob == null) {
            pollJob = scope.launch {
                while (true) {
                    load()
                    delay(REFRESH_MS)
                }
            }
        } else if (!enabled) {
            pollJob?.cancel()
            pollJob = null
            log.value = null
            error.value = null
            loading.value = false
        }
    }

    fun refresh() {
        scope.launch { load() }
    }

    private suspend fun load() {
        if (inFlight) {
            queued = true
            return
        }
        inFlight = true
        loading.value = true
        try {
            val next = if (mine) rides.mine() else rides.list()
            val serverNow = try {
                java.time.Instant.parse(next.serverTime).toEpochMilli()
            } catch (_: Exception) {
                0L
            }
            clockOffsetMs.value = if (serverNow > 0) serverNow - System.currentTimeMillis() else 0L
            log.value = next
            error.value = null
        } catch (caught: Exception) {
            error.value = when (caught) {
                is AuthUnavailable, is AuthRejected -> caught.message
                else -> "Could not load rides. Try again."
            }
        } finally {
            inFlight = false
            loading.value = false
            if (queued) {
                queued = false
                load()
            }
        }
    }

    /** Closes an open ride on the server (admin endpoint for the full log, rider stop endpoint for own log), then reloads. */
    suspend fun endRide(rideId: String) {
        if (mine) {
            rides.stop(rideId, System.currentTimeMillis())
        } else {
            rides.end(rideId)
        }
        load()
    }
}
