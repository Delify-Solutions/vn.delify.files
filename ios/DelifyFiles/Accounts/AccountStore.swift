import Foundation
import Observation

/// Account, OAuth and vault session state for the Account tab.
///
/// The bearer token is stored in Keychain. The vault passphrase is only held by
/// `VaultSyncModel` in memory and is cleared on logout or process exit.
@MainActor
@Observable
final class AccountStore {
    static let defaultServerURL = SyncApiClient.defaultBaseURL
    static let serverDefaultsKey = "vn.delify.files.sync.serverURL"

    var serverURL: String {
        didSet {
            defaults.set(serverURL, forKey: Self.serverDefaultsKey)
            if !isLoggedIn {
                client = nil
            }
        }
    }

    let vault = VaultSyncModel()

    private(set) var token: String?
    private(set) var user: SyncUser?
    private(set) var providers: [SyncProvider] = []
    private(set) var isAuthenticating = false
    private(set) var isRestoring = false
    private(set) var isLoadingProviders = false
    private(set) var errorMessage: String?
    private(set) var infoMessage: String?

    private var client: SyncApiClient?
    private let oauth = OAuthSignIn()
    private let defaults: UserDefaults

    var isLoggedIn: Bool { token != nil }
    var accountLabel: String { user?.email ?? user?.displayName ?? "Tài khoản Delify" }
    var normalizedServerURL: String {
        var value = serverURL.trimmingCharacters(in: .whitespacesAndNewlines)
        while value.hasSuffix("/") { value.removeLast() }
        if !value.contains("://") { value = "http://" + value }
        return value.isEmpty ? Self.defaultServerURL : value
    }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        var initialServer = defaults.string(forKey: Self.serverDefaultsKey)
            ?? Self.defaultServerURL
        #if DEBUG
        if let override = Self.launchValue(
            "-delify-account-server",
            in: ProcessInfo.processInfo.arguments
        ), !override.isEmpty {
            initialServer = override
        }
        #endif
        self.serverURL = initialServer
        let restoreToken = KeychainStore.loadToken()
        self.token = restoreToken
        if let restoreToken {
            self.isRestoring = true
            let restored = SyncApiClient(baseURL: normalizedServerURL)
            self.client = restored
            Task {
                await restored.setToken(restoreToken)
                await self.restoreSession()
            }
        } else {
            Task { await self.loadProviders(silent: true) }
        }
    }

    func clearMessages() {
        errorMessage = nil
        infoMessage = nil
    }

    func signIn(email: String, password: String, register: Bool) async {
        let email = email.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !email.isEmpty, password.count >= 8 else {
            errorMessage = "Nhập email và mật khẩu tài khoản (tối thiểu 8 ký tự)"
            return
        }
        isAuthenticating = true
        errorMessage = nil
        infoMessage = nil
        defer { isAuthenticating = false }

        let api = SyncApiClient(baseURL: normalizedServerURL)
        do {
            let result = register
                ? try await api.register(
                    email: email,
                    password: password,
                    deviceName: "iPhone · DeFiles"
                )
                : try await api.login(
                    email: email,
                    password: password,
                    deviceName: "iPhone · DeFiles"
                )
            try await completeAuth(result, client: api)
        } catch {
            errorMessage = Formatters.humanError(error)
        }
    }

    func signIn(provider: SyncProvider) async {
        guard !isAuthenticating else { return }
        let api = client ?? SyncApiClient(baseURL: normalizedServerURL)
        isAuthenticating = true
        errorMessage = nil
        infoMessage = nil
        defer { isAuthenticating = false }

        do {
            let authorization: OAuthAuthorization
            if OAuthSignIn.requiresRelay(provider.id) {
                let start = try await api.startRelayOAuth(
                    provider: provider.id,
                    appRedirect: OAuthSignIn.redirectUri,
                    deviceName: "iPhone · DeFiles",
                    scope: provider.scopes.joined(separator: " ")
                )
                authorization = try await oauth.authorizeViaRelay(provider: provider, start: start)
            } else {
                authorization = try await oauth.authorize(provider: provider)
            }
            let result = authorization.viaRelay
                ? try await api.redeemRelay(code: authorization.code)
                : try await api.oauth(
                    provider: provider.id,
                    code: authorization.code,
                    codeVerifier: authorization.codeVerifier,
                    redirectUri: authorization.redirectUri,
                    deviceName: "iPhone · DeFiles"
                )
            try await completeAuth(result, client: api)
        } catch let error as OAuthError {
            if error == .cancelled {
                infoMessage = error.errorDescription
            } else {
                errorMessage = error.errorDescription
            }
        } catch {
            errorMessage = Formatters.humanError(error)
        }
    }

    func loadProviders(silent: Bool = false) async {
        guard !isLoadingProviders else { return }
        isLoadingProviders = true
        defer { isLoadingProviders = false }
        do {
            let api = client ?? SyncApiClient(baseURL: normalizedServerURL)
            providers = try await api.providers()
        } catch {
            providers = []
            if !silent, isLoggedIn {
                errorMessage = "Không tải được nhà cung cấp đăng nhập: \(Formatters.humanError(error))"
            }
        }
    }

    func refreshSession() async {
        guard let client, let token else { return }
        isAuthenticating = true
        defer { isAuthenticating = false }
        do {
            await client.setToken(token)
            let me = try await client.me()
            user = me
            attachVault(client: client, user: me)
            await loadProviders(silent: true)
            await vault.refreshState()
            errorMessage = nil
        } catch let error as SyncHttpError where error.status == 401 {
            logout(message: "Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại")
        } catch {
            errorMessage = Formatters.humanError(error)
        }
    }

    func logout(message: String? = nil) {
        KeychainStore.deleteToken()
        token = nil
        user = nil
        client = nil
        vault.resetForLogout()
        errorMessage = nil
        infoMessage = message ?? "Đã đăng xuất và xoá cụm mật khẩu vault khỏi bộ nhớ"
    }

    // MARK: - Private

    private func restoreSession() async {
        guard let client, let token else { return }
        isRestoring = true
        defer { isRestoring = false }
        do {
            await client.setToken(token)
            let me = try await client.me()
            user = me
            attachVault(client: client, user: me)
            await loadProviders(silent: true)
            await vault.refreshState()
        } catch let error as SyncHttpError where error.status == 401 {
            logout(message: "Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại")
        } catch {
            // Offline launch: keep the token, show the account shell and let retry work.
            let namespace = "\(normalizedServerURL)|token:\(SigV4.sha256Hex(token).prefix(16))"
            vault.attach(client: client, namespace: namespace)
            errorMessage = Formatters.humanError(error)
        }
    }

    private func completeAuth(_ result: AuthResult, client: SyncApiClient) async throws {
        guard !result.token.isEmpty else {
            throw SyncHttpError(
                status: 0,
                code: "missing_token",
                message: "Máy chủ không trả về token",
                revision: nil
            )
        }
        token = result.token
        user = result.user
        self.client = client
        _ = KeychainStore.saveToken(result.token)
        defaults.set(serverURL, forKey: Self.serverDefaultsKey)
        await client.setToken(result.token)
        attachVault(client: client, user: result.user)
        await loadProviders(silent: true)
        await vault.refreshState()
        infoMessage = result.user.email.isEmpty
            ? "Đăng nhập thành công"
            : "Đăng nhập thành công: \(result.user.email)"
    }

    private func attachVault(client: SyncApiClient, user: SyncUser) {
        let identity = user.id.isEmpty ? user.email : user.id
        vault.attach(
            client: client,
            namespace: "\(normalizedServerURL)|\(identity)"
        )
    }

    #if DEBUG
    /// QA-only launch automation used by the simulator end-to-end proof. It never runs
    /// unless `-delify-qa-auto` is passed in a Debug build.
    func runQALaunchFlowIfRequested() async {
        let arguments = ProcessInfo.processInfo.arguments
        guard arguments.contains("-delify-qa-auto") else { return }

        var waits = 0
        while isRestoring && waits < 100 {
            try? await Task.sleep(nanoseconds: 100_000_000)
            waits += 1
        }

        let email = Self.launchValue("-delify-qa-email", in: arguments)
            ?? "ios-qa@example.com"
        let password = Self.launchValue("-delify-qa-password", in: arguments)
            ?? "ios-qa-password"
        let vaultPassphrase = Self.launchValue("-delify-qa-vault", in: arguments)
            ?? "vault-pass-123"

        if !isLoggedIn {
            await signIn(email: email, password: password, register: true)
            if !isLoggedIn {
                await signIn(email: email, password: password, register: false)
            }
        }
        guard isLoggedIn else { return }

        await loadProviders(silent: true)
        await vault.refreshState()
        if vault.isUnlocked {
            await vault.sync()
        } else if vault.needsSetup {
            await vault.setup(passphrase: vaultPassphrase, confirmation: vaultPassphrase)
        } else if await vault.unlock(passphrase: vaultPassphrase) {
            await vault.sync()
        }
    }

    private static func launchValue(_ name: String, in arguments: [String]) -> String? {
        guard let index = arguments.firstIndex(of: name), index + 1 < arguments.count else {
            return nil
        }
        return arguments[index + 1]
    }
    #endif
}
