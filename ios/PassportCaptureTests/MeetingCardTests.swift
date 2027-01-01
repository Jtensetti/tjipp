import CoreImage
import XCTest
@testable import PassportCapture

final class MeetingCardTests: XCTestCase {
    let credential = String(repeating: "a", count: 64)
    let id = String(repeating: "b", count: 64)
    let now: TimeInterval = 1_000

    func request(_ name: String = "Testkontoret", code: String = "012345") -> WalletRequest {
        WalletRequest(id: id, relyingParty: name, purpose: MeetingSession.purpose, code: code, expiresAt: 1090)
    }
    func session(_ request: WalletRequest? = nil) -> MeetingSession {
        MeetingSession(id: id, expiresAt: 1090, request: request)
    }
    func snapshot(_ session: MeetingSession?, state: CredentialState = .active) -> WalletSnapshot {
        WalletSnapshot(credentialId: credential, state: state, createdAt: 1, expiresAt: 82_800, requests: [],
                       events: [], environment: "PRODUCTION", legalIdentityIssued: false, tjippIssued: state != .pending,
                       hasMeetingPortrait: true, meeting: session)
    }

    @MainActor func testQRContainsOnlyAnOpaqueReferenceAndRoundTrips() throws {
        let payload = session().qrPayload
        XCTAssertEqual(payload, "tjipp:meeting:v1:" + id)
        XCTAssertNil(RequestLink.identifier(try XCTUnwrap(URL(string: payload))))
        let pixels = try XCTUnwrap(MeetingQR.render(payload)?.cgImage)
        let detector = try XCTUnwrap(CIDetector(ofType: CIDetectorTypeQRCode, context: nil,
                                                options: [CIDetectorAccuracy: CIDetectorAccuracyHigh]))
        let decoded = detector.features(in: CIImage(cgImage: pixels)).compactMap { ($0 as? CIQRCodeFeature)?.messageString }
        XCTAssertEqual(decoded, [payload])
    }
    @MainActor func testScannerAcceptsServicePixelsButNotAnInPersonCodeForTheSameID() throws {
        let detector = try XCTUnwrap(CIDetector(ofType: CIDetectorTypeQRCode, context: nil,
                                                options: [CIDetectorAccuracy: CIDetectorAccuracyHigh]))
        for payload in ["openid://request/" + id, session().qrPayload] {
            let pixels = try XCTUnwrap(MeetingQR.render(payload)?.cgImage)
            let codes = detector.features(in: CIImage(cgImage: pixels))
                .compactMap { ($0 as? CIQRCodeFeature)?.messageString }
            XCTAssertEqual(codes, [payload])
            let decoded = try XCTUnwrap(codes.first)
            if payload == session().qrPayload {
                XCTAssertNil(RequestLink.url(from: decoded))
            } else {
                let url = try XCTUnwrap(RequestLink.url(from: decoded))
                XCTAssertEqual(RequestLink.identifier(url), id)
            }
        }
    }

