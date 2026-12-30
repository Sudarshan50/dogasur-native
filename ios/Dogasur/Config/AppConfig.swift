import Foundation

/// Environment values. CI replaces the placeholders at build time
/// (see `.github/workflows/ios.yml`); for local builds, edit them here.
/// Never commit real values.
enum Secrets {
    static let authApiUrl = "__AUTH_API_URL__"
    static let logSharePassword = "__LOG_SHARE_PASSWORD__"
    static let ycDefaultKeyHex = "__YC_DEFAULT_KEY_HEX__"
    static let yumaSdkKeyHex = "__YUMA_SDK_KEY_HEX__"
    static let yumaSdkNonceHex = "__YUMA_SDK_NONCE_HEX__"
}

/// Runtime configuration — the single source of truth (SRP).
enum AppConfig {
    /// Dogasur auth/rides API (no trailing slash).
    static let authApiUrl = Secrets.authApiUrl

    /// BLE GATT service (Nordic UART) that exposes the lock characteristic.
    static let bleServiceUuid = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
    /// BLE GATT characteristic to write commands to.
    static let bleCharacteristicUuid = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
    /// BLE GATT characteristic carrying notifications (responses from the lock).
    static let bleReadCharacteristicUuid = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"
    /// GATT write mode.
    static let bleWriteType: BleWriteType = .withoutResponse

    /// How long (ms) to scan for the peripheral before giving up.
    static let scanTimeoutMs: Int64 = 10_000
    /// How long (ms) to wait for a single BLE application reply before failing.
    static let responseTimeoutMs: Int64 = 15_000
    /// Settle delay (ms) after subscribing before the first write (CCCD enable completes).
    static let notifySetupDelayMs: Int64 = 700

    /// Casual gate before Share logs. Bundled, so it only stops a casual tap.
    static let logSharePassword = Secrets.logSharePassword

    /// Release version sent to the Dogasur API (`X-Dogasur-Version`).
    static let clientVersion = "3.0.1"
}


