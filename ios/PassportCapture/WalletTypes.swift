import Foundation
import CryptoKit

enum WalletError: LocalizedError {
    case configuration, rejected, unavailable, overloaded, cancelled, keyUnavailable, attemptLimit, registrationPaused
    case cameraImageRejected(Int)
    /// Server decision about the security code: PIN_REQUIRED, PIN_INCORRECT, PIN_LOCKED or PIN_WEAK.
    case securityCode(String, Int?)
    var errorDescription: String? {
        switch self {
        case .securityCode(let code, let remaining):
            switch code {
            case "PIN_INCORRECT":
                let left = remaining ?? 0
                return "Fel säkerhetskod. Du har \(left) försök kvar innan koden spärras."
            case "PIN_LOCKED": return "Säkerhetskoden är spärrad efter för många fel. Registrera ditt ID på nytt med pass eller nationellt id-kort för att välja ny kod. Du kan fortfarande logga in hos tjänster som inte kräver säkerhetskoden."
            case "PIN_WEAK": return "Koden är för lätt att gissa. Undvik samma siffra, följder som 123456, upprepningar och ditt födelsedatum."
            default: return "Tjänsten kräver en säkerhetskod. Välj en säkerhetskod under Inställningar och försök igen."
            }
        case .attemptLimit: return "Försöksgränsen för ansiktskontroll är nådd för den här id-handlingen. Du kan försöka igen när den rullande 24-timmarsgränsen har passerat."
        case .registrationPaused: return "Ny registrering är tillfälligt pausad av säkerhetsskäl. Försök igen senare."
        case .cameraImageRejected(let frame): return "Servern kunde inte hitta ett enda tydligt ansikte i bild \(frame) av 3. Registreringen är inte klar. Försök igen med jämnt ljus och bara dig själv i bilden."
        case .configuration: return "Tjipp kunde inte ansluta säkert. Kontrollera att du har den senaste versionen av appen."
        case .rejected: return "Begäran kunde inte godkännas. Uppdatera status och försök igen."
        case .unavailable: return "Tjipp svarar inte. Kontrollera din internetanslutning och försök igen."
        case .overloaded: return "Servern är tillfälligt upptagen. Vänta en stund och uppdatera ditt ID innan du försöker igen."
        case .cancelled: return "Åtgärden avbröts."
        case .keyUnavailable: return "Telefonens skyddade nyckel kunde inte öppnas. Enhetskod och Secure Enclave krävs."
        }
    }
}

enum WalletEnvironment: String, CaseIterable {
    case original, folkidentitet
    var keychainService: String {
        self == .original ? "se.openid.wallet.v1" : "se.openid.wallet.folkidentitet.v1"
    }
    var suggestedOrigin: String {
        self == .original ? ServerConfiguration.betaOrigin : "https://api.folkidentitet.se"
    }
    func initialConfiguration(saved: ServerConfiguration?) throws -> ServerConfiguration? {
        if self == .original { return ServerConfiguration.initial(saved: saved) }
        guard saved == nil || saved?.origin == suggestedOrigin else { throw WalletError.rejected }
        // Only this fixed origin supports automatic enrolment. Existing keys
        // and receipts stay in their own keychain, independent of the old app.
        return try ServerConfiguration(origin: suggestedOrigin, pairing: "")
    }
}

