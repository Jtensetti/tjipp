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

    func testRevocationMarkersCannotRestoreAPreviousCard() throws {
        XCTAssertNotEqual(OwnerPilotRecord.account(credential()), OwnerPilotRecord.account(credential(Data([4]))))
        for marker in [OwnerPilotRecord.stopping, .revoked] {
            let bytes = try JSONEncoder().encode(marker)
            XCTAssertFalse(String(decoding: bytes, as: UTF8.self).contains("displayName"))
            XCTAssertFalse(String(decoding: bytes, as: UTF8.self).contains("portraitJpeg"))
        }
        XCTAssertNil(OwnerPilotAPI.Action(rawValue: "start"))
        XCTAssertNil(OwnerPilotAPI.Action(rawValue: "status"))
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
        for action in [OwnerPilotAPI.Action.revoke] {
            let bytes = try request.signingInput(credential: key, action: action, now: now)
            let expected = "Tjipp-Owner-Pilot-v1\n\(OwnerPilotEndpoint.origin)\n\(key.id)\n\(action.rawValue)\n\(challenge)\n1060"
            XCTAssertEqual(bytes, Data(expected.utf8))
            let signature = try signingKey.signature(for: bytes)
            XCTAssertTrue(signingKey.publicKey.isValidSignature(signature, for: Data(expected.utf8)))
            XCTAssertFalse(signingKey.publicKey.isValidSignature(signature, for: Data((expected + "\n").utf8)))
        }
        let mismatched = LocalCredential(id: key.id, wrappedKey: Data(), publicKey: Data())
        XCTAssertThrowsError(try request.signingInput(credential: mismatched, action: .revoke, now: now))
        XCTAssertThrowsError(try request.signingInput(credential: key, action: .revoke, now: now - 1))
        XCTAssertThrowsError(try request.signingInput(credential: key, action: .revoke, now: now + 60))
        for invalid in [key.id, String(challenge.dropLast()), challenge.uppercased(), challenge + "\n"] {
            let malformed = OwnerPilotAPI.Challenge(challengeId: invalid, expiresAt: 1_060)
            XCTAssertThrowsError(try malformed.signingInput(credential: key, action: .revoke, now: now))
        }
    }

    func testOnlyExplicitRevocationWithoutAQRIsAccepted() throws {
        let revoked = OwnerPilotAPI.Response(state: "REVOKED", expiresAt: nil, qrToken: nil, code: nil)
        try revoked.validateRevocation()
        for state in ["ACTIVE", "PENDING_REVIEW", "OTHER"] {
            XCTAssertThrowsError(try OwnerPilotAPI.Response(state: state, expiresAt: nil, qrToken: nil, code: nil).validateRevocation())
        }
        XCTAssertThrowsError(try OwnerPilotAPI.Response(state: "REVOKED", expiresAt: 1090, qrToken: token, code: "012345").validateRevocation())
    }
}
