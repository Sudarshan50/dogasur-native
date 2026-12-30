package com.anonymous.bleunlock.services

import android.os.SystemClock
import com.anonymous.bleunlock.data.protocol.isFaultActive
import com.anonymous.bleunlock.domain.models.VehicleTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * No fresh report within this window removes the Live label and turns
 * speed/charge/range into dashes (decision M13). Never infer from absence.
 */
const val STALE_AFTER_MS = 7_500L

/**
 * The lock observation — the second of the three persisted facts (decision 1).
 * Per-field samples stamped with (rideID, linkEpoch, receiveSeq, UTC+monotonic).
 * A missing field does NOT refresh the previous value; a stale or foreign-epoch
 * sample reads as unknown (dash), never zero.
 */
class ObservationBuffer {

    private interface TimedSample {
        val receiveSeq: Long
        val monotonicMillis: Long
        val utcMillis: Long
        val linkEpoch: Long
    }

    private class Sample(
        val value: Double,
        override val receiveSeq: Long,
        override val monotonicMillis: Long,
        override val utcMillis: Long,
        override val linkEpoch: Long,
    ) : TimedSample

    private class TextSample(
        val value: String,
        override val receiveSeq: Long,
        override val monotonicMillis: Long,
        override val utcMillis: Long,
        override val linkEpoch: Long,
    ) : TimedSample

    private var rideID: String? = null
    private var receiveSeq = 0L
    private val numbers = HashMap<String, Sample>()
    private val texts = HashMap<String, TextSample>()
    private var tripStartOdometerKm: Double? = null
    private var tripKm: Double? = null

    /** Monotonic time of the most recent accepted sample; drives the Live label. */
    @Volatile
    var lastFreshMonotonic = 0L
        private set

    /** Set when the link is known broken: current-epoch evidence is invalidated immediately. */
    @Volatile
    private var brokenEpoch: Long = -1L

    private val _snapshot = MutableStateFlow<VehicleTelemetry?>(null)

    /** The freshness-applied reading: absent fields stay absent; stale fields are removed. */
    val snapshot: StateFlow<VehicleTelemetry?> = _snapshot

    /** New ride: full reset, including the trip baseline. */
    @Synchronized
    fun beginRide(rideID: String) {
        this.rideID = rideID
        tripStartOdometerKm = null
        tripKm = null
        beginEpoch()
    }

    /**
     * New link epoch of the SAME ride: samples from the dead epoch are
     * invalidated, but the trip baseline survives the reconnect (finding 22).
     */
    @Synchronized
    fun beginEpoch() {
        numbers.clear()
        texts.clear()
        brokenEpoch = -1L
        lastFreshMonotonic = 0L
        _snapshot.value = null
    }

    /** Known broken link: readings from the dead epoch are invalidated immediately. */
    @Synchronized
    fun invalidateEpoch(epoch: Long) {
        brokenEpoch = epoch
        lastFreshMonotonic = 0L
        publish()
    }

    @Synchronized
    fun ingest(t: VehicleTelemetry, rideID: String, linkEpoch: Long) {
        if (this.rideID != rideID || linkEpoch == brokenEpoch) return
        val now = SystemClock.elapsedRealtime()
        val utcNow = System.currentTimeMillis()
        receiveSeq += 1
        val seq = receiveSeq

        fun number(key: String, value: Double?) {
            if (value != null) numbers[key] = Sample(value, seq, now, utcNow, linkEpoch)
        }

        fun text(key: String, value: String?) {
            if (value != null) texts[key] = TextSample(value, seq, now, utcNow, linkEpoch)
        }

        number("speedKmh", t.speedKmh)
        number("socPercent", t.socPercent)
        number("rangeKm", t.rangeKm)
        number("odometerKm", t.odometerKm)
        number("packVoltage", t.packVoltage)
        number("packCurrent", t.packCurrent)
        number("packTempC", t.packTempC)
        number("mcsTempC", t.mcsTempC)
        number("internalBatteryV", t.internalBatteryV)
        number("externalBatteryV", t.externalBatteryV)
        number("thermalRunaway", t.thermalRunaway?.let { if (it) 1.0 else 0.0 })
        number("internalCharging", t.internalCharging?.let { if (it) 1.0 else 0.0 })
        number("gsmSignal", t.gsmSignal?.toDouble())
        number("ignitionOn", t.ignitionOn?.let { if (it) 1.0 else 0.0 })
        number("wheelLocked", t.wheelLocked?.let { if (it) 1.0 else 0.0 })
        text("bmsState", t.bmsState)
        text("mcuState", t.mcuState)
        text("operatingMode", t.operatingMode)

        val odometer = t.odometerKm
        if (odometer != null) {
            if (tripStartOdometerKm == null) tripStartOdometerKm = odometer
            tripKm = maxOf(0.0, kotlin.math.round((odometer - tripStartOdometerKm!!) * 10) / 10)
        }
        lastFreshMonotonic = now
        publish()
    }

    /** True when a fresh report arrived within the Live window and the link is not known broken. */
    fun isLive(): Boolean =
        lastFreshMonotonic > 0L && SystemClock.elapsedRealtime() - lastFreshMonotonic <= STALE_AFTER_MS

    /** Re-applies staleness (called by the freshness ticker). Delivers every freshness change to all surfaces. */
    @Synchronized
    fun publish() {
        val now = SystemClock.elapsedRealtime()

        fun fresh(key: String): Sample? {
            val sample = numbers[key] ?: return null
            if (sample.linkEpoch == brokenEpoch) return null
            if (now - sample.monotonicMillis > STALE_AFTER_MS) return null
            return sample
        }

        fun freshText(key: String): String? {
            val sample = texts[key] ?: return null
            if (sample.linkEpoch == brokenEpoch) return null
            if (now - sample.monotonicMillis > STALE_AFTER_MS) return null
            return sample.value
        }

        val freshest: TimedSample? = (numbers.values + texts.values).filter { it.linkEpoch != brokenEpoch && now - it.monotonicMillis <= STALE_AFTER_MS }
            .maxByOrNull { it.monotonicMillis }
        if (freshest == null) {
            _snapshot.value = null
            return
        }

        val odometer = fresh("odometerKm")?.value

        val merged = VehicleTelemetry(
            speedKmh = fresh("speedKmh")?.value,
            socPercent = fresh("socPercent")?.value,
            rangeKm = fresh("rangeKm")?.value,
            odometerKm = odometer,
            // The trip reading keeps its own freshness: it survives a reconnect (baseline kept).
            tripKm = if (odometer != null) tripKm else null,
            packVoltage = fresh("packVoltage")?.value,
            packCurrent = fresh("packCurrent")?.value,
            packTempC = fresh("packTempC")?.value,
            bmsState = freshText("bmsState"),
            thermalRunaway = fresh("thermalRunaway")?.let { it.value != 0.0 },
            mcsTempC = fresh("mcsTempC")?.value,
            mcuState = freshText("mcuState"),
            operatingMode = freshText("operatingMode"),
            internalBatteryV = fresh("internalBatteryV")?.value,
            externalBatteryV = fresh("externalBatteryV")?.value,
            internalCharging = fresh("internalCharging")?.let { it.value != 0.0 },
            gsmSignal = fresh("gsmSignal")?.value?.toInt(),
            ignitionOn = fresh("ignitionOn")?.let { it.value != 0.0 },
            wheelLocked = fresh("wheelLocked")?.let { it.value != 0.0 },
            // Actual receive time of the freshest sample — never a render-time overwrite.
            updatedAt = freshest.utcMillis,
        )
        _snapshot.value = merged.copy(faultActive = isFaultActive(merged))
    }
}