struct ServerConfiguration: Codable, Equatable {
    static let betaOrigin = "https://api.openid.tensetti.io"
    static var beta: ServerConfiguration { try! ServerConfiguration(origin: betaOrigin, pairing: "") }
    let origin: String
    let pairing: String
    var isPublicBeta: Bool { origin == Self.betaOrigin }
    static func initial(saved: ServerConfiguration?) -> ServerConfiguration {
        // Keep enrolled devices bound to their saved server. Never migrate a private identity.
        saved ?? beta
    }
    init(origin: String, pairing: String) throws {
        let value = origin.trimmingCharacters(in: .whitespacesAndNewlines)
        guard var parts = URLComponents(string: value), parts.scheme == "https",
              let host = parts.host, !host.isEmpty, parts.user == nil, parts.password == nil,
              parts.query == nil, parts.fragment == nil, parts.percentEncodedPath == "" || parts.percentEncodedPath == "/",
              parts.port == nil || (1...65535).contains(parts.port!),
              (pairing.range(of: "^[A-Za-z0-9_-]{32,128}\\z", options: .regularExpression) != nil || (pairing.isEmpty && [Self.betaOrigin, WalletEnvironment.folkidentitet.suggestedOrigin].contains(value))) else { throw WalletError.configuration }
        parts.path = ""
        guard let url = parts.url else { throw WalletError.configuration }
        self.origin = url.absoluteString; self.pairing = pairing
    }
    var url: URL { URL(string: origin)! }
}

enum CredentialState: String, Codable {
    case pending = "PENDING_REVIEW", active = "ACTIVE", revoked = "REVOKED", expired = "EXPIRED"
    static func registrationResult(_ result: [String: Any], credentialID: String, documentExpiry: String,
                                   review: EnrollmentReview,
                                   now: TimeInterval = Date().timeIntervalSince1970) throws -> CredentialState {
        // JSONDecoder rejects integer 0/1 masquerading as Booleans in a response.
        struct Result: Decodable {
            struct Credential: Decodable {
                let id: String
                let state: CredentialState
                let expiresAt: Int64?
            }
            let checksPassed: Bool
            let issuanceEnabled: Bool
            let manualReview: Bool?
            let appAttest: Bool
            let passiveAuthentication: Bool
            let chipAuthentication: String
            let poseCheck: String
            let credential: Credential
        }
        let value = try JSONDecoder().decode(Result.self, from: JSONSerialization.data(withJSONObject: result))
        guard value.checksPassed, value.credential.id == credentialID, value.appAttest,
              value.passiveAuthentication, value.chipAuthentication == "SERVER_VERIFIED_CA" else { throw WalletError.rejected }
        switch review {
        case .automatic:
            guard value.issuanceEnabled, value.manualReview != true, value.poseCheck == "PASSED", value.credential.state == .active,
                  let end = value.credential.expiresAt, TimeInterval(end) > now,
                  DocumentValidity.lastDay(TimeInterval(end), format: "yyMMdd") == documentExpiry else { throw WalletError.rejected }
            return .active
        case .manual:
            guard !value.issuanceEnabled, value.manualReview == true, value.poseCheck == "NOT_PERFORMED", value.credential.state == .pending else { throw WalletError.rejected }
            return .pending
        }
    }
    var guidance: String {
        switch self {
        case .pending: return "Din ansökan väntar på manuell granskning. Du kan se om ditt ID har aktiverats genom att låsa upp Tjipp eller välja Hämta ID-status under Inställningar."
        case .active: return "Ditt ID är aktivt. Starta en inloggning hos tjänsten och välj Skanna QR-kod."
        case .revoked: return "Ditt ID är spärrat och kan inte användas. Gå till Inställningar för att ta bort den spärrade nyckeln och registrera ett nytt ID."
        case .expired: return "Ditt ID har gått ut. Spärra det först under Inställningar. När spärren är bekräftad kan du ta bort den gamla nyckeln och registrera ett nytt ID."
        }
    }
    var title: String {
        switch self { case .pending: return "Väntar på granskning"; case .active: return "Aktivt"; case .revoked: return "Spärrat"; case .expired: return "Utgånget" }
    }
}
/// The server bound is exclusive. Never apply the phone's time zone or assume
/// that a Swedish calendar day lasts 24 hours across daylight saving changes.
enum DocumentValidity {
    static func lastDay(_ end: TimeInterval, format: String = "d MMMM yyyy") -> String? {
        guard end.isFinite, (1...253402300799).contains(end),
              let zone = TimeZone(identifier: "Europe/Stockholm") else { return nil }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        let date = Date(timeIntervalSince1970: end)
        guard calendar.startOfDay(for: date) == date else { return nil }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "sv_SE")
        formatter.calendar = calendar
        formatter.timeZone = zone
        formatter.dateFormat = format
        return formatter.string(from: date.addingTimeInterval(-1))
    }
}

