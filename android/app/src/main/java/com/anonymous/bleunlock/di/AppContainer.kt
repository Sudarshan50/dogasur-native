package com.anonymous.bleunlock.di

import android.content.Context
import com.anonymous.bleunlock.BuildConfig
import com.anonymous.bleunlock.data.auth.ApiAuthGateway
import com.anonymous.bleunlock.data.auth.AuthApiClient
import com.anonymous.bleunlock.data.auth.TokenStore
import com.anonymous.bleunlock.data.ble.GattClient
import com.anonymous.bleunlock.data.rides.ApiRideGateway
import com.anonymous.bleunlock.domain.interfaces.AuthGateway
import com.anonymous.bleunlock.domain.interfaces.RideGateway
import com.anonymous.bleunlock.domain.models.BleWriteTarget
import com.anonymous.bleunlock.domain.models.BleWriteType
import com.anonymous.bleunlock.infrastructure.logging.FileLogStore
import com.anonymous.bleunlock.infrastructure.logging.LogBus
import com.anonymous.bleunlock.services.BleConfig
import com.anonymous.bleunlock.services.IntentJournal
import com.anonymous.bleunlock.services.ReportOutbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Composition root. Concrete implementations are wired only here. */
class AppContainer(context: Context) {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val logger = LogBus()
    val logStore = FileLogStore(context, logger, appScope)

    val radio = GattClient(context, logger)

    val bleConfig = BleConfig(
        target = BleWriteTarget(BuildConfig.BLE_SERVICE_UUID, BuildConfig.BLE_WRITE_CHARACTERISTIC_UUID),
        readCharacteristicUuid = BuildConfig.BLE_READ_CHARACTERISTIC_UUID,
        writeType = if (BuildConfig.BLE_WRITE_TYPE == "withResponse") BleWriteType.WITH_RESPONSE else BleWriteType.WITHOUT_RESPONSE,
        scanTimeoutMs = BuildConfig.SCAN_TIMEOUT_MS,
        responseTimeoutMs = BuildConfig.RESPONSE_TIMEOUT_MS,
        notifySetupDelayMs = BuildConfig.NOTIFY_SETUP_DELAY_MS,
    )

    private val tokens = TokenStore(context, logger)
    private val api = AuthApiClient(
        baseUrl = BuildConfig.AUTH_API_URL.trimEnd('/'),
        tokens = tokens,
        logger = logger,
        clientVersion = BuildConfig.CLIENT_VERSION,
    )
    val auth: AuthGateway = ApiAuthGateway(api, tokens, logger)
    val rides: RideGateway = ApiRideGateway(api)

    val journal = IntentJournal(context, logger)
    val outbox = ReportOutbox(context, rides, logger, appScope)

    val logSharePassword: String = BuildConfig.LOG_SHARE_PASSWORD
}
