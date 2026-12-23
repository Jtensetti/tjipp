import SwiftUI
import LocalAuthentication
import Security
import Network

@MainActor final class WalletModel: ObservableObject {
    @Published private(set) var configuration: ServerConfiguration?
    @Published private(set) var credential: LocalCredential?
    @Published private(set) var snapshot: WalletSnapshot?
    @Published private var namePreference: CardNamePreference?
    @Published private(set) var ownerPilot: OwnerPilotDisplay?
    @Published private(set) var ownerPilotEnrolled = false
    @Published private(set) var ownerPilotBlocked = false
    @Published private(set) var ownerPilotInactive = false
    @Published private(set) var deviceActivity: [WalletEvent] = []
    private var pilotExpiry: Task<Void, Never>?
    private var pilotConnection: NWPathMonitor?
    @Published private(set) var revocationProof: RevocationProof?
    @Published private(set) var unlocked = false
    @Published private(set) var busy = false
    @Published var error: String?
    @Published private(set) var statusMessage: String?
    @Published private(set) var decisionMessage: String?
    @Published var selectedTab = 0 {
        didSet { if selectedTab != 0 { closeMeeting() } }
    }
    @Published private(set) var presentingMeeting = false
    struct RequestScan: Identifiable { let id = UUID() }
    @Published var requestScan: RequestScan?
    private var scannedID: String?
    @Published var focusedRequest: WalletRequest?
    /// Shown beside the code field; a wrong code keeps the request open so the holder can try again.
    @Published private(set) var securityCodeMessage: String?
    @Published var registrationPresented = false
    @Published var settingsPresented = false
    private var vault: any CredentialVault
    @Published private(set) var environment: WalletEnvironment
    private let environmentVault: ((WalletEnvironment) -> any CredentialVault)?
    private let saveEnvironment: ((WalletEnvironment) -> Void)?
    @Published private(set) var confirmedRevocationID: String?
    private var context: LAContext?
    private var operationContext: LAContext?
    private var task: Task<Void, Never>?
    private var activeAction: String?
    private var generation = UUID()
    private var pendingLink: String?
    let verification = VerificationFlow()

    init(vault: any CredentialVault = SecureVault(), environment: WalletEnvironment = .original,
         environmentVault: ((WalletEnvironment) -> any CredentialVault)? = nil,
         saveEnvironment: ((WalletEnvironment) -> Void)? = nil) {
        self.vault = vault; self.environment = environment
        self.environmentVault = environmentVault; self.saveEnvironment = saveEnvironment
    }
    static func live() -> WalletModel {
        let selected = UserDefaults.standard.string(forKey: "tjipp.wallet.environment")
            .flatMap(WalletEnvironment.init(rawValue:)) ?? .folkidentitet
        return WalletModel(vault: SecureVault(environment: selected), environment: selected,
            environmentVault: { SecureVault(environment: $0) },
            saveEnvironment: { UserDefaults.standard.set($0.rawValue, forKey: "tjipp.wallet.environment") })
    }
    var canSwitchEnvironment: Bool {
        environmentVault != nil && !verification.busy && (!busy || isRefreshingStatus)
    }
    func switchEnvironment(to selected: WalletEnvironment) throws {
        guard canSwitchEnvironment, selected != environment, let environmentVault else { throw WalletError.rejected }
        // Keep the old key, configuration, revocation proof and receipts in their original storage.
        // A server change never rebinds an existing key or abandons an in-flight write.
        lock()
        vault = environmentVault(selected); environment = selected
        saveEnvironment?(selected)
    }

    var cardName: CardName? {
        guard unlocked, credential != nil, confirmedRevocationID == nil else { return nil }
        let name = usesOwnerCard ? currentOwnerCard?.displayName : snapshot?.identity?.displayName
        return name.map { CardName($0, preference: namePreference) }
    }

    func chooseCardName(_ choice: CardNamePreference?) throws {
        guard let credential, let name = cardName,
              CardName(name.original, preference: choice).choice == choice else { throw WalletError.rejected }
        let account = CardNamePreference.account(credential)
        if let choice { try vault.save(choice, account: account) }
        else { try vault.remove(account) }
        namePreference = choice
    }

    private func loadCardName() {
        namePreference = credential.flatMap {
            try? vault.read(CardNamePreference.account($0), as: CardNamePreference.self)
        }
    }

    var credentialState: CredentialState? {
        if let credential, confirmedRevocationID == credential.id { return .revoked }
        return snapshot?.state
    }
    var canOfferRegistration: Bool {
        unlocked && configuration != nil && snapshot == nil && confirmedRevocationID == nil && !ownerPilotEnrolled
    }
    var canResumeRegistration: Bool { canOfferRegistration && !busy && !verification.busy }
    var isRefreshingStatus: Bool { busy && activeAction == "snapshot" }
    var isInspectingRequest: Bool { busy && activeAction == "inspect" }
    func cancelStatusRefresh() {
        // Only a read may be abandoned. A write may have reached the server already.
        guard isRefreshingStatus else { return }
        generation = UUID(); task?.cancel(); activeAction = nil; busy = false
        pendingLink = nil; focusedRequest = nil
        statusMessage = "Statuskontrollen avbröts. Ingen ny status har hämtats. Registrering kräver att servern svarar."
    }
    var canForgetCredential: Bool {
        guard unlocked, !busy, !verification.busy, !ownerPilotEnrolled, let credential else { return false }
        return confirmedRevocationID == credential.id
            || (snapshot?.credentialId == credential.id && snapshot?.state == .revoked)
    }