struct LocalCredential: Codable {
    let id: String
    let wrappedKey: Data
    let publicKey: Data
}
struct WalletRequest: Codable, Identifiable, Equatable {
    let id: String
    let relyingParty: String
    let purpose: String
    let code: String
    let expiresAt: TimeInterval
    /// Exact plain text the holder signs. Present only for a signature; approved with the separate "sign" action.
    var signMessage: String? = nil
    /// "pin" when the service requires the security code as well as Face ID (like BankID's PIN requirement).
    var verification: String? = nil
    var needsSecurityCode: Bool { verification == "pin" }
    var expired: Bool { expiresAt <= Date().timeIntervalSince1970 }
    var isSigning: Bool { signMessage != nil }
    static func validLabel(_ text: String, limit: Int) -> Bool {
        !text.isEmpty && text.unicodeScalars.count <= limit &&
            text == text.trimmingCharacters(in: .whitespacesAndNewlines) &&
            !text.unicodeScalars.contains {
                CharacterSet.controlCharacters.contains($0) || CharacterSet.newlines.contains($0)
                    || $0.properties.generalCategory == .format
            }
    }
    /// Same rules as the server: bounded plain text, no control or bidirectional override characters.
    static func validSignMessage(_ text: String) -> Bool {
        let forbidden: Set<UInt32> = [0x2028, 0x2029, 0x202a, 0x202b, 0x202c, 0x202d, 0x202e, 0x2066, 0x2067, 0x2068, 0x2069, 0xfeff]
        return !text.isEmpty && text.unicodeScalars.count <= 400 && text == text.trimmingCharacters(in: .whitespacesAndNewlines)
            && text.filter({ $0 == "\n" }).count <= 12
            && !text.unicodeScalars.contains { ($0.value < 32 && $0.value != 10) || (127..<160).contains($0.value) || forbidden.contains($0.value) }
    }
}
struct MeetingSession: Decodable, Equatable {
    static let purpose = "Dela namn och ansiktsbild för id-kontroll på plats"
    let id: String
    let expiresAt: TimeInterval
    let request: WalletRequest?

    var qrPayload: String { "tjipp:meeting:v1:" + id }

