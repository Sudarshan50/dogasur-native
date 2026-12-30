package com.anonymous.bleunlock.services

import android.os.SystemClock
import com.anonymous.bleunlock.domain.interfaces.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

const val KEEP_ALIVE_MS = 10_000L
const val TELEMETRY_MS = 2_500L

enum class DeadlineKind { RENEWAL, TELEMETRY }

/**
 * The hold scheduler (decision 5 / finding 10): elapsedRealtime-based,
 * schedules ONE next deadline at a time, reconciles once on late wake — never
 * bursts — and stamps every deadline event so the engine ignores events from a
 * superseded scheduler. It does not keep the device awake.
 */
class HoldScheduler(
    private val scope: CoroutineScope,
    private val logger: Logger,
    private val onDeadline: (kind: DeadlineKind, stamp: Long) -> Unit,
) {
    private var job: Job? = null
    private var generation = 0L

    /** The live scheduler stamp; events from a superseded scheduler are stale. */
    val currentStamp: Long get() = generation

    @Volatile
    private var appActive = true

    fun setAppActive(active: Boolean) {
        appActive = active
    }

    fun start() {
        stop()
        generation += 1
        val stamp = generation
        job = scope.launch {
            var nextRenewal = SystemClock.elapsedRealtime() + KEEP_ALIVE_MS
            var nextTelemetry = SystemClock.elapsedRealtime() + TELEMETRY_MS
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                val target = if (appActive) minOf(nextRenewal, nextTelemetry) else nextRenewal
                delay(maxOf(0L, target - now))
                val wokeAt = SystemClock.elapsedRealtime()
                // Late wake: whatever deadlines were missed collapse into ONE
                // reconciliation — the engine still decides whether to act.
                if (appActive && wokeAt >= nextTelemetry) {
                    nextTelemetry = wokeAt + TELEMETRY_MS
                    onDeadline(DeadlineKind.TELEMETRY, stamp)
                }
                if (wokeAt >= nextRenewal) {
                    nextRenewal = wokeAt + KEEP_ALIVE_MS
                    onDeadline(DeadlineKind.RENEWAL, stamp)
                }
            }
        }
        logger.info("BLE: hold scheduler started (renewal ${KEEP_ALIVE_MS}ms, telemetry ${TELEMETRY_MS}ms) stamp=$stamp")
    }

    fun stop() {
        generation += 1
        job?.cancel()
        job = null
        logger.info("BLE: hold scheduler stopped")
    }
}