    var revocationSite: URL? {
        configuration.flatMap { try? RevocationProof.endpoint(for: $0.origin) }
    }
    var canRevoke: Bool {
        guard unlocked, credential != nil, !canForgetCredential else { return false }
        if !busy { return true }
        return revocationSite != nil && revocationProof != nil
            && Self.canInterruptForRevocation(activeAction)
    }
    static func canInterruptForRevocation(_ action: String?) -> Bool {
        action == "snapshot" || action == "inspect"
    }

    func unlock() {
        guard !busy else { return }
        busy = true; error = nil; statusMessage = nil; decisionMessage = nil
        let epoch = generation
        task = Task {
            defer {
                if generation == epoch {
                    busy = false
                    if unlocked, credential != nil {
                        refresh()
                    } else { pendingLink = nil }
                }
            }
            do {
                let auth = LAContext(); context = auth
                guard try await auth.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: "Öppna ditt Tjipp") else { throw WalletError.cancelled }
                try Task.checkCancellation(); guard generation == epoch else { return }
                let saved = try vault.read("configuration", as: ServerConfiguration.self)
                let selected = try environment.initialConfiguration(saved: saved)
                configuration = try selected.map { try ServerConfiguration(origin: $0.origin, pairing: $0.pairing) }
                if saved == nil, let selected { try vault.save(selected, account: "configuration") }
                credential = try vault.read("credential", as: LocalCredential.self)
                guard credential == nil || configuration != nil else { throw WalletError.keyUnavailable }
                if environment == .folkidentitet, let credential {
                    let record = try vault.read(OwnerPilotRecord.account(credential), as: OwnerPilotRecord.self)
                    setOwnerPilotFlags(record)
                }
                if let configuration = self.configuration, let credential,
                   let proof = try vault.read("revocation-" + credential.id, as: RevocationProof.self),
                   (try? proof.destination(for: credential.id, origin: configuration.origin)) != nil {
                    revocationProof = proof
                }
                loadCardName()
                unlocked = true
            } catch {
                if generation == epoch, !Self.wasCancelled(error) {
                    self.error = "Kunde inte låsa upp. Försök igen med Face ID, Touch ID eller din enhetskod."
                }
            }
        }
    }
    func lock() {
        namePreference = nil
        deviceActivity.removeAll()
        clearPilotDisplay()
        setOwnerPilotFlags(nil)
        generation = UUID(); task?.cancel(); context?.invalidate(); context = nil
        operationContext?.invalidate(); operationContext = nil
        verification.cancel(); presentingMeeting = false; snapshot = nil; credential = nil; configuration = nil; revocationProof = nil; confirmedRevocationID = nil
        focusedRequest = nil; registrationPresented = false; settingsPresented = false
        unlocked = false; busy = false; activeAction = nil; error = nil; statusMessage = nil; decisionMessage = nil
        securityCodeMessage = nil; pendingLink = nil; scannedID = nil; requestScan = nil
    }
    func saveConfiguration(origin: String, pairing: String) throws {
        guard unlocked, !busy, !verification.busy else { throw WalletError.rejected }
        let value = try ServerConfiguration(origin: origin, pairing: pairing)
        guard environment == .original || value.origin == environment.suggestedOrigin else { throw WalletError.rejected }
        // Only the pairing code may change after enrollment.
        if credential != nil, configuration?.origin != value.origin { throw WalletError.rejected }
        clearPilotDisplay()
        try vault.save(value, account: "configuration"); configuration = value; snapshot = nil
    }
    func beginRegistration() {
        guard unlocked, let configuration, !busy, !verification.busy else { error = "Lås upp och anslut till din server först."; return }
        guard canResumeRegistration else { error = "Det finns redan en registrering. Spärra den och ta sedan bort den gamla nyckeln innan du börjar om."; return }
        do {
            guard let context else { throw WalletError.keyUnavailable }
            if credential == nil { credential = try vault.createCredential(context: context) }
            guard let credential else { throw WalletError.keyUnavailable }
            verification.prepare(configuration: configuration, credential: credential,
                                 receipts: EnrollmentReceiptStore(vault: vault))
            statusMessage = nil; error = nil
            registrationPresented = true
        } catch { self.error = error.localizedDescription }
    }
    func refresh() {
        guard !busy, unlocked, !presentingMeeting, focusedRequest == nil, requestScan == nil, scannedID == nil else { return }
        if let id = pendingLink {
            pendingLink = nil
            perform("inspect", inspectID: id)
        }
        else { perform("snapshot") }
    }
    private var acceptingRequest: Bool {
        !busy && !verification.busy && !registrationPresented && !settingsPresented &&
            !presentingMeeting && focusedRequest == nil && pendingLink == nil &&
            requestScan == nil && scannedID == nil
    }

    private var activeID: Bool {
        guard unlocked, let credential, let snapshot, credentialState == .active,
              credential.id == snapshot.credentialId else { return false }
        return snapshot.expiresAt.map { $0 > Date().timeIntervalSince1970 } ?? true
    }

    // A display card can open the camera. Only the regular wallet service can
    // return an active ID and a matching request for review.
    func startRequestScan() {
        guard acceptingRequest else { return }
        guard activeID || currentOwnerCard != nil else { error = "Du behöver ett aktivt ID. Välj Hämta ID-status under Inställningar."; return }
        decisionMessage = nil
        requestScan = RequestScan()
    }

    func receiveScan(_ url: URL, session: RequestScan) {
        guard requestScan?.id == session.id, let id = RequestLink.identifier(url) else { return }
        scannedID = id
        requestScan = nil
    }

    // Let SwiftUI finish dismissing the camera before presenting an approval.
    // Closing the camera without a match never opens a request.
    func finishRequestScan() {
        guard requestScan == nil else { return }
        guard let id = scannedID else { refreshMissingCard(); return }
        scannedID = nil
        guard unlocked, acceptingRequest else { return }
        guard activeID || currentOwnerCard != nil else {
            refreshMissingCard()
            error = "Kortet behöver uppdateras. Skanna igen när det är klart."
            return
        }
        inspect(id)
    }

    var canPresentMeeting: Bool {
        if usesOwnerCard { return currentOwnerCard != nil && selectedTab == 0 }
        return unlocked && credentialState == .active && credential != nil && selectedTab == 0
            && snapshot?.identity?.documentType != .nationalID
            && (snapshot?.expiresAt ?? 0) > Date().timeIntervalSince1970
    }
    var sharingMeeting: Bool { busy && activeAction == "meeting-share" }

    func openMeeting() {
        guard canPresentMeeting, acceptingRequest else { return }
        if usesOwnerCard {
            guard pilotAvailable else { return }
            presentingMeeting = true
            refreshOwnerPilot()
            return
        }
        presentingMeeting = true
        if snapshot?.hasMeetingPortrait == true { perform("meeting-open") }
    }
    func checkMeeting() {
        guard presentingMeeting, canPresentMeeting, let meeting = snapshot?.meeting,
              meeting.request == nil, meeting.expiresAt > Date().timeIntervalSince1970 else { return }
        perform("meeting-status", inspectID: meeting.id)
    }
    func shareMeeting(_ request: WalletRequest) {
        guard presentingMeeting, canPresentMeeting, request == snapshot?.meeting?.request, !request.expired else { return }
        perform("meeting-share", request: request)
    }
    func closeMeeting() {
        guard presentingMeeting else { return }
        presentingMeeting = false
        if usesOwnerCard {
            // Rotate the server reference when a displayed code is put away.
            if !busy && currentOwnerCard != nil { refreshOwnerPilot() }
            return
        }
        let session = snapshot?.meeting
        snapshot?.meeting = nil
        // A pending read must not put a dismissed code back on the screen.
        if activeAction == "meeting-status" || activeAction == "meeting-open" {
            generation = UUID(); task?.cancel(); busy = false; activeAction = nil
        }
        if !busy, let session, session.expiresAt > Date().timeIntervalSince1970 {
            perform("meeting-cancel", inspectID: session.id)
        }
    }
    func deleteMeetingPortrait() {
        guard snapshot?.hasMeetingPortrait == true, !presentingMeeting else { return }
        perform("meeting-delete")
    }
    func decide(_ request: WalletRequest, approve: Bool, securityCode: String? = nil) {
        // The code travels only with an approval the service asked to protect with it; rejecting never needs it.
        let code = approve && request.needsSecurityCode ? securityCode : nil
        if approve && request.needsSecurityCode && !(code.map(SecurityCode.valid) ?? false) {
            securityCodeMessage = "Skriv din säkerhetskod med sex siffror."; return
        }
        perform(approve ? (request.isSigning ? "sign" : "approve") : "reject", request: request, extra: code.map { ["pin": $0] } ?? [:])
    }
    /// Choose a code, or change it: the current code is then required and counted like any other attempt.
    func setSecurityCode(current: String?, new: String) {
        guard SecurityCode.valid(new), current.map(SecurityCode.valid) ?? true else { securityCodeMessage = "Koden ska vara sex siffror."; return }
        guard !SecurityCode.weak(new) else { securityCodeMessage = WalletError.securityCode("PIN_WEAK", nil).localizedDescription; return }
        var extra = ["newPin": new]
        if let current { extra["pin"] = current }
        perform("set-pin", extra: extra)
    }
    func clearSecurityCodeMessage() { securityCodeMessage = nil }
    func withdrawEnrollmentConsent(_ receiptID: String) {
        guard unlocked, !busy, !verification.busy, let configuration, let credential else { return }
        clearPilotDisplay()
        busy = true; activeAction = "withdraw-consent"; error = nil; statusMessage = nil
        let epoch = generation
        task = Task {
            defer { if generation == epoch { busy = false; activeAction = nil } }
            do {
                let receipts = EnrollmentReceiptStore(vault: vault)
                guard var receipt = try receipts.read(for: credential.id).first(where: { $0.id == receiptID }),
                      receipt.origin == configuration.origin else { throw WalletError.rejected }
                let auth = LAContext(); operationContext = auth
                defer { auth.invalidate(); if generation == epoch { operationContext = nil } }
                let reason = ownerPilotEnrolled ? "Återkalla samtycket och spärra visningskortet" : "Återkalla ditt biometriska samtycke"
                guard try await auth.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason) else { throw WalletError.cancelled }
                try Task.checkCancellation(); guard generation == epoch else { return }
                let payload = try receipt.withdrawalPayload()
                let signature = try vault.sign(payload, credential: credential, context: auth)
                if ownerPilotEnrolled { try blockOwnerPilot(credential) }
                let result = try await WalletAPI(configuration: configuration).postObject("/native/withdraw", body:
                    ["publicKey":credential.publicKey.base64EncodedString(), "payload":payload.base64EncodedString(), "signature":signature.base64EncodedString()])
                try Task.checkCancellation(); guard generation == epoch else { return }
                guard result["withdrawn"] as? Bool == true, result["receipt"] as? String == receipt.id else { throw WalletError.rejected }
                receipt.state = .withdrawn; try receipts.save(receipt)
                if ownerPilotEnrolled {
                    await finishPilotRevocation(credential, auth: auth, epoch: epoch)
                    guard generation == epoch else { return }
                }
                if snapshot?.hasMeetingPortrait == true { refreshAfterBusy(epoch: epoch) }
                statusMessage = "Återkallelsen är bekräftad." + (ownerPilotEnrolled ? " " + Self.pendingPilotRevocation : "")
            } catch {
                if generation == epoch, !Self.wasCancelled(error) {
                    self.error = "Återkallelsen kunde inte bekräftas. Försök igen när servern är tillgänglig. Om felet kvarstår, kontakta den ansvarige i kvittot."
                }
            }
        }
    }
    func revoke() {
        guard let configuration, let proof = revocationProof else { perform("revoke"); return }
        guard canRevoke, let credential else { return }
        // Only a read-only status request may be cancelled. A pending approval
        // must finish; cancelling its local Task cannot undo a server decision.
        if busy {
            generation = UUID(); task?.cancel(); pendingLink = nil
            focusedRequest = nil
        }
        busy = true; activeAction = "revoke"; error = nil; statusMessage = nil
        let epoch = generation
        task = Task {
            defer { if generation == epoch { busy = false; activeAction = nil } }
            do {
                let endpoint = try proof.destination(for: credential.id, origin: configuration.origin)
                let auth = LAContext(); operationContext = auth
                defer { auth.invalidate(); if generation == epoch { operationContext = nil } }
                guard try await auth.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: "Spärra ditt ID permanent") else { throw WalletError.cancelled }
                try Task.checkCancellation(); guard generation == epoch else { return }
                if ownerPilotEnrolled { try blockOwnerPilot(credential) }
                var request = URLRequest(url: endpoint)
                request.httpMethod = "POST"; request.timeoutInterval = 20
                request.setValue("application/json", forHTTPHeaderField: "Content-Type")
                request.setValue("application/json", forHTTPHeaderField: "Accept")
                request.httpBody = try JSONSerialization.data(withJSONObject: ["credential": credential.id, "token": proof.token, "confirm": true])
                let (data, status) = try await WalletHTTP().send(request, limit: 4096, revocationFor: configuration.origin)
                try Task.checkCancellation(); guard generation == epoch else { return }
                guard status == 200, let receipt = try JSONSerialization.jsonObject(with: data) as? [String: String],
                      receipt["credential"] == credential.id, receipt["state"] == "REVOKED" else { throw WalletError.unavailable }
                confirmedRevocationID = credential.id
                snapshot = nil; focusedRequest = nil
                if ownerPilotEnrolled {
                    await finishPilotRevocation(credential, auth: auth, epoch: epoch)
                    guard generation == epoch, !ownerPilotEnrolled else { return }
                }
                statusMessage = "Ditt ID är spärrat permanent. Under Inställningar kan du ta bort den spärrade nyckeln och registrera ett nytt ID med pass eller nationellt id-kort."
            } catch {
                if generation == epoch, !Self.wasCancelled(error) {
                    self.error = "Spärren kunde inte bekräftas. Kontrollera internetanslutningen och försök igen. Att radera appen spärrar inte ditt ID."
                }
            }
        }
    }
    private func perform(_ action: String, request: WalletRequest? = nil, inspectID: String? = nil, extra: [String: String] = [:]) {
        guard unlocked, !busy, let configuration, let credential else { return }
        // A permanent revocation confirmed by the separate authority must not
        // be replaced by an older verifier response, including EXPIRED.
        guard confirmedRevocationID != credential.id else { return }
        if ["approve", "sign", "reject", "set-pin"].contains(action), !activeID {
            error = "Du behöver ett aktivt ID. Välj Hämta ID-status under Inställningar."
            return
        }
        if action != "inspect" && action != "snapshot" { clearPilotDisplay() }
        if let request, request.expired {
            focusedRequest = nil
            error = "Tiden har gått ut. Starta om hos tjänsten och skanna den nya koden."
            return
        }
        busy = true; activeAction = action; error = nil; statusMessage = nil; decisionMessage = nil; securityCodeMessage = nil
        let epoch = generation
        task = Task {
            defer {
                if generation == epoch {
                    busy = false; activeAction = nil
                    // A snapshot and a private card check are different signed reads.
                    // Never rotate a visible QR, interrupt review or retry a blocked card.
                    if action == "snapshot" || (action == "inspect" && self.error == nil) {
                        refreshMissingCard()
                    }
                }
            }
            do {
                let api = WalletAPI(configuration: configuration, requestTimeout: action == "snapshot" ? 10 : 60)
                let challenge = try await api.post("/wallet/challenge", body: ["credentialId": credential.id,
                    "action": action, "requestId": (request?.id ?? inspectID) as Any? ?? NSNull()], as: DeviceChallenge.self)
                let bytes = try challenge.validatedBytes(configuration: configuration, credentialID: credential.id, action: action, request: request, inspectID: inspectID)
                try Task.checkCancellation(); guard generation == epoch else { return }
                let auth: LAContext
                let reuseUnlock = ["snapshot", "inspect", "meeting-open", "meeting-status", "meeting-cancel"].contains(action)
                if reuseUnlock {
                    guard let current = context else { throw WalletError.keyUnavailable }
                    auth = current
                }
                else {
                    auth = LAContext()
                    operationContext = auth
                    let reason: String
                    switch action {
                    case "revoke": reason = ownerPilotEnrolled ? "Spärra ditt ID och visningskort" : "Spärra ditt ID permanent"
                    case "set-pin": reason = "Spara säkerhetskoden för Tjipp"
                    case "sign": reason = "Skriv under för \(request?.relyingParty ?? "Tjipp")"
                    case "meeting-share": reason = "Dela namn och ansiktsbild med \(request?.relyingParty ?? "")"
                    case "meeting-delete": reason = "Radera originalbilden för id-kontroller på plats"
                    default: reason = "Bekräfta ditt val för \(request?.relyingParty ?? "Tjipp")"
                    }
                    guard try await auth.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason) else { throw WalletError.cancelled }
                }
                defer { if !reuseUnlock { auth.invalidate(); if generation == epoch { operationContext = nil } } }
                try Task.checkCancellation(); guard generation == epoch else { return }
                // Face ID / device passcode can outlive the request or the challenge.
                if !reuseUnlock {
                    _ = try challenge.validatedBytes(configuration: configuration, credentialID: credential.id,
                                                     action: action, request: request, inspectID: inspectID)
                }
                if action == "meeting-share" {
                    guard presentingMeeting, canPresentMeeting, let request, !request.expired,
                          snapshot?.meeting?.request == request else { throw WalletError.cancelled }
                }
                var signed = bytes
                var body: [String: Any] = ["challengeId": challenge.id]
                if DeviceChallenge.usesCode(action, request?.verification) {
                    var random = [UInt8](repeating: 0, count: 32)
                    guard SecRandomCopyBytes(kSecRandomDefault, random.count, &random) == errSecSuccess else {
                        throw WalletError.rejected
                    }
                    signed = try DeviceChallenge.codeBytes(bytes, nonce: Data(random), codes: extra)
                    body["codeNonce"] = random.map { String(format: "%02x", $0) }.joined()
                    for (key, value) in extra { body[key] = value }
                } else if !extra.isEmpty { throw WalletError.rejected }
                body["signature"] = try vault.sign(signed, credential: credential, context: auth).base64EncodedString()
                if action == "revoke", ownerPilotEnrolled { try blockOwnerPilot(credential) }
                let result = try await api.post("/wallet/execute", body: body, as: WalletSnapshot.self)
                try result.validate(for: credential.id, action: action, previous: snapshot?.meeting)
                try Task.checkCancellation(); guard generation == epoch else { return }
                if let code = result.revocationCode, let endpoint = try? RevocationProof.endpoint(for: configuration.origin) {
                    let proof = RevocationProof(origin: configuration.origin, code: code, authorityURL: endpoint.absoluteString)
                    _ = try proof.destination(for: credential.id, origin: configuration.origin)
                    try vault.save(proof, account: "revocation-" + credential.id)
                    revocationProof = proof
                }
                // Choosing a code from inside an open request returns to that request.
                snapshot = result; if action != "set-pin" { focusedRequest = nil }
                if ownerPilotEnrolled, result.state == .revoked || result.identity?.documentType == .nationalID {
                    if !ownerPilotBlocked { try blockOwnerPilot(credential) }
                    if action == "revoke", result.state == .revoked {
                        await finishPilotRevocation(credential, auth: auth, epoch: epoch)
                        guard generation == epoch else { return }
                    }
                    if ownerPilotEnrolled { statusMessage = Self.pendingPilotRevocation }
                } else if ownerPilotEnrolled, !ownerPilotBlocked, !ownerPilotInactive,
                          result.state == .active || result.state == .expired {
                    try retireOwnerCard(credential)
                }
                if action == "meeting-share" {
                    presentingMeeting = false
                    statusMessage = "Du har godkänt delningen. Kontrollanten ska jämföra bilden på sin skärm med dig."
                }
                if action == "meeting-delete" { statusMessage = "Originalbilden för id-kontroller på plats är raderad." }
                if action == "approve" { decisionMessage = "Ditt godkännande har skickats. Gå tillbaka till tjänsten för att se om inloggningen är klar." }
                if action == "sign" { decisionMessage = "Din underskrift har skickats. Gå tillbaka till tjänsten för att se att dokumentet är underskrivet." }
                if action == "set-pin" { statusMessage = "Din säkerhetskod är sparad. Använd den bara i Tjipp när du själv har startat ett ärende." }
                if action == "reject" { decisionMessage = request?.isSigning == true ? "Du avböjde underskriften. Ingenting har skrivits under." : "Du nekade legitimeringen. Du kan starta en ny inloggning hos tjänsten." }
                if action == "inspect", let link = inspectID {
                    focusedRequest = activeID ? result.requests.first { $0.id == link && !$0.expired } : nil
                    if focusedRequest == nil { self.error = "Begäran är inte längre tillgänglig. Starta om hos tjänsten och skanna den nya QR-koden." }
                }
            } catch {
                if generation == epoch, action.hasPrefix("meeting-") {
                    if Self.wasCancelled(error), action == "meeting-share" || action == "meeting-delete" { return }
                    presentingMeeting = false; snapshot?.meeting = nil
                    self.error = Self.failureMessage(action: action, error: error)
                    return
                }
                if generation == epoch, let walletError = error as? WalletError, case .securityCode(let code, _) = walletError {
                    // The server counted the attempt and returned how many remain; the request stays open for a retry.
                    securityCodeMessage = error.localizedDescription
                    if code == "PIN_LOCKED" { focusedRequest = nil; self.error = error.localizedDescription; refreshAfterBusy(epoch: epoch) }
                    return
                }
                if generation == epoch {
                    if Self.wasCancelled(error) { return }
                    // A rejected link says nothing about whether a new ID needs to be registered.
                    if action != "inspect" { snapshot = nil }
                    focusedRequest = nil
                    let message = Self.failureMessage(action: action, error: error)
                    if action == "snapshot" { statusMessage = message }
                    else { self.error = message }
                }
            }
        }
    }
    /// A locked code changes the holder's status; fetch it once the failed operation has finished.
    private func refreshAfterBusy(epoch: UUID) {
        Task { [weak self] in
            while self?.generation == epoch && self?.busy == true { try? await Task.sleep(nanoseconds: 50_000_000) }
            guard self?.generation == epoch else { return }
            self?.perform("snapshot")
        }
    }
    static func wasCancelled(_ error: Error) -> Bool {
        if error is CancellationError { return true }
        if let value = error as? LAError { return [.userCancel, .systemCancel, .appCancel].contains(value.code) }
        if let value = error as? WalletError, case .cancelled = value { return true }
        return false
    }
    static func failureMessage(action: String, error: Error) -> String {
        switch action {
        case "meeting-open": return "Kunde inte skapa en QR-kod. Tjänsten behöver ett aktivt ID och en godkänd originalbild. Uppdatera ditt ID under Inställningar eller använd fysisk legitimation."
        case "meeting-status": return "Kontrollen kunde inte uppdateras. Koden kan ha gått ut. Vänd kortet igen för att börja om."
        case "meeting-cancel": return "Koden är dold. Servern kunde inte bekräfta avbrottet. Utan ditt godkännande delas ingen bild."
        case "meeting-share": return "Det är oklart om delningen godkändes. Uppdatera ditt ID under Inställningar och kontrollera Aktivitet innan du försöker igen."
        case "meeting-delete": return "Raderingen kunde inte bekräftas. Välj Hämta ID-status under Inställningar."
        default: break
        }
        if action == "snapshot" {
            return "Kunde inte hämta aktuell status. Kontrollera internetanslutningen och att servern är tillgänglig. Välj sedan Hämta ID-status under Inställningar. En sparad spärrkod kan användas även när tjänsten är stängd."
        }
        if action == "inspect", let value = error as? WalletError, case .rejected = value {
            return "Begäran kunde inte öppnas. Den kan ha gått ut eller avslutats, eller ditt ID kan vara inaktivt. Välj Hämta ID-status under Inställningar. Om ditt ID är aktivt kan du starta om hos tjänsten."
        }
        if let value = error as? WalletError, case .securityCode = value { return value.localizedDescription }
        if ["approve", "sign", "reject", "revoke", "set-pin"].contains(action) {
            return "Vi kunde inte bekräfta att ditt val registrerades. Välj Hämta ID-status under Inställningar och kontrollera Aktivitet innan du försöker igen."
        }
        return "Kunde inte nå tjänsten. Kontrollera internetanslutningen och försök sedan igen."
    }
    func open(_ url: URL) {
        guard acceptingRequest else { return }
        guard let id = RequestLink.identifier(url) else { error = "Länken är inte en giltig Tjipp-begäran."; return }
        if unlocked && (credential == nil || canForgetCredential) {
            error = "Du behöver ett aktivt ID för att öppna en begäran."; return
        }
        inspect(id)
    }
    private func inspect(_ id: String) {
        selectedTab = 1
        if unlocked { perform("inspect", inspectID: id) }
        else { pendingLink = id }
    }
    func enrollmentReceipts() throws -> [EnrollmentReceipt] {
        guard unlocked, let credential else { return [] }
        return try EnrollmentReceiptStore(vault: vault).read(for: credential.id)
    }
    func forgetRevokedCredential() throws {
        guard canForgetCredential, let old = credential else { throw WalletError.rejected }
        // Keep the revocation proof if deleting the key fails. A leftover proof
        // after successful removal can only revoke an already revoked ID.
        try vault.remove("credential")
        if environment == .folkidentitet {
            clearPilotDisplay()
            setOwnerPilotFlags(nil)
            try? vault.remove(OwnerPilotRecord.account(old))
        }
        verification.cancel(); credential = nil; snapshot = nil; revocationProof = nil; confirmedRevocationID = nil
        focusedRequest = nil; pendingLink = nil; statusMessage = nil; decisionMessage = nil; error = nil
        securityCodeMessage = nil; selectedTab = 0
        try? vault.remove("revocation-" + old.id)
        try? vault.remove("enrollment-" + old.id)
        namePreference = nil
        try? vault.remove(CardNamePreference.account(old))
    }

    #if DEBUG && targetEnvironment(simulator)
    func configureOwnerPreview(_ display: OwnerPilotDisplay) {
        setOwnerPilotFlags(.enrolled(displayName: display.displayName, portraitJpeg: display.portraitJpeg))
        ownerPilot = display
    }
    func configureWaitingStatusPreview() {
        busy = true; activeAction = "snapshot"; statusMessage = nil
        task = Task { try? await Task.sleep(nanoseconds: 60_000_000_000) }
    }
    /// Synthetic UI/unit-test state only; never compiled into device builds.
    func configureRecoveryPreview(credential: LocalCredential?, state: CredentialState? = nil,
                                  statusError: Error? = nil, confirmedRevocation: Bool = false,
                                  identity: PassportIdentity? = nil) {
        configuration = try! ServerConfiguration(origin: "https://synthetic.invalid", pairing: String(repeating: "x", count: 43))
        self.credential = credential; unlocked = true; context = LAContext()
        loadCardName()
        if let credential, let state {
            snapshot = WalletSnapshot(credentialId: credential.id, state: state, createdAt: 1,
                expiresAt: state == .active ? Date().timeIntervalSince1970 + 300 : nil,
                requests: [], events: [], environment: "PRIVATE_PILOT", legalIdentityIssued: false, identity: identity)
        }
        statusMessage = statusError.map { Self.failureMessage(action: "snapshot", error: $0) }
        confirmedRevocationID = confirmedRevocation ? credential?.id : nil
    }
    #endif
}

