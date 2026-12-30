import Foundation

/// Sign-in, rider sign-up, and the admin controls. The screen never chooses a role.
public protocol AuthGateway: AnyObject, Sendable {
    func restore() async throws -> AuthSnapshot
    func signIn(id: String, password: String) async throws -> AuthSnapshot
    func signUp(_ input: NewAccountInput) async throws -> AuthSnapshot
    func setSignupsOpen(_ open: Bool) async throws -> AuthSnapshot
    func setBanned(id: String, banned: Bool) async throws -> AuthSnapshot
    func deleteAccount(id: String) async throws -> AuthSnapshot
    func signOut() async throws -> AuthSnapshot
}

/// The signed-in token for this phone. The password is never stored.
public protocol TokenStore: AnyObject, Sendable {
    func read() -> StoredToken?
    func write(_ token: StoredToken)
    func clear()
}

public struct StoredToken: Codable, Equatable, Sendable {
    public let token: String
    public let expiresAt: String

    public init(token: String, expiresAt: String) {
        self.token = token
        self.expiresAt = expiresAt
    }
}
