import Foundation
import SwiftUI

/// Opens the system share sheet for the log file stored on the device.
@MainActor
final class ShareLogsStore: ObservableObject {
    @Published var sharing = false
    @Published var error: String?
    @Published var shareURL: URL?

    private let fileLogStore: FileLogStore
    private var busy = false

    init(fileLogStore: FileLogStore) {
        self.fileLogStore = fileLogStore
    }

    func share() {
        guard !busy else { return }
        busy = true
        sharing = true
        error = nil
        Task {
            defer {
                busy = false
                sharing = false
            }
            if let url = fileLogStore.logFileForSharing() {
                shareURL = url
            } else {
                error = "No log lines recorded yet."
            }
        }
    }
}

/// UIActivityViewController for the log file (streams the file; never loads it into memory).
struct ActivityShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}