extension WalletModel {
    private static let pendingPilotRevocation = "Visningskortet är dolt. Slutför spärren under Inställningar."

    // The card is a presentation only. Wallet authorization still uses the original snapshot.
    var usesOwnerCard: Bool {
        unlocked && environment == .folkidentitet && (snapshot == nil || snapshot?.state == .pending) &&
        snapshot?.identity?.documentType != .nationalID && confirmedRevocationID == nil && ownerPilotEnrolled && !ownerPilotInactive
    }

    var currentOwnerCard: OwnerPilotDisplay? {
        guard usesOwnerCard, ownerPilotEnrolled, !ownerPilotBlocked,
              credential != nil, confirmedRevocationID == nil,
              snapshot == nil || snapshot?.state == .pending,
              let display = ownerPilot, display.isCurrent(at: Date().timeIntervalSince1970)
        else { return nil }
        return display
    }

    private func recordDeviceEvent(_ kind: String) {
        let event = WalletEvent(id: UUID().uuidString, kind: kind, time: Date().timeIntervalSince1970)
        deviceActivity = [event] + deviceActivity.prefix(19)
    }

    private var pilotAvailable: Bool {
        unlocked && !busy && !verification.busy && !registrationPresented &&
        environment == .folkidentitet && configuration?.origin == WalletEnvironment.folkidentitet.suggestedOrigin &&
        credential != nil && context != nil
    }