    func validate(now: TimeInterval) throws {
        guard id.range(of: "^[a-f0-9]{64}\\z", options: .regularExpression) != nil,
              expiresAt.rounded(.down) == expiresAt, expiresAt > now, expiresAt <= now + 90 else { throw WalletError.rejected }
        if let request {
            guard request.id == id, request.expiresAt == expiresAt,
                  request.purpose == Self.purpose, request.signMessage == nil, request.verification == nil,
                  SecurityCode.valid(request.code), !request.relyingParty.hasSuffix(" "),
                  request.relyingParty.range(of: "^[A-Za-zÅÄÖåäöÉé0-9][A-Za-zÅÄÖåäöÉé0-9 .&'()-]{0,99}\\z", options: .regularExpression) != nil
            else { throw WalletError.rejected }
        }
    }
}
struct WalletEvent: Codable, Identifiable {
    let id: String
    let kind: String
    let time: TimeInterval
    var title: String {
        switch kind {
        case "REVIEW_REQUESTED": return "Ansökan skickad för manuell granskning"
        case "REVIEW_OPENED": return "En handläggare har öppnat din ansökan"
        case "REVIEW_DECLINED": return "Ansökan avslogs"
        case "CAPTURE_VERIFIED": return "Id- och personkontroll slutförd"
        case "ACTIVATED": return "ID aktiverat"
        case "DEVICE_QR_CREATED": return "QR-kod skapad för möte"
        case "DEVICE_STATUS_CHECKED": return "ID-status kontrollerad"
        case "REQUESTED": return "Ny begäran om legitimering"
        case "APPROVED": return "Begäran godkänd"
        case "SIGNED": return "Underskrift godkänd"
        case "SECURITY_CODE_SET": return "Säkerhetskod vald"
        case "SECURITY_CODE_FAILED": return "Fel säkerhetskod angiven"
        case "SECURITY_CODE_LOCKED": return "Säkerhetskoden spärrad"
        case "REJECTED": return "Begäran nekad"
        case "AUTHENTICATED": return "Inloggning genomförd"
        case "MEETING_APPROVED": return "Delning på plats godkänd"
        case "MEETING_SHARED": return "Namn och ansiktsbild hämtade"
        case "REVOKED": return "ID spärrat permanent"
        default: return "Status ändrad"
        }
    }
}
struct WalletSnapshot: Decodable {
    let credentialId: String
    let state: CredentialState
    let createdAt: TimeInterval
    let expiresAt: TimeInterval?
    let requests: [WalletRequest]
    let events: [WalletEvent]
    let environment: String
    let legalIdentityIssued: Bool
    var tjippIssued: Bool? = nil
    var identity: PassportIdentity? = nil
    var revocationCode: String? = nil
    var securityCode: SecurityCodeStatus? = nil
    var hasMeetingPortrait: Bool? = nil
    var meeting: MeetingSession? = nil
    var issuedByTjipp: Bool {
        environment == "PRODUCTION" && tjippIssued == true && !legalIdentityIssued
    }
    func displayState(at now: TimeInterval) -> CredentialState {
        guard state == .active else { return state }
        guard issuedByTjipp else { return .pending }
        return (expiresAt ?? 0) > now ? .active : .expired
    }
    func validate(for id: String, action: String = "snapshot", previous: MeetingSession? = nil,
                  now: TimeInterval = Date().timeIntervalSince1970) throws {
        if issuedByTjipp {
            guard state != .pending else { throw WalletError.rejected }
            if state == .active {
                guard let expiresAt, expiresAt > createdAt,
                      DocumentValidity.lastDay(expiresAt) != nil else { throw WalletError.rejected }
            }
        } else if environment == "PRODUCTION" {
            guard tjippIssued == false, !legalIdentityIssued,
                  [.pending, .revoked, .expired].contains(state) else { throw WalletError.rejected }
        } else {
            // Older registrations remain accessible for status and permanent revocation.
            guard environment == "PRIVATE_PILOT", !legalIdentityIssued, tjippIssued != true else { throw WalletError.rejected }
        }
        guard credentialId == id,
              issuedByTjipp || ["snapshot", "revoke", "meeting-delete"].contains(action),
              action != "revoke" || state == .revoked,
              requests.count <= 5, Set(requests.map(\.id)).count == requests.count, events.count <= 50,
              state == .active || requests.isEmpty,
              (state == .active || state == .pending) || identity == nil else { throw WalletError.rejected }
        try identity?.validate()
        if identity?.documentType == .nationalID {
            guard hasMeetingPortrait != true, meeting == nil, !action.hasPrefix("meeting-") else { throw WalletError.rejected }
        }
        if action == "meeting-open" || action == "meeting-status" {
            guard state == .active, hasMeetingPortrait == true, let meeting, meeting.id != id,
                  let expiresAt, meeting.expiresAt <= expiresAt else { throw WalletError.rejected }
            try meeting.validate(now: now)
            if action == "meeting-status" {
                guard let previous, previous.id == meeting.id, previous.expiresAt == meeting.expiresAt,
                      previous.request == nil || previous.request == meeting.request else { throw WalletError.rejected }
            } else {
                guard previous == nil, meeting.request == nil else { throw WalletError.rejected }
            }
        } else if meeting != nil || (action == "meeting-share" && (state != .active || events.first?.kind != "MEETING_APPROVED"))
                    || (action == "meeting-delete" && hasMeetingPortrait != false) {
            throw WalletError.rejected
        }
        if let code = revocationCode { try RevocationProof.validateCode(code, for: id) }
        for request in requests {
            guard request.id.range(of: "^[a-f0-9]{64}\\z", options: .regularExpression) != nil,
                  request.purpose != MeetingSession.purpose, request.id != meeting?.id,
                  WalletRequest.validLabel(request.relyingParty, limit: 100),
                  WalletRequest.validLabel(request.purpose, limit: 200),
                  request.expiresAt.isFinite, request.expiresAt > 0, request.expiresAt <= now + 300,
                  request.code.range(of: "^[0-9]{6}\\z", options: .regularExpression) != nil,
                  request.signMessage.map({ WalletRequest.validSignMessage($0) && request.purpose.hasPrefix("Skriv under") }) ?? true,
                  request.verification == nil || request.verification == "pin" else { throw WalletError.rejected }
        }
        if let code = securityCode, !(0...SecurityCode.attempts).contains(code.attemptsRemaining) || (code.locked && code.attemptsRemaining != 0) { throw WalletError.rejected }
    }
}

