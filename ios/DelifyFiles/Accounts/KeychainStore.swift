import Foundation
import Security

/// Bearer token storage. Only the JWT lives in Keychain; the vault passphrase never
/// touches Keychain, UserDefaults or any file.
enum KeychainStore {
    static let service = "vn.delify.files.sync"
    static let tokenAccount = "session-token"

    private static func query(account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }

    @discardableResult
    static func saveToken(_ token: String) -> Bool {
        deleteToken()
        guard let data = token.data(using: .utf8) else { return false }
        var item = query(account: tokenAccount)
        item[kSecValueData as String] = data
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }

    static func loadToken() -> String? {
        var item = query(account: tokenAccount)
        item[kSecReturnData as String] = true
        item[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: AnyObject?
        guard SecItemCopyMatching(item as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data,
              let token = String(data: data, encoding: .utf8),
              !token.isEmpty else {
            return nil
        }
        return token
    }

    @discardableResult
    static func deleteToken() -> Bool {
        let status = SecItemDelete(query(account: tokenAccount) as CFDictionary)
        return status == errSecSuccess || status == errSecItemNotFound
    }
}
