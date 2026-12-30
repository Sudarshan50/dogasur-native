package com.anonymous.bleunlock.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import com.anonymous.bleunlock.DogasurApp
import com.anonymous.bleunlock.domain.models.ActiveRide
import com.anonymous.bleunlock.domain.models.VehicleTelemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The connectedDevice foreground service. It owns the [RideEngine]'s lifetime —
 * one service coroutine scope carrying the engine event consumer, the current
 * link, and the hold scheduler — and applies the background contract
 * (decision 8) per engine state. It does NOT keep the CPU awake: the scheduler
 * reconciles once on late wake instead of bursting.
 */
class RideService : Service() {

    inner class LocalBinder : Binder() {
        val service: RideService get() = this@RideService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var engine: RideEngine
        private set

    private var foreground = false
    private var lastPublishAt = 0L
    private var lastPublishedState: RideEngine.State? = null

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        val app = application as DogasurApp
        val container = app.container
        engine = RideEngine(serviceScope, container.radio, container.bleConfig, container.journal, container.outbox, container.logger)
        engine.start()

        // Background contract: drive the FGS + the system surface from engine state.
        serviceScope.launch {
            combine(engine.state, engine.ride, engine.observations.snapshot, engine.reconnecting) { state, ride, telemetry, reconnecting ->
                Contract(state, ride, telemetry, reconnecting)
            }.collect { contract ->
                applyContract(contract)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started from the visible ride-start flow (or relaunched with a durable
        // intent): promote PROMPTLY — the FGS deadline does not wait for the engine.
        if (!foreground) {
            RideNotification.createChannel(this)
            val notification = RideNotification.buildIdle(this, "Ride in progress", "Keeping the Dogasur unlocked")
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(RIDE_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                } else {
                    startForeground(RIDE_NOTIFICATION_ID, notification)
                }
                foreground = true
            } catch (error: Exception) {
                (application as DogasurApp).container.logger.error("FGS: startForeground failed (${error.message})")
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Cancel the service scope + consumer; the engine closes every untransferred link in finally.
        serviceScope.launch {
            try {
                engine.shutdown()
            } finally {
                serviceScope.cancel()
            }
        }
        super.onDestroy()
    }

    private data class Contract(
        val state: RideEngine.State,
        val ride: ActiveRide?,
        val telemetry: VehicleTelemetry?,
        val reconnecting: Boolean,
    )

    private fun surfaceState(state: RideEngine.State, telemetry: VehicleTelemetry?, reconnecting: Boolean): SurfaceState = when (state) {
        RideEngine.State.STOPPING -> SurfaceState.STOPPING
        // "Reconnecting…" only during an actual attempt.
        RideEngine.State.RECONNECTING -> if (reconnecting) SurfaceState.RECONNECTING else SurfaceState.RIDING
        RideEngine.State.HELD -> {
            val soc = telemetry?.socPercent
            if (soc != null && soc < LOW_BATTERY_PERCENT) SurfaceState.LOW_BATTERY else SurfaceState.RIDING
        }
        else -> SurfaceState.STARTING
    }

    private fun applyContract(contract: Contract) {
        when (contract.state) {
            RideEngine.State.IDLE, RideEngine.State.CLOSED -> {
                // Final outcome reached: remove the notification and stop the FGS.
                if (foreground) {
                    foreground = false
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            else -> {
                val ride = contract.ride ?: return
                if (contract.state == RideEngine.State.HELD || contract.state == RideEngine.State.RECONNECTING || contract.state == RideEngine.State.STOPPING) {
                    // Telemetry-driven republishes coalesce; transitions publish immediately.
                    val now = SystemClock.elapsedRealtime()
                    val transitionDriven = foreground && lastPublishedState != contract.state
                    if (!transitionDriven && now - lastPublishAt < 2_000L) {
                        return
                    }
                    lastPublishAt = now
                    lastPublishedState = contract.state
                }
                ensureForeground(RideSurface(ride, surfaceState(contract.state, contract.telemetry, contract.reconnecting), contract.telemetry))
            }
        }
    }

    private fun ensureForeground(surface: RideSurface) {
        RideNotification.createChannel(this)
        val notification = RideNotification.build(this, surface, rideStartedAtElapsedFor(surface.ride))
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(RIDE_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(RIDE_NOTIFICATION_ID, notification)
            }
            foreground = true
        } catch (error: Exception) {
            (application as DogasurApp).container.logger.error("FGS: startForeground failed (${error.message})")
        }
    }

    private fun rideStartedAtElapsedFor(ride: ActiveRide): Long {
        // The chronometer base is monotonic; anchor it to the ride start within this process.
        val ageMs = System.currentTimeMillis() - ride.startedAt
        return SystemClock.elapsedRealtime() - ageMs
    }

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, RideService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RideService::class.java))
        }
    }
}
