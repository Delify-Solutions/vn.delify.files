import Foundation
import CryptoKit

/// Account returned by the sync service.
struct SyncUser: Codable, Sendable, Equatable, Identifiable {
    var id: String = ""
    var email: String = ""
    var displayName: String?
    var createdAt: Int64 = 0

    private enum CodingKeys: String, CodingKey {
        case id, email, displayName, createdAt
    }

    init(id: String = "", email: String = "", displayName: String? = nil, createdAt: Int64 = 0) {
        self.id = id
        self.email = email
        self.displayName = displayName
        self.createdAt = createdAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        email = try c.decodeIfPresent(String.self, forKey: .email) ?? ""
        displayName = try c.decodeIfPresent(String.self, forKey: .displayName)
        createdAt = try c.decodeIfPresent(Int64.self, forKey: .createdAt) ?? 0
    }
}

/// Revision, vault salt and quota information for the signed-in account.
struct SyncState: Codable, Sendable, Equatable {
    var revision: Int64 = 0
    var vaultSalt: String?
    var updatedAt: Int64 = 0
    var quotaBytes: Int64 = 0
    var usedBytes: Int64 = 0

    private enum CodingKeys: String, CodingKey {
        case revision, vaultSalt, updatedAt, quotaBytes, usedBytes
    }

    init(
        revision: Int64 = 0,
        vaultSalt: String? = nil,
        updatedAt: Int64 = 0,
        quotaBytes: Int64 = 0,
        usedBytes: Int64 = 0
    ) {
        self.revision = revision
        self.vaultSalt = vaultSalt
        self.updatedAt = updatedAt
        self.quotaBytes = quotaBytes
        self.usedBytes = usedBytes
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        revision = try c.decodeIfPresent(Int64.self, forKey: .revision) ?? 0
        vaultSalt = try c.decodeIfPresent(String.self, forKey: .vaultSalt)
        updatedAt = try c.decodeIfPresent(Int64.self, forKey: .updatedAt) ?? 0
        quotaBytes = try c.decodeIfPresent(Int64.self, forKey: .quotaBytes) ?? 0
        usedBytes = try c.decodeIfPresent(Int64.self, forKey: .usedBytes) ?? 0
    }
}

/// OAuth provider advertised by `GET /auth/providers`.
/// Provider URL produced by the server OAuth relay.
struct RelayStart: Codable, Sendable {
    var state: String = ""
    var url: String = ""
}

struct SyncProvider: Codable, Sendable, Equatable, Identifiable {
    var id: String = ""
    var displayName: String = ""
    var clientId: String = ""
    var authorizationEndpoint: String = ""
    var scopes: [String] = []
    var redirectUris: [String] = []
    var extraParams: [String: String] = [:]

    private enum CodingKeys: String, CodingKey {
        case id, displayName, clientId, authorizationEndpoint
        case scopes, redirectUris, extraParams
    }

    init(
        id: String = "",
        displayName: String = "",
        clientId: String = "",
        authorizationEndpoint: String = "",
        scopes: [String] = [],
        redirectUris: [String] = [],
        extraParams: [String: String] = [:]
    ) {
        self.id = id
        self.displayName = displayName
        self.clientId = clientId
        self.authorizationEndpoint = authorizationEndpoint
        self.scopes = scopes
        self.redirectUris = redirectUris
        self.extraParams = extraParams
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        displayName = try c.decodeIfPresent(String.self, forKey: .displayName) ?? ""
        clientId = try c.decodeIfPresent(String.self, forKey: .clientId) ?? ""
        authorizationEndpoint = try c.decodeIfPresent(
            String.self,
            forKey: .authorizationEndpoint
        ) ?? ""
        scopes = try c.decodeIfPresent([String].self, forKey: .scopes) ?? []
        redirectUris = try c.decodeIfPresent([String].self, forKey: .redirectUris) ?? []
        extraParams = try c.decodeIfPresent([String: String].self, forKey: .extraParams) ?? [:]
    }
}

struct AuthResult: Codable, Sendable, Equatable {
    var token: String = ""
    var user: SyncUser = SyncUser()

    private enum CodingKeys: String, CodingKey {
        case token, user
    }

