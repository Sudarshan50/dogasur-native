import Foundation

/// The useAuth port: restores the saved sign-in and runs every account action.
@MainActor
final class AuthStore: ObservableObject {
    @Published var snapshot: AuthSnapshot?
    @Published var ready = false
    @Published var busy = false
    @Published var error: String?
    @Published var unreadable = false

    private let auth: any AuthGateway

    init(auth: any AuthGateway) {
        self.auth = auth
    }

    func restoreOnLaunch() {
        guard !ready else { return }
        Task {
            do {
                let next = try await auth.restore()
                snapshot = next
                ready = true
            } catch {
                if let rejected = error as? AuthRejected {
                    unreadable = false
                    self.error = rejected.message
                    snapshot = AuthSnapshot(session: nil, signupsOpen: rejected.signupsOpen, accounts: [])
                } else {
                    self.error = message(for: error)
                    unreadable = true
                    snapshot = AuthSnapshot(session: nil, signupsOpen: false, accounts: [])
                }
                ready = true
            }
        }
    }

    private func run(_ action: @escaping () async throws -> AuthSnapshot) {
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do {
                snapshot = try await action()
                unreadable = false
            } catch {
                if let rejected = error as? AuthRejected, rejected.signedOut {
                    snapshot = AuthSnapshot(session: nil, signupsOpen: rejected.signupsOpen, accounts: [])
                }
                self.error = message(for: error)
            }
        }
    }

    private func message(for error: any Error) -> String {
        if let unavailable = error as? AuthUnavailable { return unavailable.message }
        if let rejected = error as? AuthRejected { return rejected.message }
        if let failure = error as? AuthFailure { return failure.message }
        return "That did not finish. Try again."
    }

    func clearError() {
        error = nil
    }

    func signIn(id: String, password: String) {
        run { try await self.auth.signIn(id: id, password: password) }
    }

    func signUp(_ input: NewAccountInput) {
        run { try await self.auth.signUp(input) }
    }

    func setSignupsOpen(_ open: Bool) {
        run { try await self.auth.setSignupsOpen(open) }
    }

    func setBanned(id: String, banned: Bool) {
        run { try await self.auth.setBanned(id: id, banned: banned) }
    }

    func deleteAccount(id: String) {
        run { try await self.auth.deleteAccount(id: id) }
    }

    func signOut() {
        run { try await self.auth.signOut() }
    }

    func retry() {
        run { try await self.auth.restore() }
    }
}