    func testOnlyExplicitActiveOpeningCanReturnANewSession() throws {
        let opened = snapshot(session())
        try opened.validate(for: credential, action: "meeting-open", now: now)
        XCTAssertThrowsError(try opened.validate(for: credential, now: now))
        XCTAssertThrowsError(try opened.validate(for: credential, action: "meeting-status", now: now))
        XCTAssertThrowsError(try snapshot(nil).validate(for: credential, action: "meeting-open", now: now))
        XCTAssertThrowsError(try snapshot(session(request())).validate(for: credential, action: "meeting-open", now: now))
        for state in [CredentialState.pending, .expired, .revoked] {
            XCTAssertThrowsError(try snapshot(session(), state: state).validate(for: credential, action: "meeting-open", now: now))
        }
        var missing = opened
        missing.hasMeetingPortrait = false
        XCTAssertThrowsError(try missing.validate(for: credential, action: "meeting-open", now: now))
        for invalid in [credential, id.uppercased(), id + "\n", "short"] {
            let item = MeetingSession(id: invalid, expiresAt: 1090, request: nil)
            XCTAssertThrowsError(try snapshot(item).validate(for: credential, action: "meeting-open", now: now))
        }
        for time in [999.0, 1090.0, 1091.0] {
            XCTAssertThrowsError(try opened.validate(for: credential, action: "meeting-open", now: time))
        }
    }
    func testStatusBindsToOriginalCodeExpiryAndOneRecipient() throws {
        let scanned = snapshot(session(request()))
        try scanned.validate(for: credential, action: "meeting-status", previous: session(), now: now)
        for previous in [MeetingSession(id: credential, expiresAt: 1090, request: nil),
                         MeetingSession(id: id, expiresAt: 1089, request: nil),
                         session(request("Annat kontor")), session(request(code: "123456"))] {
            XCTAssertThrowsError(try scanned.validate(for: credential, action: "meeting-status", previous: previous, now: now))
        }
        let value = request()
        for invalid in [request(""), request("A\u{202e}B"), request("A\nB"), request(code: "１２３４５６"),
                        WalletRequest(id: id, relyingParty: "A", purpose: "Logga in", code: value.code, expiresAt: 1090),
                        WalletRequest(id: id, relyingParty: "A", purpose: value.purpose, code: value.code, expiresAt: 1089),
                        WalletRequest(id: credential, relyingParty: "A", purpose: value.purpose, code: value.code, expiresAt: 1090),
                        WalletRequest(id: id, relyingParty: "A", purpose: value.purpose, code: value.code, expiresAt: 1090, verification: "pin"),
                        WalletRequest(id: id, relyingParty: "A", purpose: value.purpose, code: value.code, expiresAt: 1090, signMessage: "X")] {
            XCTAssertThrowsError(try session(invalid).validate(now: now))
        }
    }

    func testSeparateActionsBindExactlyTheDisplayedRecipientAndCode() throws {
        func sign(_ action: String, request: WalletRequest? = nil, inspectID: String? = nil, changes: [String: Any] = [:]) throws {
            var object: [String: Any] = ["version": 1, "origin": ServerConfiguration.beta.origin,
                "credentialId": credential, "action": action, "challengeId": "challenge", "expiresAt": 1060]
            object["requestId"] = request?.id ?? inspectID
            object["purpose"] = request?.purpose
            object["relyingParty"] = request?.relyingParty
            object["code"] = request?.code
            object.merge(changes) { _, rhs in rhs }
            let bytes = try JSONSerialization.data(withJSONObject: object)
            let challenge = DeviceChallenge(id: "challenge", signingInput: bytes.base64EncodedString())
            _ = try challenge.validatedBytes(configuration: .beta, credentialID: credential, action: action,
                                             request: request, inspectID: inspectID, now: now)
        }
        for action in ["meeting-open", "meeting-delete"] {
            try sign(action)
            XCTAssertThrowsError(try sign(action, inspectID: id))
            XCTAssertThrowsError(try sign(action, request: request()))
        }
        for action in ["meeting-status", "meeting-cancel"] {
            try sign(action, inspectID: id)
            XCTAssertThrowsError(try sign(action, inspectID: id, changes: ["requestId": credential]))
            XCTAssertThrowsError(try sign(action, inspectID: id, changes: ["action": "meeting-share"]))
            XCTAssertThrowsError(try sign(action, request: request()))
        }
        try sign("meeting-share", request: request())
        XCTAssertThrowsError(try sign("meeting-share", inspectID: id))
        XCTAssertThrowsError(try sign("approve", request: request()))
        for field in ["origin", "requestId", "credentialId", "purpose", "relyingParty", "code", "action", "verification", "signMessage"] {
            XCTAssertThrowsError(try sign("meeting-share", request: request(), changes: [field: "changed"]))
        }
    }
    func testDeleteRequiresExplicitConfirmationFromTheServer() throws {
        var result = snapshot(nil)
        XCTAssertThrowsError(try result.validate(for: credential, action: "meeting-share", now: now))
        XCTAssertThrowsError(try result.validate(for: credential, action: "meeting-delete", now: now))
        result.hasMeetingPortrait = nil
        XCTAssertThrowsError(try result.validate(for: credential, action: "meeting-delete", now: now))
        result.hasMeetingPortrait = false
        try result.validate(for: credential, action: "meeting-delete", now: now)
    }

