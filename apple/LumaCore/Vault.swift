import Foundation
import Security

enum Vault {
    private static func key(_ account: String) -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: "dev.luma.apple.sources", kSecAttrAccount: account]
    }

    static func read(_ account: String) throws -> Data? {
        var query = key(account)
        query[kSecReturnData] = true
        var value: CFTypeRef?
        let code = SecItemCopyMatching(query as CFDictionary, &value)
        if code == errSecItemNotFound { return nil }
        guard code == errSecSuccess, let data = value as? Data else { throw VaultError(code: code) }
        return data
    }

    static func write(_ data: Data, _ account: String) throws {
        let query = key(account)
        var code = SecItemUpdate(query as CFDictionary, [kSecValueData: data] as CFDictionary)
        if code == errSecItemNotFound {
            var item = query
            item[kSecValueData] = data
            item[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            code = SecItemAdd(item as CFDictionary, nil)
        }
        guard code == errSecSuccess else { throw VaultError(code: code) }
    }
}

private struct VaultError: LocalizedError {
    let code: OSStatus
    var errorDescription: String? { "无法访问系统钥匙串（\(code)）。" }
}
