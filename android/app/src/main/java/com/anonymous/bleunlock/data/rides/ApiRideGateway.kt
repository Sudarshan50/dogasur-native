package com.anonymous.bleunlock.data.rides

import com.anonymous.bleunlock.data.auth.AuthApiClient
import com.anonymous.bleunlock.domain.interfaces.RideGateway
import com.anonymous.bleunlock.domain.models.RideLog
import com.anonymous.bleunlock.domain.models.RideRecord
import com.anonymous.bleunlock.domain.models.RideStart
import org.json.JSONObject

class ApiRideGateway(
    private val api: AuthApiClient,
) : RideGateway {

    override suspend fun start(ride: RideStart): String {
        val body = JSONObject()
            .put("deviceName", ride.deviceName)
            .put("deviceId", ride.deviceId)
            .put("startedAgoMs", maxOf(0L, System.currentTimeMillis() - ride.startedAt))
        return api.authorized("POST", "/v1/rides/start", body) { json ->
            requireNotNull(json?.getJSONObject("ride")) { "ride start response was empty" }.getString("id")
        }
    }

    override suspend fun stop(rideId: String, endedAt: Long) {
        val body = JSONObject()
            .put("rideId", rideId)
            .put("endedAgoMs", maxOf(0L, System.currentTimeMillis() - endedAt))
        api.authorized("POST", "/v1/rides/stop", body) { }
    }

    override suspend fun status(rideId: String): RideRecord =
        api.authorized("POST", "/v1/rides/status", JSONObject().put("rideId", rideId)) { json ->
            decodeRide(requireNotNull(json?.getJSONObject("ride")) { "ride status response was empty" })
        }

    override suspend fun list(): RideLog =
        api.authorized("GET", "/v1/admin/rides", null, ::decodeRideLog)

    override suspend fun mine(): RideLog =
        api.authorized("GET", "/v1/rides/mine", null, ::decodeRideLog)

    override suspend fun end(rideId: String) {
        api.authorized("POST", "/v1/admin/rides/end", JSONObject().put("rideId", rideId)) { }
    }
}

fun decodeRide(json: JSONObject): RideRecord = RideRecord(
    id = json.getString("id"),
    riderId = json.getString("riderId"),
    riderName = json.getString("riderName"),
    deviceName = json.getString("deviceName"),
    startedAt = json.getString("startedAt"),
    endedAt = if (json.isNull("endedAt")) null else json.getString("endedAt"),
)

fun decodeRideLog(json: JSONObject?): RideLog {
    requireNotNull(json) { "ride log response was empty" }
    fun rides(key: String): List<RideRecord> {
        val array = json.optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).map { decodeRide(array.getJSONObject(it)) }
    }
    return RideLog(
        active = rides("active"),
        history = rides("history"),
        serverTime = json.optString("serverTime"),
    )
}
