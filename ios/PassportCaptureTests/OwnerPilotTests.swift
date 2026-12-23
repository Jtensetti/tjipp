import XCTest
import CryptoKit
@testable import PassportCapture

final class OwnerPilotTests: XCTestCase {
    private let challenge = String(repeating: "a", count: 64)
    private let token = String(repeating: "b", count: 64)
    private let portrait = "/9j/2Q=="
    private let now: TimeInterval = 1_000

    private func credential(_ publicKey: Data = Data([1, 2, 3])) -> LocalCredential {
        let digest = SHA256.hash(data: publicKey).map { String(format: "%02x", $0) }.joined()
        return LocalCredential(id: digest, wrappedKey: Data(), publicKey: publicKey)
    }

    private func projection(_ state: CredentialState = .pending, id: String? = nil, expiry: TimeInterval? = nil,
                            environment: String = "PRIVATE_PILOT", legal: Bool = false) throws -> OwnerPilotRecord {
        let identity = PassportIdentity(displayName: "TEST PERSON", birthDateMrz: "990101",
                                        portraitJpeg: portrait, passportPersonalNumber: "0000000000")
        let snapshot = WalletSnapshot(credentialId: id ?? credential().id, state: state, createdAt: 1,
                                      expiresAt: expiry, requests: [], events: [], environment: environment,
                                      legalIdentityIssued: legal, identity: identity)
        return try OwnerPilotRecord(snapshot: snapshot, credential: credential(), now: now)
    }