    var canStartOwnerPilot: Bool {
        guard pilotAvailable, !ownerPilotEnrolled, !ownerPilotBlocked,
              credentialState == .pending, let snapshot, let credential else { return false }
        return snapshot.credentialId == credential.id && snapshot.identity?.portraitJpeg != nil && snapshot.identity?.documentType != .nationalID &&
            (snapshot.expiresAt.map { $0 > Date().timeIntervalSince1970 } ?? true)
    }

    func startOwnerPilot() {
        guard canStartOwnerPilot else { return }
        runPilotAction(.start)
    }

    func refreshMissingCard() {
        guard usesOwnerCard, currentOwnerCard == nil, !ownerPilotBlocked, acceptingRequest else { return }
        refreshOwnerPilot()
    }

    func refreshOwnerPilot() {
        guard pilotAvailable, usesOwnerCard, !ownerPilotBlocked else { return }
        runPilotAction(.status)
    }

    func revokeOwnerPilot() {
        guard pilotAvailable, ownerPilotEnrolled else { return }
        runPilotAction(.revoke)
    }

    private func setOwnerPilotFlags(_ record: OwnerPilotRecord?) {
        ownerPilotInactive = false
        switch record {
        case .inactive: ownerPilotEnrolled = true; ownerPilotBlocked = false; ownerPilotInactive = true
        case nil: ownerPilotEnrolled = false; ownerPilotBlocked = false
        case .enrolled: ownerPilotEnrolled = true; ownerPilotBlocked = false
        case .stopping: ownerPilotEnrolled = true; ownerPilotBlocked = true
        case .revoked: ownerPilotEnrolled = false; ownerPilotBlocked = true
        }
    }

