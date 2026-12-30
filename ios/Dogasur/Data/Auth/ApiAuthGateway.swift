import Foundation

/// Talks to the Dogasur auth API.
final class ApiAuthGateway: AuthGateway, @unchecked Sendable {
    private let api: AuthApiClient
    private let tokens: any TokenStore
    private let logger: any Logger

    init(api: AuthApiClient, tokens: any TokenStore, logger: any Logger) {
        self.api = api
        self.tokens = tokens
        self.logger = logger
    }

    private struct IssuedSession: Decodable {
        let token: String
        let expiresAt: String
        let snapshot: AuthSnapshot
    }

    private struct SignupsConfig: Decodable {
        let signupsOpen: Bool
    }

    private struct SignInBody: Encodable {
        let id: String
        let password: String
    }

    private struct SignUpBody: Encodable {
        let id: String
        let name: String
        let password: String
    }

    private struct OpenBody: Encodable {
        let open: Bool
    }

    private struct BanBody: Encodable {
        let id: String
        let banned: Bool
    }

    private struct DeleteBody: Encodable {
        let id: String
    }

    func restore() async throws -> AuthSnapshot {
        guard let stored = tokens.read(), (RideTimeFormat.parseISODate(stored.expiresAt) ?? 0) > epochMs() else {
            if tokens.read() != nil {
                tokens.clear()
            }
            return try await signedOut()
        }
        do {
            return try await api.send("GET", "/v1/auth/session", token: stored.token)
        } catch {
            if error is AuthRejected {
                tokens.clear()
            }
            throw error
        }
    }

    func signIn(id: String, password: String) async throws -> AuthSnapshot {
        let issued: IssuedSession = try await api.send("POST", "/v1/auth/sign-in", body: SignInBody(id: id, password: password))
        tokens.write(StoredToken(token: issued.token, expiresAt: issued.expiresAt))
        logger.info("auth: signed in")
        return issued.snapshot
    }

    func signUp(_ input: NewAccountInput) async throws -> AuthSnapshot {
        let issued: IssuedSession = try await api.send("POST", "/v1/auth/sign-up", body: SignUpBody(id: input.id, name: input.name, password: input.password))
        tokens.write(StoredToken(token: issued.token, expiresAt: issued.expiresAt))
        logger.info("auth: account created")
        return issued.snapshot
    }

    func setSignupsOpen(_ open: Bool) async throws -> AuthSnapshot {
        try await api.authorized("POST", "/v1/admin/signups", body: OpenBody(open: open))
    }

    func setBanned(id: String, banned: Bool) async throws -> AuthSnapshot {
        try await api.authorized("POST", "/v1/admin/ban", body: BanBody(id: id, banned: banned))
    }

    func deleteAccount(id: String) async throws -> AuthSnapshot {
        try await api.authorized("POST", "/v1/admin/delete", body: DeleteBody(id: id))
    }

    func signOut() async throws -> AuthSnapshot {
        let stored = tokens.read()
        tokens.clear()
        if let stored {
            let _: EmptyResponse? = try? await api.send("POST", "/v1/auth/sign-out", token: stored.token)
        }
        logger.info("auth: signed out")
        do {
            return try await signedOut()
        } catch {
            return AuthSnapshot(session: nil, signupsOpen: false, accounts: [])
        }
    }

    private func signedOut() async throws -> AuthSnapshot {
        let config: SignupsConfig = try await api.send("GET", "/v1/auth/config")
        return AuthSnapshot(session: nil, signupsOpen: config.signupsOpen, accounts: [])
    }
}
