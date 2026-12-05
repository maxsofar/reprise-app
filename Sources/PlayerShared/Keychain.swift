import Foundation
import Security

/// Minimal Keychain wrapper so the TorrServer password never lands in UserDefaults.
public enum Keychain {
    public static let torrServer = "Player.TorrServer"
    public static let syncServer = "Player.Sync"
    public static let syncFolder = "Player.SyncFolder"
    public static let googleDrive = "Player.GoogleDrive"

    public static func password(account: String, service: String = torrServer) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    public static func setPassword(_ password: String, account: String, service: String = torrServer) {
        let base: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(base as CFDictionary)
        guard !password.isEmpty else { return }
        var add = base
        add[kSecValueData as String] = Data(password.utf8)
        SecItemAdd(add as CFDictionary, nil)
    }
}
