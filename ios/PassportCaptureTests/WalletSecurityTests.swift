import XCTest
@testable import PassportCapture

final class WalletSecurityTests: XCTestCase {
    func testOnlyFullyFramedCodesCanStartReview() {
        let view = CGRect(x: 0, y: 0, width: 320, height: 320)
        XCTAssertTrue(RequestScanTarget.contains(CGRect(x: 80, y: 80, width: 160, height: 160), in: view))
        for code in [CGRect.zero, CGRect(x: 0, y: 10, width: 70, height: 70),
                     CGRect(x: 90, y: -50, width: 120, height: 120),
                     CGRect(x: 55, y: 200, width: 120, height: 120)] {
            XCTAssertFalse(RequestScanTarget.contains(code, in: view))
        }
        XCTAssertFalse(RequestScanTarget.contains(view, in: .zero))
    }

    func testCallingNameRequiresAnExplicitChoiceAndPreservesCompoundSurname() throws {
        let name = "EVA MIA VON LIND"
        XCTAssertEqual(CardName(name, preference: nil).greeting, "Hej!")
        XCTAssertEqual(CardName(name, preference: nil).front, "Eva Mia Von Lind")
        let preference = try XCTUnwrap(CardNamePreference(fullName: name, given: 1, familyStart: 2))
        XCTAssertEqual(CardName(name, preference: preference).greeting, "Hej, Mia!")
        XCTAssertEqual(CardName(name, preference: preference).front, "Mia Von Lind")
        XCTAssertNil(CardName("ANNA MIA VON LIND", preference: preference).choice)
        XCTAssertNil(CardNamePreference(fullName: name, given: 2, familyStart: 2))
        XCTAssertNil(CardNamePreference(fullName: name, given: -1, familyStart: 2))
        XCTAssertNil(CardNamePreference(fullName: name, given: 0, familyStart: 4))
        XCTAssertEqual(CardName("ALIX", preference: nil).greeting, "Hej!")
    }

    func testSecurityCodeTranscript() throws {
        let nonce = Data(repeating: 0xb1, count: 32)
        let raw = Data("fixture".utf8)
        var expected = Data("Tjipp-Wallet-Code-v2\0fixture\0".utf8)
        expected.append(nonce)
        expected.append(contentsOf: [0, 0])
        expected.append(contentsOf: "482917".utf8)
        XCTAssertEqual(try DeviceChallenge.codeBytes(raw, nonce: nonce, codes: ["newPin": "482917"]), expected)
        XCTAssertThrowsError(try DeviceChallenge.codeBytes(raw, nonce: Data(), codes: ["newPin": "482917"]))
    }
    func testAutomaticAndManualRegistrationRequireTheExactSignedChoice() throws {
        let id = String(repeating: "a", count: 64)
        let end = 1_806_271_200 // 29 March 2027, 00:00 in Stockholm
        let result: [String: Any] = ["checksPassed": true, "issuanceEnabled": true, "appAttest": true,
            "passiveAuthentication": true, "chipAuthentication": "SERVER_VERIFIED_CA", "poseCheck": "PASSED",
            "credential": ["id": id, "state": "ACTIVE", "expiresAt": end] as [String: Any]]
        func state(_ value: [String: Any], review: EnrollmentReview = .automatic, now: TimeInterval = 1_800_000_000) throws -> CredentialState {
            try CredentialState.registrationResult(value, credentialID: id, documentExpiry: "270328", review: review, now: now)
        }
        XCTAssertEqual(try state(result), .active)
        XCTAssertThrowsError(try state(result, now: Double(end)))
        XCTAssertThrowsError(try state(result, review: .manual))
        for field in ["checksPassed", "issuanceEnabled", "appAttest", "passiveAuthentication", "chipAuthentication", "poseCheck"] {
            var changed = result
            changed[field] = false
            XCTAssertThrowsError(try state(changed))
            changed[field] = 1
            XCTAssertThrowsError(try state(changed))
        }
        for item in [["id": "other", "state": "ACTIVE", "expiresAt": end], ["id": id, "state": "ACTIVE"],
                     ["id": id, "state": "ACTIVE", "expiresAt": end + 86_400],
                     ["id": id, "state": "ACTIVE", "expiresAt": end + 1],
                     ["id": id, "state": "EXPIRED", "expiresAt": end]] as [[String: Any]] {
            var changed = result; changed["credential"] = item
            XCTAssertThrowsError(try state(changed))
        }
        var pending = result
        pending["credential"] = ["id": id, "state": "PENDING_REVIEW"]
        pending["issuanceEnabled"] = false
        pending["manualReview"] = true
        pending["poseCheck"] = "NOT_PERFORMED"
        XCTAssertEqual(try state(pending, review: .manual), .pending)
        XCTAssertThrowsError(try state(pending))
        for field in ["checksPassed", "manualReview", "appAttest", "passiveAuthentication", "chipAuthentication", "poseCheck"] {
            var changed = pending; changed[field] = nil
            XCTAssertThrowsError(try state(changed, review: .manual))
        }
    }

