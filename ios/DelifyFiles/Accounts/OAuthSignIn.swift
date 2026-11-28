import Foundation
import AuthenticationServices
import CryptoKit
import UIKit

struct OAuthAuthorization: Sendable {
    let code: String
    let codeVerifier: String
    let redirectUri: String
    /// True when the server relay completed the provider exchange and `code` is a
    /// one-time Delify code to redeem instead of a provider authorization code.
    var viaRelay: Bool = false
}

enum OAuthError: Error, LocalizedError, Sendable, Equatable {
    case providerNotConfigured
    case invalidAuthorizationURL
    case couldNotStart
    case cancelled
    case missingCode
    case stateMismatch

    var errorDescription: String? {
        switch self {
        case .providerNotConfigured:
            return "Nhà cung cấp đăng nhập này chưa được cấu hình trên máy chủ"
        case .invalidAuthorizationURL:
            return "URL uỷ quyền của nhà cung cấp không hợp lệ"
        case .couldNotStart:
            return "Không mở được phiên đăng nhập hệ thống"
        case .cancelled:
            return "Đã huỷ đăng nhập"
        case .missingCode:
            return "Nhà cung cấp không trả về mã uỷ quyền"
        case .stateMismatch:
            return "Callback OAuth không khớp state"
        }
    }
}

/// PKCE (RFC 7636) helpers shared with tests.
enum PKCE {
    static let unreserved = Array(
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
    )

    static func makeVerifier(length: Int = 64) -> String {
        (0..<length).map { _ in unreserved.randomElement() ?? "a" }.map(String.init).joined()
    }

    static func challenge(for verifier: String) -> String {
        let digest = SHA256.hash(data: Data(verifier.utf8))
        return Data(digest)
            .base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

/// Drives `ASWebAuthenticationSession` and captures the `delifyfiles://auth/callback`
/// authorization code.
@MainActor
final class OAuthSignIn: NSObject, ASWebAuthenticationPresentationContextProviding {
    static let callbackScheme = "delifyfiles"
    static let redirectUri = "delifyfiles://auth/callback"

    private var session: ASWebAuthenticationSession?

    /// Google rejects custom-scheme redirect URIs, so the server relay owns the callback.
    static func requiresRelay(_ providerId: String) -> Bool {
        providerId.lowercased() == "google"
    }

    /// Runs the relay flow: the app opens the provider URL minted by the server, then
    /// captures the one-time code returned on the app scheme.
    func authorizeViaRelay(provider: SyncProvider, start: RelayStart) async throws -> OAuthAuthorization {
        guard !start.url.isEmpty, let url = URL(string: start.url) else {
            throw OAuthError.invalidAuthorizationURL
        }
        return try await withCheckedThrowingContinuation { continuation in
            let box = ContinuationBox()
            let session = ASWebAuthenticationSession(
                url: url,
                callbackURLScheme: Self.callbackScheme
            ) { callbackURL, error in
                guard box.finish() else { return }
                if let error {
                    let ns = error as NSError
                    if ns.domain == ASWebAuthenticationSessionErrorDomain,
                       ns.code == ASWebAuthenticationSessionError.canceledLogin.rawValue {
                        continuation.resume(throwing: OAuthError.cancelled)
                    } else {
                        continuation.resume(throwing: error)
                    }
                    return
                }
                guard let callbackURL,
                      let callback = URLComponents(url: callbackURL, resolvingAgainstBaseURL: false),
                      let code = callback.queryItems?.first(where: { $0.name == "code" })?.value,
                      !code.isEmpty else {
                    continuation.resume(throwing: OAuthError.missingCode)
                    return
                }
                let returned = callback.queryItems?.first(where: { $0.name == "state" })?.value ?? ""
                guard returned == start.state else {
                    continuation.resume(throwing: OAuthError.stateMismatch)
                    return
                }
                continuation.resume(
                    returning: OAuthAuthorization(
                        code: code,
                        codeVerifier: "",
                        redirectUri: Self.redirectUri,
                        viaRelay: true
                    )
                )
            }
            session.presentationContextProvider = self
            session.prefersEphemeralWebBrowserSession = false
            self.session = session
            if !session.start() {
                _ = box.finish()
                continuation.resume(throwing: OAuthError.couldNotStart)
            }
        }
    }

    func authorize(provider: SyncProvider) async throws -> OAuthAuthorization {
        guard !provider.authorizationEndpoint.isEmpty, !provider.clientId.isEmpty else {
            throw OAuthError.providerNotConfigured
        }
        let verifier = PKCE.makeVerifier()
        let challenge = PKCE.challenge(for: verifier)
        let state = PKCE.makeVerifier(length: 32)

        guard var components = URLComponents(string: provider.authorizationEndpoint) else {
            throw OAuthError.invalidAuthorizationURL
        }
        var items = components.queryItems ?? []
        for (name, value) in provider.extraParams where !name.isEmpty {
            items.removeAll { $0.name == name }
            items.append(URLQueryItem(name: name, value: value))
        }
        let required: [(String, String)] = [
            ("response_type", "code"),
            ("client_id", provider.clientId),
            ("redirect_uri", Self.redirectUri),
            ("scope", provider.scopes.joined(separator: " ")),
            ("state", state),
            ("code_challenge", challenge),
            ("code_challenge_method", "S256"),
        ]
        for (name, value) in required {
            items.removeAll { $0.name == name }
            items.append(URLQueryItem(name: name, value: value))
        }
        components.queryItems = items
        guard let url = components.url else { throw OAuthError.invalidAuthorizationURL }

        return try await withCheckedThrowingContinuation { continuation in
            let box = ContinuationBox()
            let session = ASWebAuthenticationSession(
                url: url,
                callbackURLScheme: Self.callbackScheme
            ) { callbackURL, error in
                guard box.finish() else { return }
                if let error {
                    let ns = error as NSError
                    if ns.domain == ASWebAuthenticationSessionErrorDomain,
                       ns.code == ASWebAuthenticationSessionError.canceledLogin.rawValue {
                        continuation.resume(throwing: OAuthError.cancelled)
                    } else {
                        continuation.resume(throwing: error)
                    }
                    return
                }
                guard let callbackURL,
                      let callback = URLComponents(url: callbackURL, resolvingAgainstBaseURL: false),
                      let code = callback.queryItems?.first(where: { $0.name == "code" })?.value,
                      !code.isEmpty else {
                    continuation.resume(throwing: OAuthError.missingCode)
                    return
                }
                if let returnedState = callback.queryItems?.first(where: { $0.name == "state" })?.value,
                   returnedState != state {
                    continuation.resume(throwing: OAuthError.stateMismatch)
                    return
                }
                continuation.resume(returning: OAuthAuthorization(
                    code: code,
                    codeVerifier: verifier,
                    redirectUri: Self.redirectUri
                ))
            }
            session.presentationContextProvider = self
            session.prefersEphemeralWebBrowserSession = false
            self.session = session
            if !session.start() {
                self.session = nil
                if box.finish() {
                    continuation.resume(throwing: OAuthError.couldNotStart)
                }
            }
        }
    }

    nonisolated func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        MainActor.assumeIsolated {
            let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
            return scene?.keyWindow ?? ASPresentationAnchor()
        }
    }
}

/// Guards the one-shot continuation against a duplicate completion.
private final class ContinuationBox: @unchecked Sendable {
    private let lock = NSLock()
    private var finished = false

    func finish() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if finished { return false }
        finished = true
        return true
    }
}