    func testOnlyMatchingPrivatePendingRegistrationCanProvideNameAndPhoto() throws {
        for state in [CredentialState.active, .revoked, .expired] { XCTAssertThrowsError(try projection(state)) }
        XCTAssertThrowsError(try projection(id: token))
        XCTAssertThrowsError(try projection(expiry: now))
        XCTAssertThrowsError(try projection(environment: "OTHER"))
        XCTAssertThrowsError(try projection(legal: true))
        let encoded = try JSONEncoder().encode(projection())
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: [String: String]])
        XCTAssertEqual(object, ["enrolled": ["displayName": "TEST PERSON", "portraitJpeg": portrait]])
        XCTAssertNotEqual(OwnerPilotRecord.account(credential()), OwnerPilotRecord.account(credential(Data([4]))))
        for marker in [OwnerPilotRecord.stopping, .revoked] {
            let bytes = try JSONEncoder().encode(marker)
            XCTAssertFalse(String(decoding: bytes, as: UTF8.self).contains("TEST PERSON"))
            XCTAssertFalse(String(decoding: bytes, as: UTF8.self).contains("portraitJpeg"))
        }
    }

    func testDisplayRequiresPositiveLifetimeOfAtMostNinetySeconds() {
        func display(_ expiry: TimeInterval) -> OwnerPilotDisplay {
            OwnerPilotDisplay(displayName: "TEST PERSON", portraitJpeg: portrait, expiresAt: expiry,
                              qrPayload: "https://test.invalid/p/" + token, code: "012345")
        }
        XCTAssertTrue(display(now + 90).isCurrent(at: now))
        XCTAssertTrue(display(now + 0.25).isCurrent(at: now))
        XCTAssertFalse(display((now + 90).nextUp).isCurrent(at: now))
        XCTAssertFalse(display(now).isCurrent(at: now))
        XCTAssertFalse(display(now - 1).isCurrent(at: now))
        XCTAssertFalse(display(.nan).isCurrent(at: now))
        XCTAssertFalse(display(now + 30).isCurrent(at: .nan))
    }

    func testBuild119EnrolledRecordKeepsItsKeychainAccountAndDisplayFields() throws {
        let legacy = Data(#"{"enrolled":{"displayName":"TEST PERSON","portraitJpeg":"/9j/2Q=="}}"#.utf8)
        let record = try JSONDecoder().decode(OwnerPilotRecord.self, from: legacy)
        guard case let .enrolled(name, jpeg) = record else { return XCTFail("Expected an enrolled profile") }
        XCTAssertEqual(name, "TEST PERSON")
        XCTAssertEqual(jpeg, portrait)
        XCTAssertEqual(OwnerPilotRecord.account(credential()), "owner-pilot-v1-" + credential().id)
        XCTAssertEqual(WalletEnvironment.folkidentitet.keychainService, "se.openid.wallet.folkidentitet.v1")
    }

    func testSignatureBindsExactDomainOriginKeyActionAndExpiry() throws {
        let signingKey = P256.Signing.PrivateKey()
        let key = credential(signingKey.publicKey.derRepresentation)
        let request = OwnerPilotAPI.Challenge(challengeId: challenge, expiresAt: 1_060)
        for action in [OwnerPilotAPI.Action.start, .status, .revoke] {
            let bytes = try request.signingInput(credential: key, action: action, now: now)
            let expected = "Tjipp-Owner-Pilot-v1\n\(OwnerPilotEndpoint.origin)\n\(key.id)\n\(action.rawValue)\n\(challenge)\n1060"
            XCTAssertEqual(bytes, Data(expected.utf8))
            let signature = try signingKey.signature(for: bytes)
            XCTAssertTrue(signingKey.publicKey.isValidSignature(signature, for: Data(expected.utf8)))
            XCTAssertFalse(signingKey.publicKey.isValidSignature(signature, for: Data((expected + "\n").utf8)))
        }
        let mismatched = LocalCredential(id: key.id, wrappedKey: Data(), publicKey: Data())
        XCTAssertThrowsError(try request.signingInput(credential: mismatched, action: .status, now: now))
        XCTAssertThrowsError(try request.signingInput(credential: key, action: .status, now: now - 1))
        XCTAssertThrowsError(try request.signingInput(credential: key, action: .status, now: now + 60))
        for invalid in [key.id, String(challenge.dropLast()), challenge.uppercased(), challenge + "\n"] {
            let malformed = OwnerPilotAPI.Challenge(challengeId: invalid, expiresAt: 1_060)
            XCTAssertThrowsError(try malformed.signingInput(credential: key, action: .status, now: now))
        }
    }

    func testOnlyFreshIndependentQRCanBeDisplayedAndRevocationNeverReturnsACard() throws {
        let profile = try projection()
        let key = credential()
        func display(_ response: OwnerPilotAPI.Response, action: OwnerPilotAPI.Action = .status,
                     record: OwnerPilotRecord? = nil) throws -> OwnerPilotDisplay? {
            try response.validatedDisplay(for: action, record: record ?? profile, credentialID: key.id,
                                          challengeID: challenge, now: now)
        }
        let valid = OwnerPilotAPI.Response(state: "ACTIVE", expiresAt: 1_090, qrToken: token, code: "012345")
        let result = try XCTUnwrap(display(valid))
        XCTAssertEqual(result.qrPayload, OwnerPilotEndpoint.origin + "/p/" + token)
        XCTAssertEqual(result.code, "012345")
        XCTAssertThrowsError(try display(valid, action: .revoke))
        let data = try JSONEncoder().encode(profile.inactiveCopy())
        let inactive = try JSONDecoder().decode(OwnerPilotRecord.self, from: data)
        guard case let .inactive(name, jpeg) = inactive else { return XCTFail("Missing retained profile") }
        XCTAssertEqual(name, "TEST PERSON")
        XCTAssertEqual(jpeg, portrait)
        XCTAssertThrowsError(try display(valid, record: inactive))
        XCTAssertThrowsError(try OwnerPilotRecord.revoked.inactiveCopy())
        XCTAssertThrowsError(try OwnerPilotRecord.stopping.inactiveCopy())
        XCTAssertThrowsError(try display(valid, record: .stopping))
        XCTAssertThrowsError(try display(valid, record: .revoked))
        for invalid in [key.id, challenge, token + "/", token.uppercased()] {
            XCTAssertThrowsError(try display(.init(state: "ACTIVE", expiresAt: 1_090, qrToken: invalid, code: "012345")))
        }
        for expiry: Int64? in [nil, 1_000, 1_091] {
            XCTAssertThrowsError(try display(.init(state: "ACTIVE", expiresAt: expiry, qrToken: token, code: "012345")))
        }
        for invalid in ["12345", "012345\n", "abcdef", "１２３４５６"] {
            XCTAssertThrowsError(try display(.init(state: "ACTIVE", expiresAt: 1_090, qrToken: token, code: invalid)))
        }
        XCTAssertThrowsError(try display(.init(state: "PENDING", expiresAt: 1_090, qrToken: token, code: "012345")))
        XCTAssertThrowsError(try display(.init(state: "REVOKED", expiresAt: 1_090, qrToken: token, code: "012345")))
        for action in [OwnerPilotAPI.Action.start, .status, .revoke] {
            XCTAssertNil(try display(.init(state: "REVOKED", expiresAt: nil, qrToken: nil, code: nil), action: action))
        }
    }
}
