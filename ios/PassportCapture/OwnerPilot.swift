import Foundation
import CryptoKit

/// Read old keychain records only to let the holder finish a permanent revocation.
enum OwnerPilotRecord: Codable {
    case enrolled(displayName: String, portraitJpeg: String)
    case inactive(displayName: String, portraitJpeg: String)
    case stopping
    case revoked

    static func account(_ credential: LocalCredential) -> String {
        "owner-pilot-v1-" + credential.id
    }
}

/// This protocol cannot produce a wallet snapshot or authorize a wallet operation.
struct OwnerPilotAPI {
    enum Action: String { case revoke }
    struct Challenge: Decodable {
        let challengeId: String
        let expiresAt: Int64

        func signingInput(credential: LocalCredential, action: Action,
                          now: TimeInterval = Date().timeIntervalSince1970) throws -> Data {
            let hash = SHA256.hash(data: credential.publicKey).map { String(format: "%02x", $0) }.joined()
            guard hash == credential.id, Self.validToken(challengeId), challengeId != hash,
                  Double(expiresAt) > now, Double(expiresAt) <= now + 60 else { throw WalletError.rejected }
            let fields = ["Tjipp-Owner-Pilot-v1", OwnerPilotEndpoint.origin, hash,
                          action.rawValue, challengeId, String(expiresAt)]
            return Data(fields.joined(separator: "\n").utf8)
        }

        static func validToken(_ token: String) -> Bool {
            token.range(of: "^[0-9a-f]{64}\\z", options: .regularExpression) != nil
        }
    }

    struct Response: Decodable {
        let state: String
        let expiresAt: Int64?
        let qrToken: String?
        let code: String?

        func validateRevocation() throws {
            guard state == "REVOKED", expiresAt == nil, qrToken == nil, code == nil else { throw WalletError.rejected }
        }
    }

    private let http = WalletHTTP(requestTimeout: 8)

    func challenge(credentialID: String, action: Action) async throws -> Challenge {
        guard Challenge.validToken(credentialID) else { throw WalletError.rejected }
        return try await post("/pilot/challenge", ["credentialId": credentialID, "action": action.rawValue])
    }

    func execute(credential: LocalCredential, action: Action,
                 challenge: Challenge, signature: Data) async throws -> Response {
        guard Double(challenge.expiresAt) > Date().timeIntervalSince1970 else { throw WalletError.rejected }
        return try await post("/pilot/execute", [
            "credentialId": credential.id, "action": action.rawValue, "challengeId": challenge.challengeId,
            "signature": signature.base64EncodedString(), "publicKey": credential.publicKey.base64EncodedString()
        ])
    }

    private func post<T: Decodable>(_ path: String, _ body: [String: String]) async throws -> T {
        let origin = OwnerPilotEndpoint.origin
        guard let host = URL(string: origin)?.host, !host.isEmpty, origin == "https://" + host,
              let url = URL(string: origin + path) else { throw WalletError.configuration }
        var request = URLRequest(url: url, timeoutInterval: 8)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.httpBody = try JSONEncoder().encode(body)
        let (data, status) = try await http.sendOwnerCard(request)
        guard status == 200 else { throw WalletError.rejected }
        return try JSONDecoder().decode(T.self, from: data)
    }
}