    private func clearPilotDisplay() {
        pilotExpiry?.cancel()
        pilotExpiry = nil
        pilotConnection?.cancel()
        pilotConnection = nil
        ownerPilot = nil
    }

    private func showPilot(_ display: OwnerPilotDisplay) throws {
        clearPilotDisplay()
        let remaining = display.expiresAt - Date().timeIntervalSince1970
        guard remaining > 0, remaining <= 90 else { throw WalletError.rejected }
        ownerPilot = display
        let connection = NWPathMonitor()
        pilotConnection = connection
        connection.pathUpdateHandler = { [weak self, token = display.qrPayload] path in
            guard path.status != .satisfied else { return }
            Task { @MainActor [weak self] in
                guard let self, self.ownerPilot?.qrPayload == token else { return }
                self.presentingMeeting = false
                self.clearPilotDisplay()
                self.statusMessage = "Ingen kontakt med Tjipp. Kontrollera internetanslutningen."
            }
        }
        connection.start(queue: .main)
        pilotExpiry = Task { [weak self] in
            do { try await Task.sleep(nanoseconds: UInt64(remaining * 1_000_000_000)) }
            catch { return }
            guard !Task.isCancelled, let self, self.ownerPilot?.qrPayload == display.qrPayload else { return }
            self.presentingMeeting = false
            self.clearPilotDisplay()
            if self.selectedTab != 2 { self.refreshMissingCard() }
        }
    }

