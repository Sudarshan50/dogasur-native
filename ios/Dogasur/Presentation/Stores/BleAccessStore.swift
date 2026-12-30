import Foundation
import UIKit

enum BleAccessStatus: String {
    case checking
    case ready
    case denied
    case off
    case unsupported
}

/// The useBleAccess port. The system dialog is the permission UI; this keeps the result
/// so the screen can offer Settings when the prompt was dismissed.
@MainActor
final class BleAccessStore: ObservableObject {
    @Published var status: BleAccessStatus = .checking

    var message: String? {
        switch status {
        case .denied: return "Bluetooth permission was denied. Allow it in Settings, then come back."
        case .off: return "Turn it on to look for a Dogasur."
        case .unsupported: return "This device does not support Bluetooth."
        case .ready, .checking: return nil
        }
    }

    private let ble: any BleClient

    init(ble: any BleClient) {
        self.ble = ble
    }

    func prepare() {
        Task {
            status = .checking
            let readiness = await ble.prepare()
            status = BleAccessStatus(rawValue: readiness.rawValue) ?? .checking
        }
    }

    /// Re-check when returning from Settings (only while stuck in a non-ready state).
    func recheckOnForeground() {
        guard status != .ready, status != .checking else { return }
        prepare()
    }

    func allow() {
        if status == .denied {
            if let url = URL(string: UIApplication.openSettingsURLString) {
                UIApplication.shared.open(url)
            }
            return
        }
        prepare()
    }
}
