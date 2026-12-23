import Foundation
import CryptoKit

/// Only the two display fields persist, under an account scoped to the device key.
/// The online session and its QR token must never be recoverable from the keychain.
enum OwnerPilotRecord: Codable {
    case enrolled(displayName: String, portraitJpeg: String)
    // A regular ID replaces the private front. Reading status is not a
    // request to destroy the profile or to start a permanent revocation.
    case inactive(displayName: String, portraitJpeg: String)
    case stopping
    case revoked

    func inactiveCopy() throws -> Self {
        guard case let .enrolled(name, jpeg) = self else { throw WalletError.rejected }
        return .inactive(displayName: name, portraitJpeg: jpeg)
    }

    static func account(_ credential: LocalCredential) -> String {
        "owner-pilot-v1-" + credential.id
    }

    init(snapshot: WalletSnapshot, credential: LocalCredential, now: TimeInterval) throws {
        try snapshot.validate(for: credential.id, now: now)
        guard snapshot.state == .pending, snapshot.expiresAt.map({ $0 > now }) ?? true,
              let identity = snapshot.identity, identity.documentType != .nationalID,
              let portrait = identity.portraitJpeg, !identity.displayName.trimmingCharacters(in: .whitespaces).isEmpty
        else { throw WalletError.rejected }
        self = .enrolled(displayName: identity.displayName, portraitJpeg: portrait)
    }
}

struct OwnerPilotDisplay {
    let displayName: String
    let portraitJpeg: String
    let expiresAt: TimeInterval
    let qrPayload: String
    let code: String

    func isCurrent(at now: TimeInterval) -> Bool {
        expiresAt > now && expiresAt <= now + 90
    }
}

/// This protocol cannot produce a wallet snapshot or authorize a wallet operation.
struct OwnerPilotAPI {
    enum Action: String { case start, status, revoke }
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

        func validatedDisplay(for action: Action, record: OwnerPilotRecord, credentialID: String,
                              challengeID: String, now: TimeInterval = Date().timeIntervalSince1970) throws -> OwnerPilotDisplay? {
            if state == "REVOKED", expiresAt == nil, qrToken == nil, code == nil { return nil }
            guard action != .revoke, state == "ACTIVE", case let .enrolled(name, jpeg) = record,
                  let expiresAt, Double(expiresAt) > now, Double(expiresAt) <= now + 90,
                  let qrToken, Challenge.validToken(qrToken), qrToken != credentialID, qrToken != challengeID,
                  let code, SecurityCode.valid(code) else { throw WalletError.rejected }
            return OwnerPilotDisplay(displayName: name, portraitJpeg: jpeg, expiresAt: Double(expiresAt),
                                     qrPayload: OwnerPilotEndpoint.origin + "/p/" + qrToken, code: code)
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