    @MainActor func testSwitchToNationalIDClearsFormAndNeverRequestsPhotoStorage() throws {
        let flow = VerificationFlow()
        flow.documentNumber = "123456789"; flow.birth = "820821"; flow.expiry = "270101"
        flow.meetingPortrait = true
        flow.documentType = .nationalID
        XCTAssertFalse(flow.meetingPortrait)
        XCTAssertEqual([flow.documentNumber, flow.birth, flow.expiry], ["", "", ""])
        let payload = try VerificationFlow.chipPayload(["id": id, "meetingPortrait": true], meetingPortrait: true, documentType: .nationalID)
        let fields = try XCTUnwrap(JSONSerialization.jsonObject(with: payload) as? [String: Any])
        XCTAssertEqual(Set(fields.keys), ["id"])
        flow.documentNumber = "123456"
        XCTAssertEqual(flow.inputIssue, .number)
        flow.documentType = .passport
        XCTAssertEqual(flow.documentNumber, "")
        XCTAssertFalse(flow.meetingPortrait)
    }

    @MainActor func testOriginalIsOptionalAndChoiceDoesNotSurviveANewAttempt() throws {
        let flow = VerificationFlow()
        let legacy = try JSONDecoder().decode(EnrollmentNotice.self, from: Data(#"{"digest":"test","noticeJSON":"test"}"#.utf8))
        XCTAssertNil(legacy.meetingPortraitAvailable)
        let enabled = try JSONDecoder().decode(EnrollmentNotice.self, from: Data(#"{"digest":"test","noticeJSON":"test","meetingPortraitAvailable":true}"#.utf8))
        XCTAssertEqual(enabled.meetingPortraitAvailable, true)
        let key = LocalCredential(id: credential, wrappedKey: Data(), publicKey: Data())
        let document = ["id": id, "nonce": "synthetic"]
        XCTAssertFalse(flow.meetingPortrait)
        let base = try VerificationFlow.chipPayload(document, meetingPortrait: false)
        XCTAssertEqual(base, try JSONSerialization.data(withJSONObject: document, options: [.sortedKeys]))
        let optedIn = try VerificationFlow.chipPayload(document, meetingPortrait: true)
        let fields = try XCTUnwrap(JSONSerialization.jsonObject(with: optedIn) as? [String: Any])
        XCTAssertEqual(fields["meetingPortrait"] as? Bool, true)
        flow.meetingPortrait = true
        flow.retry()
        XCTAssertFalse(flow.meetingPortrait)
        flow.meetingPortrait = true
        flow.prepare(configuration: .beta, credential: key)
        XCTAssertFalse(flow.meetingPortrait)
        flow.meetingPortrait = true
        flow.cancel()
        XCTAssertFalse(flow.meetingPortrait)
    }

    #if DEBUG && targetEnvironment(simulator)
    @MainActor func testOnlyUnlockedActiveCardCanTurnAndLeavingClearsIt() {
        let model = WalletModel()
        let key = LocalCredential(id: credential, wrappedKey: Data(), publicKey: Data())
        for state in [CredentialState.pending, .expired, .revoked] {
            model.configureRecoveryPreview(credential: key, state: state)
            model.openMeeting()
            XCTAssertFalse(model.presentingMeeting)
        }
        model.configureRecoveryPreview(credential: key, state: .active)
        model.openMeeting()
        XCTAssertTrue(model.presentingMeeting)
        XCTAssertFalse(model.busy, "An older profile cannot issue a code")
        model.selectedTab = 1
        XCTAssertFalse(model.presentingMeeting)
        model.selectedTab = 0
        model.openMeeting()
        model.lock()
        XCTAssertFalse(model.presentingMeeting)
        XCTAssertFalse(model.canPresentMeeting)
        XCTAssertNil(model.snapshot?.meeting)
    }
    #endif
}
