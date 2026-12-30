import Foundation

/// JSON calls to the Dogasur API. Request bodies are never logged — they contain passwords.
final class AuthApiClient: @unchecked Sendable {
    private static let requestTimeoutSeconds: TimeInterval = 15

    private let baseUrl: String
    private let tokens: any TokenStore
    private let logger: any Logger
    private let clientVersion: String
    private let session: URLSession

    init(baseUrl: String, tokens: any TokenStore, logger: any Logger, clientVersion: String) {
        self.baseUrl = baseUrl
        self.tokens = tokens
        self.logger = logger
        self.clientVersion = clientVersion
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = AuthApiClient.requestTimeoutSeconds
        self.session = URLSession(configuration: configuration)
    }

    private struct ErrorBody: Decodable {
        let message: String?
        let signupsOpen: Bool?
    }

    func requireToken() async throws -> String {
        guard let stored = tokens.read() else {
            throw AuthRejected("That sign-in expired. Sign in again.", signupsOpen: false, signedOut: true)
        }
        return stored.token
    }

    func authorized<T: Decodable>(_ method: String, _ path: String, body: (any Encodable)? = nil) async throws -> T {
        try await send(method, path, body: body, token: requireToken())
    }

    func send<T: Decodable>(_ method: String, _ path: String, body: (any Encodable)? = nil, token: String? = nil) async throws -> T {
        var request = URLRequest(url: URL(string: baseUrl + path)!)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue(clientVersion, forHTTPHeaderField: "X-Dogasur-Version")
        if let body {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONEncoder().encode(AnyEncodable(body))
        }
        if let token {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        logger.cmd("\(method) \(path)")

        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch {
            logger.error("auth: \(method) \(path) \((error as? URLError)?.code == .timedOut ? "timed out" : "unreachable")")
            throw AuthUnavailable()
        }
        guard let http = response as? HTTPURLResponse else {
            throw AuthUnavailable()
        }

        if (200 ..< 300).contains(http.statusCode) {
            if data.isEmpty {
                if T.self == EmptyResponse.self, let empty = EmptyResponse() as? T {
                    return empty
                }
                logger.error("auth: \(method) \(path) \(http.statusCode) had an empty body")
                throw AuthUnavailable()
            }
            do {
                return try JSONDecoder().decode(T.self, from: data)
            } catch {
                logger.error("auth: \(method) \(path) \(http.statusCode) was not JSON")
                throw AuthUnavailable()
            }
        }

        let errorBody = data.isEmpty ? nil : try? JSONDecoder().decode(ErrorBody.self, from: data)
        let message = errorBody?.message ?? "That did not finish. Try again."
        logger.warn("auth: \(method) \(path) \(http.statusCode)")
        if http.statusCode >= 500 {
            throw AuthUnavailable(message)
        }
        let signedOut = http.statusCode == 401 && token != nil
        if signedOut {
            tokens.clear()
        }
        throw AuthRejected(message, signupsOpen: errorBody?.signupsOpen ?? false, signedOut: signedOut)
    }
}

/// For endpoints that answer `200 OK` with no JSON body.
struct EmptyResponse: Decodable {}

private struct AnyEncodable: Encodable {
    private let encodeClosure: (Encoder) throws -> Void

    init(_ wrapped: any Encodable) {
        self.encodeClosure = wrapped.encode(to:)
    }

    func encode(to encoder: Encoder) throws {
        try encodeClosure(encoder)
    }
}