    /// A cancelled task or a switch between services may invalidate a response at any suspension point.
    private func requirePilotKey(_ key: LocalCredential, epoch: UUID) throws {
        try Task.checkCancellation()
        guard generation == epoch, unlocked, environment == .folkidentitet,
              configuration?.origin == WalletEnvironment.folkidentitet.suggestedOrigin,
              credential?.id == key.id else { throw WalletError.cancelled }
        guard let stored = try vault.read("credential", as: LocalCredential.self),
              stored.id == key.id, stored.publicKey == key.publicKey, stored.wrappedKey == key.wrappedKey
        else { throw WalletError.keyUnavailable }
    }

    private func runPilotAction(_ action: OwnerPilotAPI.Action) {
        guard let key = credential, let unlockContext = context else { return }
        if action != .status { presentingMeeting = false }
        // Keep a checked front visible during rotation, but never reuse its QR on opening.
        if action != .status || presentingMeeting { clearPilotDisplay() }
        busy = true; activeAction = "owner-" + action.rawValue; error = nil; statusMessage = nil
        let epoch = generation
        task = Task {
            defer {
                if generation == epoch {
                    busy = false; activeAction = nil
                    if pendingLink != nil { refresh() }
                }
            }
            do {
                try requirePilotKey(key, epoch: epoch)
                let auth = action == .status ? unlockContext : LAContext()
                defer {
                    if action != .status {
                        auth.invalidate()
                        if generation == epoch { operationContext = nil }
                    }
                }
                if action != .status {
                    operationContext = auth
                    let reason = action == .start
                        ? "Aktivera ditt Tjipp-ID och spara namn och foto på den här telefonen"
                        : "Spärra ditt Tjipp-ID permanent"
                    guard try await auth.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason) else { throw WalletError.cancelled }
                    try requirePilotKey(key, epoch: epoch)
                }
                if action == .revoke { try blockOwnerPilot(key) }
                try await executePilot(action, credential: key, auth: auth, epoch: epoch)
            } catch {
                guard generation == epoch else { return }
                presentingMeeting = false
                clearPilotDisplay()
                if ownerPilotBlocked && ownerPilotEnrolled { statusMessage = Self.pendingPilotRevocation }
                else if !Self.wasCancelled(error) {
                    switch action {
                    case .start: self.error = "Aktiveringen av ditt ID kunde inte bekräftas. Välj Hämta ID-status under Inställningar och försök igen."
                    case .status: statusMessage = "Tjipp kunde inte kontrollera ditt ID. Kontrollera internetanslutningen och försök igen."
                    case .revoke: self.error = "Spärren kunde inte bekräftas. Försök igen."
                    }
                }
            }
        }
    }

    private func executePilot(_ action: OwnerPilotAPI.Action, credential key: LocalCredential,
                              auth: LAContext, epoch: UUID) async throws {
        try requirePilotKey(key, epoch: epoch)
        let account = OwnerPilotRecord.account(key)
        let current = try vault.read(account, as: OwnerPilotRecord.self)
        let record: OwnerPilotRecord
        switch (action, current) {
        case (.start, nil):
            // Only a signed ordinary wallet read can populate this pending snapshot.
            guard let snapshot, credentialState == .pending else { throw WalletError.rejected }
            record = try OwnerPilotRecord(snapshot: snapshot, credential: key, now: Date().timeIntervalSince1970)
        case (.status, let .enrolled(name, jpeg)):
            guard !ownerPilotBlocked, confirmedRevocationID == nil,
                  snapshot == nil || snapshot?.state == .pending else { throw WalletError.rejected }
            record = .enrolled(displayName: name, portraitJpeg: jpeg)
        case (.revoke, .stopping): record = .stopping
        default: throw WalletError.rejected
        }
        let api = OwnerPilotAPI()
        let challenge = try await api.challenge(credentialID: key.id, action: action)
        try requirePilotKey(key, epoch: epoch)
        let bytes = try challenge.signingInput(credential: key, action: action)
        let signature = try vault.sign(bytes, credential: key, context: auth)
        try requirePilotKey(key, epoch: epoch)
        let result = try await api.execute(credential: key, action: action, challenge: challenge, signature: signature)
        try requirePilotKey(key, epoch: epoch)
        if let display = try result.validatedDisplay(for: action, record: record, credentialID: key.id,
                                                     challengeID: challenge.challengeId) {
            if action == .start {
                try vault.save(record, account: account)
                setOwnerPilotFlags(record)
            }
            try showPilot(display)
            if action == .start { recordDeviceEvent("ACTIVATED") }
            else if presentingMeeting { recordDeviceEvent("DEVICE_QR_CREATED") }
            else if deviceActivity.isEmpty { recordDeviceEvent("DEVICE_STATUS_CHECKED") }
        } else {
            presentingMeeting = false
            clearPilotDisplay()
            recordDeviceEvent("REVOKED")
            try vault.save(OwnerPilotRecord.revoked, account: account)
            setOwnerPilotFlags(.revoked)
            statusMessage = "Visningskortet är spärrat."
        }
    }

    /// Persist the display restriction even across an offline relaunch.
    /// The holder can still explicitly revoke the separate private card.
    private func retireOwnerCard(_ key: LocalCredential) throws {
        clearPilotDisplay()
        ownerPilotInactive = true
        let account = OwnerPilotRecord.account(key)
        guard let record = try vault.read(account, as: OwnerPilotRecord.self) else { throw WalletError.keyUnavailable }
        try vault.save(record.inactiveCopy(), account: account)
    }

    /// Drop both personal fields before sending a revocation. A failed transfer can be retried
    /// with the same device key but cannot bring the card back on the next unlock.
    private func blockOwnerPilot(_ key: LocalCredential) throws {
        presentingMeeting = false
        clearPilotDisplay()
        try vault.save(OwnerPilotRecord.stopping, account: OwnerPilotRecord.account(key))
        setOwnerPilotFlags(.stopping)
    }

    private func finishPilotRevocation(_ key: LocalCredential, auth: LAContext, epoch: UUID) async {
        do { try await executePilot(.revoke, credential: key, auth: auth, epoch: epoch) }
        catch {
            if generation == epoch { statusMessage = Self.pendingPilotRevocation }
        }
    }
}