struct RevocationProof: Codable {
    let origin: String
    let code: String
    var authorityURL: String? = nil
    static func endpoint(for origin: String, in info: [String: Any] = Bundle.main.infoDictionary ?? [:]) throws -> URL {
        guard let wallet = URLComponents(string: origin), let walletHost = wallet.host?.lowercased(),
              wallet.scheme == "https", wallet.user == nil, wallet.password == nil, wallet.path.isEmpty,
              wallet.query == nil, wallet.fragment == nil else { throw WalletError.configuration }
        let port = wallet.port.flatMap { $0 == 443 ? nil : ":" + String($0) } ?? ""
        let canonical = "https://" + walletHost + port
        guard let routes = info["TjippRevocationAuthorities"] as? [String: String],
              let text = routes[canonical], let url = URL(string: text), let host = url.host,
              text == "https://" + host + "/revoke", walletHost != host.lowercased(),
              !routes.keys.contains(where: { URL(string: $0)?.host?.lowercased() == host.lowercased() }) else { throw WalletError.configuration }
        return url
    }
    func destination(for credentialID: String, origin selected: String,
                     in info: [String: Any] = Bundle.main.infoDictionary ?? [:]) throws -> URL {
        try Self.validateCode(code, for: credentialID)
        let endpoint = try Self.endpoint(for: selected, in: info)
        let legacy = authorityURL == nil && origin == ServerConfiguration.betaOrigin &&
            endpoint.absoluteString == "https://o86p8fy3h6.execute-api.eu-north-1.amazonaws.com/revoke"
        guard origin == selected, authorityURL == endpoint.absoluteString || legacy else { throw WalletError.rejected }
        return endpoint
    }
    static func validateCode(_ code: String, for credentialID: String) throws {
        guard code.hasPrefix(credentialID + "."),
              code.range(of: "^[a-f0-9]{64}\\.[A-Za-z0-9_-]{43}\\z", options: .regularExpression) != nil else { throw WalletError.rejected }
    }
    var token: String { String(code.suffix(43)) }
}
struct PassportIdentity: Decodable {
    enum DocumentType: String, Decodable { case nationalID = "SWEDISH_NATIONAL_ID" }
    let displayName: String
    let birthDateMrz: String
    let portraitJpeg: String?
    var passportPersonalNumber: String? = nil
    var documentType: DocumentType? = nil
    func validate() throws {
        if let number = passportPersonalNumber {
            guard number.range(of: "^(?:[0-9]{10}|[0-9]{12})\\z", options: .regularExpression) != nil else { throw WalletError.rejected }
        }
        guard displayName.range(of: "^[A-Z ]{1,89}\\z", options: .regularExpression) != nil,
              birthDateMrz.range(of: "^[0-9]{6}\\z", options: .regularExpression) != nil else { throw WalletError.rejected }
        if documentType == .nationalID {
            guard portraitJpeg == nil, passportPersonalNumber.map({ $0.count == 12 }) ?? true else { throw WalletError.rejected }
            return
        }
        guard let portraitJpeg, let image = Data(base64Encoded: portraitJpeg), image.count <= 24000,
              image.starts(with: [0xff, 0xd8]), image.suffix(2) == Data([0xff, 0xd9]) else { throw WalletError.rejected }
    }
}
extension PassportIdentity {
    // Older passport profiles have a JPEG and no documentType. A national ID
    // profile must not include the portrait field, even when it would be null.
    private enum Field: String, CodingKey { case displayName, birthDateMrz, portraitJpeg, passportPersonalNumber, documentType }
    init(from decoder: Decoder) throws {
        let data = try decoder.container(keyedBy: Field.self)
        displayName = try data.decode(String.self, forKey: .displayName)
        birthDateMrz = try data.decode(String.self, forKey: .birthDateMrz)
        passportPersonalNumber = try data.decodeIfPresent(String.self, forKey: .passportPersonalNumber)
        if data.contains(.documentType) {
            documentType = try data.decode(DocumentType.self, forKey: .documentType)
            guard !data.contains(.portraitJpeg) else { throw WalletError.rejected }
            portraitJpeg = nil
        } else {
            portraitJpeg = try data.decode(String.self, forKey: .portraitJpeg)
        }
    }
}
struct DeviceChallenge: Decodable {
    let id: String
    let signingInput: String
    static func usesCode(_ action: String, _ verification: String?) -> Bool {
        action == "set-pin" || (["approve", "sign"].contains(action) && verification == "pin")
    }
    static func codeBytes(_ challenge: Data, nonce: Data, codes: [String: String]) throws -> Data {
        guard nonce.count == 32, Set(codes.keys).isSubset(of: ["pin", "newPin"]),
              codes.values.allSatisfy(SecurityCode.valid) else { throw WalletError.rejected }
        var result = Data("Tjipp-Wallet-Code-v2\0".utf8)
        result.append(challenge)
        result.append(0)
        result.append(nonce)
        result.append(0)
        result.append(contentsOf: (codes["pin"] ?? "").utf8)
        result.append(0)
        result.append(contentsOf: (codes["newPin"] ?? "").utf8)
        return result
    }
    // Sign only the request details shown to the user.
    func validatedBytes(configuration: ServerConfiguration, credentialID: String, action: String,
                        request: WalletRequest?, inspectID: String? = nil, now: TimeInterval = Date().timeIntervalSince1970) throws -> Data {
        guard let bytes = Data(base64Encoded: signingInput), bytes.count <= 4096 else { throw WalletError.rejected }
        let value = try JSONDecoder().decode(SigningEnvelope.self, from: bytes)
        guard value.version == (Self.usesCode(action, request?.verification) ? 2 : 1), value.origin == configuration.origin, value.credentialId == credentialID,
              value.action == action, value.challengeId == id, value.requestId == (request?.id ?? inspectID),
              value.expiresAt > now, value.expiresAt <= now + 90,
              value.relyingParty == request?.relyingParty, value.purpose == request?.purpose,
              value.code == request?.code, value.signMessage == request?.signMessage,
              value.verification == request?.verification,
              ["snapshot", "inspect", "approve", "sign", "reject", "revoke", "set-pin",
               "meeting-open", "meeting-status", "meeting-share", "meeting-cancel", "meeting-delete"].contains(action),
              ["inspect", "meeting-status", "meeting-cancel"].contains(action) == (inspectID != nil),
              inspectID == nil || inspectID!.range(of: "^[a-f0-9]{64}\\z", options: .regularExpression) != nil,
              ["approve", "sign", "reject", "meeting-share"].contains(action) == (request != nil),
              // A signature is never approved as a login, and a login never as a signature.
              action != "approve" || request?.signMessage == nil, action != "sign" || request?.signMessage != nil,
              request == nil || request!.expiresAt > now else { throw WalletError.rejected }
        if action == "meeting-share", let request {
            try MeetingSession(id: request.id, expiresAt: request.expiresAt, request: request).validate(now: now)
        } else if request?.purpose == MeetingSession.purpose {
            throw WalletError.rejected
        }
        return bytes
    }
}
private struct SigningEnvelope: Decodable {
    let version: Int
    let origin: String
    let credentialId: String
    let action: String
    let requestId: String?
    let challengeId: String
    let expiresAt: TimeInterval
    let relyingParty: String?
    let purpose: String?
    let code: String?
    let signMessage: String?
    let verification: String?
}
struct SecurityCodeStatus: Decodable, Equatable {
    let set: Bool
    let locked: Bool
    let attemptsRemaining: Int
}
enum SecurityCode {
    static let attempts = 5
    /// Exactly six ASCII digits; the server decides, this only avoids a pointless round trip.
    static func valid(_ code: String) -> Bool {
        code.count == 6 && code.unicodeScalars.allSatisfy { (48...57).contains($0.value) }
    }
    /// Same simple rules as the server, which also refuses the passport birth date.
    static func weak(_ code: String) -> Bool {
        guard valid(code) else { return true }
        let digits = code.unicodeScalars.map { Int($0.value) - 48 }
        let steps = Set((0..<5).map { digits[$0 + 1] - digits[$0] })
        if Set(digits).count <= 2 || steps == [1] || steps == [-1] { return true }
        let chars = Array(code)
        return chars[0..<3] == chars[3..<6] || (chars[0..<2] == chars[2..<4] && chars[2..<4] == chars[4..<6])
    }
}
enum RequestLink {
    // Both server endpoints encode exactly this ASCII string. Never resolve a
    // scanned URL, decode path escapes or use its host as a network destination.
    private static let prefix = "openid://request/"
    private static func identifier(in text: String) -> String? {
        guard text.utf8.count == prefix.utf8.count + 64, text.hasPrefix(prefix) else { return nil }
        let value = text.utf8.dropFirst(prefix.utf8.count)
        guard value.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else { return nil }
        return String(decoding: value, as: UTF8.self)
    }
    static func url(from text: String) -> URL? {
        guard identifier(in: text) != nil else { return nil }
        return URL(string: text)
    }
    static func identifier(_ url: URL) -> String? {
        guard url.baseURL == nil else { return nil }
        return identifier(in: url.absoluteString)
    }
}