    func testProductionStatusExpiresAtSwedishMidnightAndNeverUpgradesAnOlderRegistration() throws {
        func snapshot(_ state: CredentialState, issued: Bool?, end: TimeInterval? = 1_806_271_200,
                      environment: String = "PRODUCTION") -> WalletSnapshot {
            WalletSnapshot(credentialId: ident, state: state, createdAt: 1, expiresAt: end, requests: [], events: [],
                           environment: environment, legalIdentityIssued: false, tjippIssued: issued)
        }
        let value = snapshot(.active, issued: true)
        try value.validate(for: ident)
        XCTAssertEqual(value.displayState(at: 1_806_271_199.9), .active)
        XCTAssertEqual(value.displayState(at: 1_806_271_200), .expired)
        XCTAssertEqual(DocumentValidity.lastDay(1_806_271_200, format: "yyMMdd"), "270328")
        XCTAssertEqual(DocumentValidity.lastDay(1_825_023_600, format: "yyMMdd"), "271031")
        XCTAssertNil(DocumentValidity.lastDay(1_806_271_201))
        XCTAssertNil(DocumentValidity.lastDay(.infinity))
        try snapshot(.pending, issued: false, end: nil).validate(for: ident)
        try snapshot(.revoked, issued: false, end: nil).validate(for: ident)
        try snapshot(.revoked, issued: true).validate(for: ident)
        try snapshot(.expired, issued: true).validate(for: ident)
        XCTAssertThrowsError(try snapshot(.pending, issued: true).validate(for: ident))
        XCTAssertThrowsError(try snapshot(.active, issued: false).validate(for: ident))
        XCTAssertThrowsError(try snapshot(.active, issued: nil).validate(for: ident))
        XCTAssertThrowsError(try snapshot(.active, issued: true, end: nil).validate(for: ident))
        XCTAssertThrowsError(try snapshot(.active, issued: true, environment: "PRIVATE_PILOT").validate(for: ident))
        let legacy = snapshot(.active, issued: nil, environment: "PRIVATE_PILOT")
        try legacy.validate(for: ident)
        try snapshot(.revoked, issued: nil, environment: "PRIVATE_PILOT").validate(for: ident, action: "revoke")
        XCTAssertThrowsError(try legacy.validate(for: ident, action: "revoke"))
        for action in ["inspect", "approve", "sign", "meeting-open", "set-pin"] {
            XCTAssertThrowsError(try legacy.validate(for: ident, action: action))
        }
        XCTAssertEqual(legacy.displayState(at: 1_800_000_000), .pending)
    }
    @MainActor func testRefreshFailureDoesNotClaimAnActionWasSent() {
        let message = WalletModel.failureMessage(action: "snapshot", error: URLError(.notConnectedToInternet))
        XCTAssertTrue(message.contains("Hämta ID-status under Inställningar"))
        XCTAssertFalse(message.contains("ditt val"))
        XCTAssertTrue(WalletModel.failureMessage(action: "approve", error: URLError(.timedOut)).contains("innan du försöker igen"))
    }
    @MainActor func testCancelledAuthenticationIsNotAnErrorAlert() {
        XCTAssertTrue(WalletModel.wasCancelled(CancellationError()))
        XCTAssertTrue(WalletModel.wasCancelled(WalletError.cancelled))
        XCTAssertFalse(WalletModel.wasCancelled(URLError(.timedOut)))
    }
    let ident = String(repeating: "a", count: 64)
    let requestID = String(repeating: "b", count: 64)
    let now: TimeInterval = 1000
    var config: ServerConfiguration { try! ServerConfiguration(origin: "https://192.168.1.20:8765", pairing: String(repeating: "x", count: 43)) }
    var request: WalletRequest { WalletRequest(id: requestID, relyingParty: "openID lokal testtjänst", purpose: "Logga in", code: "123456", expiresAt: 1100) }
    func envelope(_ changes: [String: Any] = [:]) -> DeviceChallenge {
        var data: [String: Any] = ["version":1,"origin":config.origin,"credentialId":ident,"action":"approve",
            "requestId":requestID,"challengeId":"challenge","expiresAt":1060,
            "relyingParty":request.relyingParty,"purpose":request.purpose,"code":request.code]
        data.merge(changes, uniquingKeysWith: { _, value in value })
        let encoded = try! JSONSerialization.data(withJSONObject: data)
        return DeviceChallenge(id: "challenge", signingInput: encoded.base64EncodedString())
    }
    func testExactDisplayedApprovalCanBeSigned() throws {
        let challenge = envelope()
        XCTAssertEqual(try challenge.validatedBytes(configuration: config, credentialID: ident, action: "approve", request: request, now: now), Data(base64Encoded: challenge.signingInput))
    }
    func testChangedRelyingPartyPurposeAndCodeCannotBeSigned() {
        for field in ["relyingParty", "purpose", "code"] {
            XCTAssertThrowsError(try envelope([field:"attacker"]).validatedBytes(configuration: config, credentialID: ident, action: "approve", request: request, now: now))
        }
    }
    func testWrongOriginCredentialActionSessionAndRequestCannotBeSigned() {
        for field in ["origin", "credentialId", "action", "challengeId", "requestId"] {
            XCTAssertThrowsError(try envelope([field:"other"]).validatedBytes(configuration: config, credentialID: ident, action: "approve", request: request, now: now))
        }
    }
    func testExpiredAndExcessivelyLongChallengeCannotBeSigned() {
        for expiry in [999, 1000, 1091] {
            XCTAssertThrowsError(try envelope(["expiresAt":expiry]).validatedBytes(configuration: config, credentialID: ident, action: "approve", request: request, now: now))
        }
    }
    var signing: WalletRequest { WalletRequest(id: requestID, relyingParty: "openID kontotjänst", purpose: "Skriv under och dela namn", code: "123456", expiresAt: 1100,
        signMessage: "Jag skriver under ”Avtal om provtjänst”, dokument OID-123456.\nKontrollsumma: 0123abcd") }
    func signingEnvelope(_ changes: [String: Any] = [:]) -> DeviceChallenge {
        let base: [String: Any] = ["action": "sign", "relyingParty": signing.relyingParty, "purpose": signing.purpose, "signMessage": signing.signMessage!]
        return envelope(base.merging(changes) { _, value in value })
    }
    func testSignatureNeedsSeparateActionAndExactText() throws {
        XCTAssertNoThrow(try signingEnvelope().validatedBytes(configuration: config, credentialID: ident, action: "sign", request: signing, now: now))
        XCTAssertThrowsError(try signingEnvelope(["signMessage": "Jag skriver under något annat"]).validatedBytes(configuration: config, credentialID: ident, action: "sign", request: signing, now: now))
        XCTAssertThrowsError(try signingEnvelope(["signMessage": NSNull()]).validatedBytes(configuration: config, credentialID: ident, action: "sign", request: signing, now: now))
        // A signature request cannot be approved as a login, and a login cannot be signed.
        XCTAssertThrowsError(try signingEnvelope(["action": "approve"]).validatedBytes(configuration: config, credentialID: ident, action: "approve", request: signing, now: now))
        XCTAssertThrowsError(try envelope(["action": "sign"]).validatedBytes(configuration: config, credentialID: ident, action: "sign", request: request, now: now))
        // An old-style login envelope with smuggled text is rejected.
        XCTAssertThrowsError(try envelope(["signMessage": "dold text"]).validatedBytes(configuration: config, credentialID: ident, action: "approve", request: request, now: now))
        XCTAssertNoThrow(try signingEnvelope(["action": "reject"]).validatedBytes(configuration: config, credentialID: ident, action: "reject", request: signing, now: now))
    }
    func testSignMessageIsBoundedPlainText() {
        XCTAssertTrue(WalletRequest.validSignMessage(signing.signMessage!))
        for text in ["", " padded", String(repeating: "x", count: 401), "a\u{07}b", "a\u{202E}b", "a\u{2066}b", "a\rb"] {
            XCTAssertFalse(WalletRequest.validSignMessage(text), text)
        }
    }
    func testSecurityCodeLevelIsPartOfTheSignedConsent() {
        let high = WalletRequest(id: requestID, relyingParty: request.relyingParty, purpose: request.purpose, code: request.code, expiresAt: 1100, verification: "pin")
        XCTAssertNoThrow(try envelope(["version": 2, "verification": "pin"]).validatedBytes(configuration: config, credentialID: ident, action: "approve", request: high, now: now))
        XCTAssertThrowsError(try envelope().validatedBytes(configuration: config, credentialID: ident, action: "approve", request: high, now: now))
        XCTAssertThrowsError(try envelope(["verification": "pin"]).validatedBytes(configuration: config, credentialID: ident, action: "approve", request: request, now: now))
    }
    @MainActor func testWeakAndMalformedSecurityCodesAreRefusedLocally() {
        for code in ["000000", "123456", "654321", "121212", "123123", "112112", "12345", "abcdef", "４８２９１７"] {
            XCTAssertTrue(SecurityCode.weak(code), code)
        }
        XCTAssertFalse(SecurityCode.weak("482917"))
        XCTAssertTrue(WalletError.securityCode("PIN_INCORRECT", 2).localizedDescription.contains("2 försök kvar"))
        XCTAssertTrue(WalletModel.failureMessage(action: "approve", error: WalletError.securityCode("PIN_LOCKED", 0)).contains("spärrad"))
    }
    func testExpiredDisplayedRequestCannotBeSigned() {
        let expired = WalletRequest(id: requestID, relyingParty: request.relyingParty, purpose: request.purpose, code: request.code, expiresAt: 1000)
        XCTAssertThrowsError(try envelope().validatedBytes(configuration: config, credentialID: ident, action: "approve", request: expired, now: now))
    }
    func testSnapshotCannotSmuggleApproval() {
        XCTAssertThrowsError(try envelope().validatedBytes(configuration: config, credentialID: ident, action: "snapshot", request: nil, now: now))
    }
    func testInspectCanReadRequestButCannotSignApproval() throws {
        let challenge = envelope(["action":"inspect", "relyingParty":NSNull(), "purpose":NSNull(), "code":NSNull()])
        XCTAssertNoThrow(try challenge.validatedBytes(configuration:config,credentialID:ident,action:"inspect",request:nil,inspectID:requestID,now:now))
        XCTAssertThrowsError(try challenge.validatedBytes(configuration:config,credentialID:ident,action:"approve",request:request,now:now))
        XCTAssertThrowsError(try challenge.validatedBytes(configuration:config,credentialID:ident,action:"inspect",request:nil,inspectID:String(repeating:"c",count:64),now:now))
        XCTAssertThrowsError(try envelope().validatedBytes(configuration:config,credentialID:ident,action:"inspect",request:nil,inspectID:requestID,now:now))
    }
    func testIdentityProfilePreservesMrzAndRejectsOversizedOrMalformedPortrait() throws {
        let image = Data([0xff,0xd8,0xff,0xd9]).base64EncodedString()
        let identity = PassportIdentity(displayName:"ALICE SYNTHETIC",birthDateMrz:"900101",portraitJpeg:image)
        XCTAssertNoThrow(try identity.validate())
        XCTAssertEqual(identity.birthDateMrz,"900101")
        for invalid in [PassportIdentity(displayName:"<script>",birthDateMrz:"900101",portraitJpeg:image),
                        PassportIdentity(displayName:"ALICE",birthDateMrz:"19900101",portraitJpeg:image),
                        PassportIdentity(displayName:"ALICE",birthDateMrz:"900101",portraitJpeg:Data(repeating:0,count:24001).base64EncodedString())] {
            XCTAssertThrowsError(try invalid.validate())
        }
        var snapshot = WalletSnapshot(credentialId:ident,state:.revoked,createdAt:1,expiresAt:2000,requests:[],events:[],environment:"PRIVATE_PILOT",legalIdentityIssued:false)
        snapshot.identity = identity
        XCTAssertThrowsError(try snapshot.validate(for:ident))
    }
    func testNationalIDProfileRequiresExplicitTypeAndNoPortraitOrMeeting() throws {
        var payload: [String: Any] = ["displayName": "SVEA SPECIMEN", "birthDateMrz": "820821"]
        func decode() throws -> PassportIdentity {
            try JSONDecoder().decode(PassportIdentity.self, from: JSONSerialization.data(withJSONObject: payload))
        }
        XCTAssertThrowsError(try decode().validate())
        payload["documentType"] = "FOREIGN_CARD"
        XCTAssertThrowsError(try decode().validate())
        payload["documentType"] = "SWEDISH_NATIONAL_ID"
        let card = try decode()
        XCTAssertEqual(card.documentType, .nationalID)
        XCTAssertNil(card.portraitJpeg)
        var snapshot = WalletSnapshot(credentialId: ident, state: .active, createdAt: 1, expiresAt: 2000, requests: [],
                                      events: [], environment: "PRIVATE_PILOT", legalIdentityIssued: false, identity: card)
        try snapshot.validate(for: ident)
        snapshot.hasMeetingPortrait = true
        XCTAssertThrowsError(try snapshot.validate(for: ident))
        payload["portraitJpeg"] = NSNull()
        XCTAssertThrowsError(try decode())
        payload["portraitJpeg"] = Data([0xff, 0xd8, 0xff, 0xd9]).base64EncodedString()
        XCTAssertThrowsError(try decode().validate())
    }
    func testPassportNumberDecodesWithoutChangingLegacyProfiles() throws {
        let image = Data([0xff,0xd8,0xff,0xd9]).base64EncodedString()
        var payload: [String: Any] = ["displayName":"ALICE SYNTHETIC", "birthDateMrz":"570413", "portraitJpeg":image]
        func decode() throws -> PassportIdentity {
            try JSONDecoder().decode(PassportIdentity.self, from: JSONSerialization.data(withJSONObject: payload))
        }
        XCTAssertNil(try decode().passportPersonalNumber)
        payload["passportPersonalNumber"] = NSNull()
        XCTAssertNil(try decode().passportPersonalNumber)
        for number in ["195704133106", "5704133106"] {
            payload["passportPersonalNumber"] = number
            let value = try decode()
            XCTAssertEqual(value.passportPersonalNumber, number)
            XCTAssertNoThrow(try value.validate())
        }
        for number in ["19570413-3106", "570413310", "195704133106\n", "ABCDEFGHIJKL"] {
            payload["passportPersonalNumber"] = number
            XCTAssertThrowsError(try decode().validate())
        }
        payload["passportPersonalNumber"] = 123
        XCTAssertThrowsError(try decode())
    }
    func testMalformedPayloadAndVersionCannotBeSigned() {
        for raw in ["!", Data("{}".utf8).base64EncodedString(), Data(repeating: 0, count: 5000).base64EncodedString()] {
            XCTAssertThrowsError(try DeviceChallenge(id:"challenge",signingInput:raw).validatedBytes(configuration:config,credentialID:ident,action:"approve",request:request,now:now))
        }
        XCTAssertThrowsError(try envelope(["version":2]).validatedBytes(configuration:config,credentialID:ident,action:"approve",request:request,now:now))
    }
    func testAutomaticBetaConnectionAndExistingServerBinding() throws {
        let beta = ServerConfiguration.initial(saved: nil)
        XCTAssertEqual(beta.origin, "https://api.openid.tensetti.io")
        XCTAssertTrue(beta.pairing.isEmpty)
        XCTAssertTrue(beta.isPublicBeta)
        XCTAssertEqual(ServerConfiguration.initial(saved: config), config)
        for origin in ["https://evil.invalid", "http://api.openid.tensetti.io", "https://api.openid.tensetti.io.evil.invalid", "https://10.77.0.1:8765"] {
            XCTAssertThrowsError(try ServerConfiguration(origin: origin, pairing: ""))
        }
    }
    func testHTTPSOriginNormalization() throws {
        XCTAssertEqual(try ServerConfiguration(origin: "https://example.test/", pairing: config.pairing).origin, "https://example.test")
    }
    func testUnsafeServerAddressesAreRejected() {
        for address in ["http://example.test", "https://user:password@example.test", "https://example.test/path", "https://example.test?token=abc", "https://example.test#fragment", "https://example.test:0", "file:///etc/passwd", "https://example.test/%2f"] {
            XCTAssertThrowsError(try ServerConfiguration(origin: address, pairing: config.pairing), address)
        }
    }
    func testInvalidPairingCodesAreRejected() {
        for code in ["", "short", String(repeating:"x", count:129), String(repeating:"x", count:40)+"\n"] {
            XCTAssertThrowsError(try ServerConfiguration(origin:config.origin,pairing:code))
        }
    }
    func testOnlyOpaqueSameAppRequestLinksAreAccepted() {
        XCTAssertEqual(RequestLink.identifier(URL(string:"openid://request/"+requestID)!),requestID)
        for value in ["https://evil.test/"+requestID,"openid://user@request/"+requestID,"openid://request/"+requestID+"?callback=https://evil.test","openid://request/short","openid://request:123/"+requestID,"openid://request/"+requestID+"#fragment"] {
            XCTAssertNil(RequestLink.identifier(URL(string:value)!))
        }
    }
    func testQRAndPasteRequireTheExactServerEncoding() throws {
        let valid = "openid://request/" + requestID
        let url = try XCTUnwrap(RequestLink.url(from: valid))
        XCTAssertEqual(RequestLink.identifier(url), requestID)
        let invalid = [
            "tjipp:meeting:v1:" + requestID, "https://example.invalid/" + requestID,
            valid + "/", valid + "?", valid + "#", valid + "\n", " " + valid, valid.uppercased(),
            "openid://%72equest/" + requestID, "openid://request/%62" + String(requestID.dropFirst()),
            "openid://request//" + requestID, "openid://request/../" + requestID,
            "openid://request/" + String(repeating: "a", count: 10000)
        ]
        for text in invalid {
            XCTAssertNil(RequestLink.url(from: text))
            if let url = URL(string: text) { XCTAssertNil(RequestLink.identifier(url)) }
        }
    }

