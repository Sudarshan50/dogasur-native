import Foundation

/// Copy to `Secrets.swift` and fill in real values for local builds.
/// CI generates `Secrets.swift` from GitHub Secrets — never commit the real file.
enum Secrets {
    static let authApiUrl = "http://127.0.0.1:8787"
    static let logSharePassword = ""
    static let ycDefaultKeyHex = ""
    static let yumaSdkKeyHex = ""
    static let yumaSdkNonceHex = ""
}
