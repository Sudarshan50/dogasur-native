import Foundation

public struct BleDevice: Equatable, Sendable, Identifiable {
    public let id: String
    public let name: String?
    public let rssi: Int?

    public init(id: String, name: String?, rssi: Int?) {
        self.id = id
        self.name = name
        self.rssi = rssi
    }
}

public struct BleWriteTarget: Sendable {
    public let serviceUuid: String
    public let characteristicUuid: String

    public init(serviceUuid: String, characteristicUuid: String) {
        self.serviceUuid = serviceUuid
        self.characteristicUuid = characteristicUuid
    }
}

public enum CryptoMode: String, CaseIterable, Sendable, Codable {
    case ccmK1 = "ccm-k1"
    case ccmK2 = "ccm-k2"
    case cbcK2Zero = "cbc-k2-zero"
    case cbcK2Pkcs7 = "cbc-k2-pkcs7"
    case cbcK1Zero = "cbc-k1-zero"
    case cbcK1Pkcs7 = "cbc-k1-pkcs7"

    var isCcm: Bool { rawValue.hasPrefix("ccm") }
    var isK1: Bool { rawValue.hasPrefix("ccm-k1") || rawValue.hasPrefix("cbc-k1") }
    var usesPkcs7: Bool { rawValue.hasSuffix("pkcs7") }

    /// The cipher stack the nearby unlock/lock sequence uses.
    public static let working: CryptoMode = .ccmK1
}

public struct UnlockResult: Sendable {
    public let deviceId: String
    public let deviceName: String?

    public init(deviceId: String, deviceName: String?) {
        self.deviceId = deviceId
        self.deviceName = deviceName
    }
}