    func testDuplicateRequestsAndMisleadingDisplayTextAreRejected() throws {
        func check(_ requests: [WalletRequest]) throws {
            try WalletSnapshot(credentialId: ident, state: .active, createdAt: 1, expiresAt: 2000, requests: requests,
                               events: [], environment: "PRIVATE_PILOT", legalIdentityIssued: false)
                .validate(for: ident, now: now)
        }
        try check([request])
        XCTAssertThrowsError(try check([request, request]))
        for text in ["A\u{202e}B", "A\u{200b}B", "A\nB", " ", " Kund"] {
            XCTAssertThrowsError(try check([WalletRequest(id: requestID, relyingParty: text,
                purpose: "Logga in", code: request.code, expiresAt: 1100)]))
            XCTAssertThrowsError(try check([WalletRequest(id: requestID, relyingParty: "Tjänst",
                purpose: text, code: request.code, expiresAt: 1100)]))
        }
    }
    func testSnapshotFromOtherCredentialOrEnvironmentRejected() {
        let empty = WalletSnapshot(credentialId:"other",state:.active,createdAt:1,expiresAt:2000,requests:[],events:[],environment:"PRIVATE_PILOT",legalIdentityIssued:false)
        XCTAssertThrowsError(try empty.validate(for:ident))
        let production = WalletSnapshot(credentialId:ident,state:.active,createdAt:1,expiresAt:2000,requests:[],events:[],environment:"PRODUCTION",legalIdentityIssued:true)
        XCTAssertThrowsError(try production.validate(for:ident))
    }
    func testRevokedSnapshotMustNotOfferApproval() {
        let revoked = WalletSnapshot(credentialId:ident,state:.revoked,createdAt:1,expiresAt:2000,requests:[request],events:[],environment:"PRIVATE_PILOT",legalIdentityIssued:false)
        XCTAssertThrowsError(try revoked.validate(for:ident))
    }
    func testRevocationProofBindsCodeCredentialWalletAndAuthority() throws {
        let wallet = "https://api.folkidentitet.se"
        let site = "https://authority.invalid/revoke"
        let info = ["TjippRevocationAuthorities": [wallet: site, ServerConfiguration.betaOrigin: "https://other.invalid/revoke"]]
        let code = ident + "." + String(repeating: "x", count: 43)
        let proof = RevocationProof(origin: wallet, code: code, authorityURL: site)
        XCTAssertEqual(try RevocationProof.endpoint(for: wallet + ":443", in: info).absoluteString, site)
        XCTAssertThrowsError(try RevocationProof.endpoint(for: wallet + ":8765", in: info))
        XCTAssertEqual(try proof.destination(for: ident, origin: wallet, in: info).absoluteString, site)
        XCTAssertThrowsError(try proof.destination(for: ident, origin: ServerConfiguration.betaOrigin, in: info))
        XCTAssertThrowsError(try proof.destination(for: ident, origin: wallet, in: ["TjippRevocationAuthorities":[wallet: "https://changed.invalid/revoke"]]))
        XCTAssertThrowsError(try proof.destination(for: String(repeating: "b", count: 64), origin: wallet, in: info))
        for bad in [code + "?x=1", code + "\n", String(code.dropLast()), "short"] {
            XCTAssertThrowsError(try RevocationProof.validateCode(bad, for: ident))
        }
        let legacy = RevocationProof(origin: ServerConfiguration.betaOrigin, code: code)
        XCTAssertThrowsError(try legacy.destination(for: ident, origin: ServerConfiguration.betaOrigin, in: info))
        XCTAssertEqual(try legacy.destination(for: ident, origin: ServerConfiguration.betaOrigin, in:
            ["TjippRevocationAuthorities":[ServerConfiguration.betaOrigin: "https://o86p8fy3h6.execute-api.eu-north-1.amazonaws.com/revoke"]]).path, "/revoke")
        XCTAssertThrowsError(try RevocationProof.endpoint(for: wallet, in: [:]))
        XCTAssertThrowsError(try RevocationProof.endpoint(for: wallet, in: ["TjippRevocationAuthorities":[wallet:site + "?secret=x"]]))
    }
    @MainActor func testRevocationMayInterruptStatusButNeverAnUnconfirmedDecision() {
        XCTAssertTrue(WalletModel.canInterruptForRevocation("snapshot"))
        XCTAssertTrue(WalletModel.canInterruptForRevocation("inspect"))
        for action in [nil, "approve", "reject", "revoke", "enroll", "unknown"] as [String?] {
            XCTAssertFalse(WalletModel.canInterruptForRevocation(action))
        }
        XCTAssertFalse(WalletModel().canRevoke)
    }
}
