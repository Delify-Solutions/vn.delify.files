import Foundation
import Observation

/// In-memory vault state and sync controller. The passphrase is held only for the
/// lifetime of this object; it is never written to disk or Keychain.
@MainActor
@Observable
final class VaultSyncModel {
    private(set) var state: SyncState?
    private(set) var isUnlocked = false
    private(set) var needsSetup = false
    private(set) var isLoadingState = false
    private(set) var isSyncing = false
    private(set) var lastError: String?
    private(set) var statusMessage: String?
    private(set) var progress: SyncProgressUpdate?
    private(set) var lastSync: Date?
    private(set) var lastResult: VaultSyncResult?

    private var passphrase: String?
    private var client: SyncApiClient?
    private var namespace = "default"

    var isConfigured: Bool {
        guard let state else { return false }
        return state.vaultSalt != nil || state.revision > 0
    }

    var canSync: Bool { isUnlocked && client != nil && !isSyncing }

    func attach(client: SyncApiClient?, namespace: String) {
        if self.namespace != namespace {
            passphrase = nil
            isUnlocked = false
            lastResult = nil
            lastSync = nil
        }
        self.client = client
        self.namespace = namespace
    }

    func refreshState() async {
        guard let client else {
            state = nil
            needsSetup = false
            return
        }
        isLoadingState = true
        defer { isLoadingState = false }
        do {
            let value = try await client.state()
            state = value
            needsSetup = value.revision == 0 && value.vaultSalt == nil
            lastError = nil
        } catch {
            lastError = Formatters.humanError(error)
        }
    }

    /// Creates the vault passphrase on a fresh account. Immediately performs a sync so
    /// the server stores a vault salt and the first encrypted manifest.
    @discardableResult
    func setup(passphrase newPassphrase: String, confirmation: String) async -> Bool {
        guard let client else {
            lastError = "Bạn cần đăng nhập trước khi thiết lập vault"
            return false
        }
        guard newPassphrase.count >= 8 else {
            lastError = "Cụm mật khẩu phải có ít nhất 8 ký tự"
            return false
        }
        guard newPassphrase == confirmation else {
            lastError = "Hai cụm mật khẩu không khớp"
            return false
        }
        await refreshState()
        guard let state else { return false }
        guard state.revision == 0 && state.vaultSalt == nil else {
            lastError = "Tài khoản này đã có vault. Hãy mở khoá bằng cụm mật khẩu hiện có."
            return false
        }
        self.client = client
        passphrase = newPassphrase
        isUnlocked = true
        needsSetup = false
        statusMessage = "Đã tạo vault. Đang đồng bộ lần đầu…"
        await sync()
        return isUnlocked
    }

    /// Verifies the passphrase against the encrypted remote manifest before unlocking.
    @discardableResult
    func unlock(passphrase candidate: String) async -> Bool {
        guard let client else {
            lastError = "Bạn cần đăng nhập trước khi mở khoá vault"
            return false
        }
        guard candidate.count >= 8 else {
            lastError = "Cụm mật khẩu phải có ít nhất 8 ký tự"
            return false
        }
        isLoadingState = true
        lastError = nil
        defer { isLoadingState = false }
        do {
            let current = try await client.state()
            state = current
            needsSetup = current.revision == 0 && current.vaultSalt == nil
            guard let rawSalt = current.vaultSalt, !rawSalt.isEmpty else {
                lastError = current.revision == 0
                    ? "Vault chưa được thiết lập trên tài khoản này"
                    : "Máy chủ không trả về vault salt"
                return false
            }
            guard let salt = Self.decodeSalt(rawSalt) else {
                lastError = "Vault salt không hợp lệ"
                return false
            }
            let key = try VaultCrypto.deriveKey(passphrase: candidate, salt: salt)
            let remote = try await client.getManifest()
            if !remote.isEmpty {
                _ = try VaultCrypto.decryptManifest(remote, key: key)
            }
            passphrase = candidate
            isUnlocked = true
            statusMessage = "Vault đã mở khoá"
            return true
        } catch {
            lastError = Formatters.humanError(error)
            return false
        }
    }

    func lock() {
        passphrase = nil
        isUnlocked = false
        progress = nil
        statusMessage = "Vault đã khoá"
    }

    func resetForLogout() {
        passphrase = nil
        isUnlocked = false
        needsSetup = false
        state = nil
        lastSync = nil
        lastResult = nil
        progress = nil
        statusMessage = nil
        lastError = nil
        client = nil
        try? FileManager.default.removeItem(at: stateDirectory)
    }

    func sync() async {
        guard let client else {
            lastError = "Chưa đăng nhập"
            return
        }
        guard let passphrase else {
            lastError = "Vault đang khoá"
            isUnlocked = false
            return
        }
        guard !isSyncing else { return }

        isSyncing = true
        lastError = nil
        progress = SyncProgressUpdate(message: "Bắt đầu đồng bộ…", completed: 0, total: 1)
        statusMessage = nil
        let engine = VaultSyncEngine(
            api: client,
            documents: LocalPaths.documents,
            stateDirectory: stateDirectory
        )
        let update: @Sendable (SyncProgressUpdate) -> Void = { [weak self] value in
            Task { @MainActor in
                self?.progress = value
            }
        }

        do {
            let result = try await Task.detached(priority: .userInitiated) {
                try await engine.sync(passphrase: passphrase, progress: update)
            }.value
            lastResult = result
            lastSync = Date()
            statusMessage = Self.summary(for: result)
            if let refreshed = try? await client.state() {
                state = refreshed
                needsSetup = false
            }
        } catch {
            lastError = Formatters.humanError(error)
            if (error as? VaultCryptoError) == .wrongPassphrase {
                self.passphrase = nil
                isUnlocked = false
                statusMessage = "Cụm mật khẩu không đúng — vault đã khoá lại"
            }
        }
        isSyncing = false
        progress = SyncProgressUpdate(message: statusMessage ?? lastError ?? "Kết thúc", completed: 1, total: 1)
    }

    private var stateDirectory: URL {
        let digest = SigV4.sha256Hex(namespace)
        return LocalPaths.applicationSupport
            .appendingPathComponent("DelifySync", isDirectory: true)
            .appendingPathComponent(String(digest.prefix(16)), isDirectory: true)
    }

    private static func decodeSalt(_ value: String) -> Data? {
        if let data = Data(base64Encoded: value) { return data }
        var normalized = value
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        while normalized.count % 4 != 0 { normalized += "=" }
        return Data(base64Encoded: normalized)
    }

    private static func summary(for result: VaultSyncResult) -> String {
        var parts: [String] = []
        if result.uploadedObjects > 0 { parts.append("đã tải lên \(result.uploadedObjects) object") }
        if result.downloadedFiles > 0 { parts.append("đã tải về \(result.downloadedFiles) tệp") }
        if !result.changed && result.uploadedObjects == 0 && result.downloadedFiles == 0 {
            parts.append("không có thay đổi")
        }
        parts.append("revision \(result.revision)")
        return "Đồng bộ xong: " + parts.joined(separator: ", ")
    }
}