/// Only a presentation preference. Older profiles store a flat MRZ name,
/// without a surname boundary or a population-register calling-name marker.
struct CardNamePreference: Codable, Equatable {
    let given: Int
    let familyStart: Int
    private let binding: Data

    static func account(_ credential: LocalCredential) -> String {
        "card-name-v1-" + credential.id
    }

    init?(fullName: String, given: Int, familyStart: Int) {
        let words = fullName.split(separator: " ")
        guard given >= 0, given < familyStart, familyStart < words.count else { return nil }
        self.given = given
        self.familyStart = familyStart
        self.binding = Data(SHA256.hash(data: Data(fullName.utf8)))
    }
}

struct CardName {
    let original: String
    let words: [String]
    let choice: CardNamePreference?

    init(_ fullName: String, preference: CardNamePreference?) {
        original = fullName
        words = fullName.split(separator: " ").map { $0.capitalized }
        if let preference,
           CardNamePreference(fullName: fullName, given: preference.given, familyStart: preference.familyStart) == preference {
            choice = preference
        } else {
            choice = nil
        }
    }

    var greeting: String {
        if let choice { return "Hej, \(words[choice.given])!" }
        return words.count == 2 ? "Hej, \(words[0])!" : "Hej!"
    }

    var front: String {
        guard let choice else { return words.joined(separator: " ") }
        return words[choice.given] + " " + words[choice.familyStart...].joined(separator: " ")
    }
}
