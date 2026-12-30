import Foundation

public enum Role: String, Codable, Sendable {
    case admin
    case user
}

public struct PublicAccount: Codable, Equatable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let role: Role
    public let banned: Bool
}

public struct Session: Codable, Equatable, Sendable {
    public let id: String
    public let name: String
    public let role: Role
}

public struct AuthSnapshot: Codable, Equatable, Sendable {
    public let session: Session?
    public let signupsOpen: Bool
    public let accounts: [PublicAccount]

    public init(session: Session?, signupsOpen: Bool, accounts: [PublicAccount]) {
        self.session = session
        self.signupsOpen = signupsOpen
        self.accounts = accounts
    }
}

public struct NewAccountInput: Sendable {
    public let id: String
    public let name: String
    public let password: String

    public init(id: String, name: String, password: String) {
        self.id = id
        self.name = name
        self.password = password
    }
}

/// A failure the person can act on. The message is safe to show.
public struct AuthFailure: Error, Equatable {
    public let message: String

    public init(_ message: String) {
        self.message = message
    }
}

/// The API refused the call and told us whether sign-up is open.
public struct AuthRejected: Error, Equatable {
    public let message: String
    public let signupsOpen: Bool
    /// The stored sign-in was refused, so the phone is signed out now.
    public let signedOut: Bool

    public init(_ message: String, signupsOpen: Bool, signedOut: Bool = false) {
        self.message = message
        self.signupsOpen = signupsOpen
        self.signedOut = signedOut
    }
}

/// The API could not be reached.
public struct AuthUnavailable: Error, Equatable {
    public let message: String

    public init(_ message: String = "Could not reach Dogasur. Check the connection and try again.") {
        self.message = message
    }
}
