package com.anonymous.bleunlock.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.anonymous.bleunlock.R
import com.anonymous.bleunlock.domain.models.ActiveRide
import com.anonymous.bleunlock.domain.models.VehicleTelemetry

const val RIDE_CHANNEL_ID = "ride-keep-alive"
const val RIDE_NOTIFICATION_ID = 4207
const val LOW_BATTERY_PERCENT = 20.0

enum class SurfaceState { RIDING, LOW_BATTERY, RECONNECTING, STOPPING, STARTING }

class RideSurface(
    val ride: ActiveRide,
    val state: SurfaceState,
    val telemetry: VehicleTelemetry?,
)

/**
 * The ongoing ride notification (decision 7): one ongoing ID per ride, a system
 * chronometer, a ride-scoped immutable STOP PendingIntent validated against the
 * ride ID, and "Stopping — lock not confirmed" until the lock is verified.
 * Unknowns are dashes, never zero.
 */
object RideNotification {

    fun createChannel(context: Context) {
        val channel = NotificationChannel(RIDE_CHANNEL_ID, context.getString(R.string.ride_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
            description = context.getString(R.string.ride_channel_description)
            setShowBadge(false)
            enableVibration(false)
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    fun openAppIntent(context: Context): PendingIntent {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent()
        return PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Ride-scoped immutable STOP intent; the Activity validates `rideID` against the live ride before confirming. */
    fun stopRideIntent(context: Context, rideID: String): PendingIntent {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("dogesh-unlocker://ride/end-confirm?rideID=$rideID")).apply {
            setPackage(context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            context,
            rideID.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Idle surface shown for the brief window between FGS promotion and the engine's first state. */
    fun buildIdle(context: Context, title: String, body: String): Notification {
        return NotificationCompat.Builder(context, RIDE_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_bike)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppIntent(context))
            .setOnlyAlertOnce(true)
            .build()
    }

    fun build(context: Context, surface: RideSurface, startedAtElapsed: Long): Notification {
        val collapsed = RemoteViews(context.packageName, R.layout.ride_notification_collapsed)
        val expanded = RemoteViews(context.packageName, R.layout.ride_notification_expanded)
        bindCollapsed(collapsed, surface)
        bindExpanded(expanded, surface, startedAtElapsed)

        val builder = NotificationCompat.Builder(context, RIDE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bike)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setCustomContentView(collapsed)
            .setCustomBigContentView(expanded)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setContentIntent(openAppIntent(context))
            .setOnlyAlertOnce(true)

        if (surface.state != SurfaceState.STOPPING) {
            builder.addAction(0, "STOP", stopRideIntent(context, surface.ride.rideID))
        }
        return builder.build()
    }

    private fun stateLabel(state: SurfaceState): String = when (state) {
        SurfaceState.RIDING -> "Riding"
        SurfaceState.LOW_BATTERY -> "Low battery"
        SurfaceState.RECONNECTING -> "Reconnecting"
        SurfaceState.STOPPING -> "Stopping"
        SurfaceState.STARTING -> "Unlocking"
    }

    private fun bindCollapsed(views: RemoteViews, surface: RideSurface) {
        val telemetry = surface.telemetry
        val speed = telemetry?.speedKmh?.let { "${it.toInt()}" } ?: "—"
        val soc = telemetry?.socPercent?.let { "${it.toInt()}" } ?: "—"
        views.setTextViewText(R.id.ride_title, "${surface.ride.name} · ${stateLabel(surface.state)}")
        views.setTextViewText(R.id.ride_summary, "$speed km/h · $soc% battery")
    }

    private fun bindExpanded(views: RemoteViews, surface: RideSurface, startedAtElapsed: Long) {
        val telemetry = surface.telemetry
        views.setTextViewText(R.id.ride_bike_name, surface.ride.name)
        views.setTextViewText(R.id.ride_state, stateLabel(surface.state))
        val stateColor = when (surface.state) {
            SurfaceState.LOW_BATTERY, SurfaceState.RECONNECTING -> 0xFFFFB547.toInt()
            SurfaceState.STOPPING -> 0xFFFF6A5C.toInt()
            else -> 0xFFA9AE9F.toInt()
        }
        views.setTextColor(R.id.ride_state, stateColor)

        val speedText = telemetry?.speedKmh?.let { "${it.toInt()}" } ?: "—"
        val batteryText = telemetry?.socPercent?.let { "${it.toInt()}%" } ?: "—"
        views.setTextViewText(R.id.ride_speed, speedText)
        views.setTextViewText(R.id.ride_battery, batteryText)
        views.setTextColor(
            R.id.ride_battery,
            if (surface.state == SurfaceState.LOW_BATTERY) 0xFFFFB547.toInt() else 0xFFC5F25A.toInt(),
        )
        views.setImageViewResource(
            R.id.ride_battery_icon,
            if (surface.state == SurfaceState.LOW_BATTERY) R.drawable.ic_battery_low else R.drawable.ic_battery_full,
        )
        val rangeText = telemetry?.rangeKm?.let { "Est. range  ${it.toInt()} km" } ?: "Est. range  —"
        views.setTextViewText(R.id.ride_range, rangeText)
        views.setChronometer(R.id.ride_elapsed, startedAtElapsed, "Elapsed  %s", true)
    }
}