    init(token: String = "", user: SyncUser = SyncUser()) {
        self.token = token
        self.user = user
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        token = try c.decodeIfPresent(String.self, forKey: .token) ?? ""
        user = try c.decodeIfPresent(SyncUser.self, forKey: .user) ?? SyncUser()
    }
}

/// Non-2xx response from the sync service. `revision` is set for `409` manifest
/// conflicts (and for `vault_salt_mismatch`).
struct SyncHttpError: Error, LocalizedError, Sendable, Equatable {
    let status: Int
    let code: String?
    let message: String
    let revision: Int64?

    var isConflict: Bool { status == 409 }
    var isQuotaExceeded: Bool { status == 413 }

    var errorDescription: String? {
        var text = "HTTP \(status)"
        if let code, !code.isEmpty { text += " (\(code))" }
        if !message.isEmpty { text += ": \(message)" }
        if let revision { text += " [revision \(revision)]" }
        return text
    }
}

/// Async/await URLSession client for the Delify sync service.
///
/// The client is an actor so the bearer token and last manifest revision are safe to
/// share between the account UI and the background sync engine.
actor SyncApiClient {
    static let defaultBaseURL = "http://127.0.0.1:8787"
    static let defaultDeviceName = "DeFiles iOS"

    nonisolated let baseURL: URL
    private nonisolated let session: URLSession
    private let decoder: JSONDecoder
    private let encoder: JSONEncoder

    private(set) var token: String?
    /// Revision parsed from the last `GET /sync/manifest` response, `0` for `404`.
    private(set) var lastManifestRevision: Int64 = 0

    init(baseURL: String = SyncApiClient.defaultBaseURL, session: URLSession = .shared) {
        let trimmed = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        let fallback = URL(string: Self.defaultBaseURL)!
        self.baseURL = URL(string: trimmed) ?? fallback
        self.session = session
        self.decoder = JSONDecoder()
        self.encoder = JSONEncoder()
    }

    func setToken(_ value: String?) {
        token = value?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
    }

    func register(
        email: String,
        password: String,
        deviceName: String = SyncApiClient.defaultDeviceName
    ) async throws -> AuthResult {
        try await authenticate(
            path: "auth/register",
            body: CredentialsRequest(email: email, password: password, deviceName: deviceName)
        )
    }

    func login(
        email: String,
        password: String,
        deviceName: String = SyncApiClient.defaultDeviceName
    ) async throws -> AuthResult {
        try await authenticate(
            path: "auth/login",
            body: CredentialsRequest(email: email, password: password, deviceName: deviceName)
        )
    }

    func providers() async throws -> [SyncProvider] {
        let request = try makeRequest(path: "auth/providers", authenticated: false)
        let (data, _) = try await send(request)
        return try decoder.decode(ProvidersResponse.self, from: data).providers
    }

    func oauth(
        provider: String,
        code: String,
        codeVerifier: String,
        redirectUri: String,
        deviceName: String = SyncApiClient.defaultDeviceName
    ) async throws -> AuthResult {
        guard !provider.trimmingCharacters(in: .whitespaces).isEmpty else {
            throw SyncHttpError(status: 0, code: "invalid_provider", message: "Provider is required", revision: nil)
        }
        let request = try makeRequest(
            path: "auth/oauth/\(provider)",
            method: "POST",
            body: try encoder.encode(
                OAuthRequest(
                    code: code,
                    codeVerifier: codeVerifier,
                    redirectUri: redirectUri,
                    deviceName: deviceName
                )
            ),
            contentType: "application/json; charset=utf-8",
            authenticated: false
        )
        let result = try decoder.decode(AuthResult.self, from: try await send(request).0)
        remember(result)
        return result
    }

    /// Starts a relay sign-in on the server (used for providers that reject app schemes).
    func startRelayOAuth(
        provider: String,
        appRedirect: String,
        deviceName: String = SyncApiClient.defaultDeviceName,
        scope: String = ""
    ) async throws -> RelayStart {
        let request = try makeRequest(
            path: "auth/relay/start",
            method: "POST",
            body: try encoder.encode(
                RelayStartRequest(
                    provider: provider,
                    scope: scope,
                    deviceName: deviceName,
                    appRedirect: appRedirect
                )
            ),
            contentType: "application/json; charset=utf-8",
            authenticated: false
        )
        return try decoder.decode(RelayStart.self, from: try await send(request).0)
    }

    /// Redeems the relay's one-time code for the account token.
    func redeemRelay(code: String) async throws -> AuthResult {
        let request = try makeRequest(
            path: "auth/relay/redeem",
            method: "POST",
            body: try encoder.encode(RelayRedeemRequest(code: code)),
            contentType: "application/json; charset=utf-8",
            authenticated: false
        )
        let result = try decoder.decode(AuthResult.self, from: try await send(request).0)
        remember(result)
        return result
    }

    func me() async throws -> SyncUser {
        let (data, _) = try await send(try makeRequest(path: "auth/me"))
        return try decoder.decode(UserResponse.self, from: data).user
    }

    func state() async throws -> SyncState {
        let (data, _) = try await send(try makeRequest(path: "sync/state"))
        return try decoder.decode(SyncState.self, from: data)
    }

    /// Downloads the encrypted manifest. A `404` means this account has no manifest
    /// yet and returns empty data with revision `0`.
    func getManifest() async throws -> Data {
        let request = try makeRequest(path: "sync/manifest")
        let (data, response) = try await sessionResponse(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw SyncHttpError(status: 0, code: "invalid_response", message: "Invalid response", revision: nil)
        }
        if http.statusCode == 404 {
            lastManifestRevision = 0
            return Data()
        }
        try Self.check(http, data: data)
        lastManifestRevision = Self.parseRevision(http.value(forHTTPHeaderField: "ETag")) ?? 0
        return data
    }

    /// Pushes ciphertext with optimistic concurrency. Use `expectedRevision == 0` for
    /// the first push. A stale revision throws `SyncHttpError` with `status == 409`.
    func putManifest(bytes: Data, expectedRevision: Int64, vaultSalt: String?) async throws -> Int64 {
        var request = try makeRequest(
            path: "sync/manifest",
            method: "PUT",
            body: bytes,
            contentType: "application/octet-stream"
        )
        request.setValue("\"\(expectedRevision)\"", forHTTPHeaderField: "If-Match")
        if let vaultSalt, !vaultSalt.isEmpty {
            request.setValue(vaultSalt, forHTTPHeaderField: "X-Vault-Salt")
        }
        let (data, response) = try await sessionResponse(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw SyncHttpError(status: 0, code: "invalid_response", message: "Invalid response", revision: nil)
        }
        try Self.check(http, data: data)
        if let revision = try? decoder.decode(RevisionResponse.self, from: data).revision {
            return revision
        }
        if let revision = Self.parseRevision(http.value(forHTTPHeaderField: "ETag")) {
            return revision
        }
        throw SyncHttpError(
            status: http.statusCode,
            code: "missing_revision",
            message: "Server did not return a revision",
            revision: nil
        )
    }

    /// Uploads immutable ciphertext and returns its content-addressed id.
    func putObject(bytes: Data) async throws -> String {
        let id = SigV4.sha256Hex(bytes)
        var request = try makeRequest(
            path: "sync/objects/\(id)",
            method: "PUT",
            body: bytes,
            contentType: "application/octet-stream"
        )
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        let (data, _) = try await send(request)
        if let parsed = try? decoder.decode(ObjectResponse.self, from: data), !parsed.id.isEmpty {
            return parsed.id
        }
        return id
    }

    /// Streams a ciphertext file to `/sync/objects/{id}` without loading it into memory.
    func putObject(fileAt url: URL, id: String) async throws -> String {
        var request = try makeRequest(
            path: "sync/objects/\(id)",
            method: "PUT",
            contentType: "application/octet-stream"
        )
        request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        let (data, response) = try await session.upload(for: request, fromFile: url)
        guard let http = response as? HTTPURLResponse else {
            throw SyncHttpError(status: 0, code: "invalid_response", message: "Invalid response", revision: nil)
        }
        try Self.check(http, data: data)
        if let parsed = try? decoder.decode(ObjectResponse.self, from: data), !parsed.id.isEmpty {
            return parsed.id
        }
        return id
    }

    func getObject(id: String) async throws -> Data {
        let request = try makeRequest(path: "sync/objects/\(id)")
        return try await send(request).0
    }

    /// SHA-256 of a file, streamed in 1 MiB chunks.
    nonisolated static func sha256Hex(fileAt url: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var hasher = SHA256()
        while true {
            let chunk = try handle.read(upToCount: 1_048_576) ?? Data()
            if chunk.isEmpty { break }
            hasher.update(data: chunk)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }

    // MARK: - Private

    private func authenticate(path: String, body: CredentialsRequest) async throws -> AuthResult {
        let request = try makeRequest(
            path: path,
            method: "POST",
            body: try encoder.encode(body),
            contentType: "application/json; charset=utf-8",
            authenticated: false
        )
        let result = try decoder.decode(AuthResult.self, from: try await send(request).0)
        remember(result)
        return result
    }

    private func remember(_ result: AuthResult) {
        token = result.token.nilIfEmpty
    }

    private func makeRequest(
        path: String,
        method: String = "GET",
        body: Data? = nil,
        contentType: String? = nil,
        authenticated: Bool = true
    ) throws -> URLRequest {
        let url = path.split(separator: "/").reduce(baseURL) { partial, component in
            partial.appendingPathComponent(String(component))
        }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.timeoutInterval = 60
        if let body {
            request.httpBody = body
        }
        if let contentType {
            request.setValue(contentType, forHTTPHeaderField: "Content-Type")
        }
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if authenticated, let token, !token.isEmpty {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        return request
    }

    private func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let (data, response) = try await sessionResponse(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw SyncHttpError(
                status: 0,
                code: "invalid_response",
                message: "Response was not HTTP",
                revision: nil
            )
        }
        try Self.check(http, data: data)
        return (data, http)
    }

    private func sessionResponse(for request: URLRequest) async throws -> (Data, URLResponse) {
        try await session.data(for: request)
    }

    private static func check(_ http: HTTPURLResponse, data: Data) throws {
        guard (200..<300).contains(http.statusCode) else {
            let parsed = try? JSONDecoder().decode(ErrorResponse.self, from: data)
            let revision = parsed?.revision
                ?? parseRevision(http.value(forHTTPHeaderField: "ETag"))
            let code = parsed?.code?.nilIfEmpty
                ?? parsed?.error?.nilIfEmpty
            let message = parsed?.message?.nilIfEmpty
                ?? parsed?.error?.nilIfEmpty
                ?? "HTTP \(http.statusCode)"
            throw SyncHttpError(
                status: http.statusCode,
                code: code,
                message: message,
                revision: revision
            )
        }
    }

    private static func parseRevision(_ etag: String?) -> Int64? {
        guard var value = etag?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else {
            return nil
        }
        if value.hasPrefix("W/") {
            value = String(value.dropFirst(2)).trimmingCharacters(in: .whitespaces)
        }
        if value.count >= 2, value.hasPrefix("\""), value.hasSuffix("\"") {
            value = String(value.dropFirst().dropLast())
        }
        return Int64(value)
    }

    private struct CredentialsRequest: Encodable {
        let email: String
        let password: String
        let deviceName: String
    }

    private struct RelayStartRequest: Encodable {
        let provider: String
        let scope: String
        let deviceName: String
        let appRedirect: String
    }

    private struct RelayRedeemRequest: Encodable {
        let code: String
    }

    private struct OAuthRequest: Encodable {
        let code: String
        let codeVerifier: String
        let redirectUri: String
        let deviceName: String
    }

    private struct ProvidersResponse: Decodable {
        let providers: [SyncProvider]

        private enum CodingKeys: String, CodingKey { case providers }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            providers = try c.decodeIfPresent([SyncProvider].self, forKey: .providers) ?? []
        }
    }

    private struct UserResponse: Decodable {
        let user: SyncUser

        private enum CodingKeys: String, CodingKey { case user }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            user = try c.decodeIfPresent(SyncUser.self, forKey: .user) ?? SyncUser()
        }
    }

    private struct RevisionResponse: Decodable {
        let revision: Int64

        private enum CodingKeys: String, CodingKey { case revision }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            revision = try c.decodeIfPresent(Int64.self, forKey: .revision) ?? 0
        }
    }

    private struct ObjectResponse: Decodable {
        let id: String

        private enum CodingKeys: String, CodingKey { case id }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        }
    }

    private struct ErrorResponse: Decodable {
        let error: String?
        let code: String?
        let message: String?
        let revision: Int64?

        private enum CodingKeys: String, CodingKey {
            case error, code, message, revision
        }
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
