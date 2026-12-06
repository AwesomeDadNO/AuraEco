import Foundation
import Security

enum GuardKeyError: Error {
    case invalidRequest
    case unavailable
}

func privateKey(scope: String, pin: String, create: Bool) throws -> SecKey {
    let tag = Data("no.aura.\(scope).desktop.auraguard.v1.\(pin)".utf8)
    let lookup: [CFString: Any] = [
        kSecClass: kSecClassKey,
        kSecAttrApplicationTag: tag,
        kSecAttrKeyType: kSecAttrKeyTypeECSECPrimeRandom,
        kSecAttrKeyClass: kSecAttrKeyClassPrivate,
        kSecReturnRef: true,
    ]
    var existing: CFTypeRef?
    let status = SecItemCopyMatching(lookup as CFDictionary, &existing)
    if status == errSecSuccess, let existing, CFGetTypeID(existing) == SecKeyGetTypeID() {
        return (existing as! SecKey)
    }
    guard create && status == errSecItemNotFound else { throw GuardKeyError.unavailable }
    var error: Unmanaged<CFError>?
    guard let access = SecAccessControlCreateWithFlags(
        nil, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly, .privateKeyUsage, &error
    ) else { throw GuardKeyError.unavailable }
    let attributes: [CFString: Any] = [
        kSecAttrKeyType: kSecAttrKeyTypeECSECPrimeRandom,
        kSecAttrKeySizeInBits: 256,
        kSecAttrTokenID: kSecAttrTokenIDSecureEnclave,
        kSecPrivateKeyAttrs: [
            kSecAttrIsPermanent: true,
            kSecAttrApplicationTag: tag,
            kSecAttrAccessControl: access,
        ] as [CFString: Any],
    ]
    guard let key = SecKeyCreateRandomKey(attributes as CFDictionary, &error) else {
        throw GuardKeyError.unavailable
    }
    return key
}

func run() throws {
    let arguments = CommandLine.arguments
    guard arguments.count == 4, ["box", "amp"].contains(arguments[3]), arguments[2].utf8.count == 64,
          arguments[2].utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else {
        throw GuardKeyError.invalidRequest
    }
    switch arguments[1] {
    case "public":
        let key = try privateKey(scope: arguments[3], pin: arguments[2], create: true)
        var error: Unmanaged<CFError>?
        guard let publicKey = SecKeyCopyPublicKey(key),
              let point = SecKeyCopyExternalRepresentation(publicKey, &error) as Data?,
              point.count == 65, point.first == 4 else { throw GuardKeyError.unavailable }
        // DER SubjectPublicKeyInfo for an ANSI X9.63 P-256 point.
        let prefix: [UInt8] = [
            0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
            0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
        ]
        try FileHandle.standardOutput.write(contentsOf: Data(prefix) + point)
    case "sign":
        guard let digest = try FileHandle.standardInput.read(upToCount: 33), digest.count == 32 else {
            throw GuardKeyError.invalidRequest
        }
        let key = try privateKey(scope: arguments[3], pin: arguments[2], create: false)
        var error: Unmanaged<CFError>?
        guard let signature = SecKeyCreateSignature(key, .ecdsaSignatureDigestX962SHA256, digest as CFData, &error) as Data? else {
            throw GuardKeyError.unavailable
        }
        try FileHandle.standardOutput.write(contentsOf: signature)
    default:
        throw GuardKeyError.invalidRequest
    }
}

do {
    try run()
} catch {
    exit(1)
}
