import CryptoKit
import Foundation

let secret = Data(repeating: 0x42, count: 64)
let header = Data([1, 0, 0, 0, 0, 0, 0, 0, 1])
let nonce = try AES.GCM.Nonce(data: Data([0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1]))
let metadata = Data("player".utf8)
let payload = Data("pause".utf8)
func hex(_ bytes: Data) -> String {
    bytes.map { String(format: "%02x", $0) }.joined()
}
func record(_ direction: String) throws -> String {
    let key = HKDF<SHA384>.deriveKey(inputKeyMaterial: SymmetricKey(data: secret),
        salt: Data(), info: Data("AuraGuard record v1: \(direction)".utf8), outputByteCount: 32)
    let sealed = try AES.GCM.seal(payload, using: key, nonce: nonce, authenticating: header + metadata)
    return hex(header + sealed.ciphertext + sealed.tag)
}
let result = [
    "secret_hex": hex(secret),
    "metadata_hex": hex(metadata),
    "payload_hex": hex(payload),
    "client_to_server_hex": try record("client to server"),
    "server_to_client_hex": try record("server to client")
]
let json = try JSONSerialization.data(withJSONObject: result, options: [.prettyPrinted, .sortedKeys])
print(String(decoding: json, as: UTF8.self))
