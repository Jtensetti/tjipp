import Foundation
import CryptoKit
import DeviceCheck
import NFCPassportReader
import LocalAuthentication

@MainActor final class VerificationFlow: ObservableObject {
    private var configuration: ServerConfiguration?
    private var credential: LocalCredential?
    private var receipts = EnrollmentReceiptStore()
    @Published var phase = 0
    @Published var completed = false
    @Published var failed = false
    @Published var stepTitle = "Id-handling"
    @Published var passportRead = false
    @Published private(set) var notice: EnrollmentNotice?
    @Published private(set) var noticeText: EnrollmentText?
    @Published private(set) var loadingNotice = false
    @Published var termsAccepted = false
    @Published var review: EnrollmentReview? {
        didSet {
            if oldValue != review { meetingPortrait = false; clearDocument() }
        }
    }
    var biometricsAccepted: Bool { review == .automatic }
    var selectionComplete: Bool {
        termsAccepted && (biometricsAccepted || (review == .manual && notice?.manualReviewAvailable == true))
    }
    @Published var meetingPortrait = false
    @Published var documentType: EnrollmentDocument = .passport {
        didSet {
            if oldValue != documentType { clearDocument(); meetingPortrait = false }
        }
    }
    private var noticeGeneration = UUID()
    var inputIssue: PassportAccessKey.Field? {
        PassportAccessKey.invalidField(documentNumber: documentNumber, birth: birth, expiry: expiry, document: documentType)
    }

    func retry() { failed = false; phase = 0; passportRead = false; status = ""; stepTitle = "Id-handling"; resetChoices() }
    private func resetChoices() { termsAccepted = false; review = nil; meetingPortrait = false }
    @Published var documentNumber = ""
    @Published var birth = ""
    @Published var expiry = ""
    @Published var status = ""
    @Published var busy = false
    @Published var cameraVisible = false
    @Published private(set) var readyForCamera = false
    private var cameraStart: CheckedContinuation<Void, Error>?
    let camera = CaptureCamera()
    private var task: Task<Void, Never>?
    private var reader: PassportReader?
    private let chipRelay = PassportChipRelay()

    func prepare(configuration: ServerConfiguration, credential: LocalCredential,
                 receipts: EnrollmentReceiptStore = EnrollmentReceiptStore()) {
        self.configuration = configuration; self.credential = credential
        self.receipts = receipts
        noticeGeneration = UUID(); notice = nil; noticeText = nil; loadingNotice = false; resetChoices()
        documentType = .passport; clearDocument()
        phase = 0; completed = false; failed = false; passportRead = false; stepTitle = "Id-handling"; status = ""
    }

    func loadNotice() async {
        guard !busy, !loadingNotice, let configuration else { return }
        let epoch = noticeGeneration
        loadingNotice = true; notice = nil; noticeText = nil; resetChoices()
        defer { if noticeGeneration == epoch { loadingNotice = false } }
        do {
            #if DEBUG && targetEnvironment(simulator)
            // The recovery preview represents an unavailable wallet service, including its notice endpoint.
            if ProcessInfo.processInfo.arguments.contains("--recovery-preview") { throw WalletError.unavailable }
            #endif
            let value = try await WalletAPI(configuration: configuration, requestTimeout: 10).post("/native/notice", body: [:], as: EnrollmentNotice.self)
            try Task.checkCancellation()
            // A legacy enrolment endpoint cannot offer the signed manual route.
            // Stop before displaying its terms or collecting data.
            guard value.manualReviewAvailable == true else { throw WalletError.registrationPaused }
            let text = try value.text(at: Date())
            guard noticeGeneration == epoch else { return }
            notice = value; noticeText = text; status = ""
        } catch {
            guard noticeGeneration == epoch else { return }
            status = (error as? WalletError)?.localizedDescription ?? "Informationen inför registrering kunde inte hämtas. Försök igen innan du lämnar uppgifter."
        }
    }

    #if DEBUG && targetEnvironment(simulator)
    func setPreviewNotice(_ value: EnrollmentNotice) throws {
        noticeText = try value.text(at: Date()); notice = value
    }
    #endif

    static func chipPayload(_ document: [String: Any], meetingPortrait: Bool, documentType: EnrollmentDocument = .passport) throws -> Data {
        var fields = document
        fields["meetingPortrait"] = documentType == .passport && meetingPortrait ? true : nil
        return try JSONSerialization.data(withJSONObject: fields, options: [.sortedKeys])
    }

    func start() {
        guard !busy else { return }
        guard let notice, let review, let acceptance = try? notice.acceptance(terms: termsAccepted, review: review) else {
            status = "Läs den aktuella informationen och gör båda valen innan du fortsätter."; return
        }
        let selected = documentType
        let documentExpiry = expiry
        let saveOriginal = review == .automatic && selected == .passport && meetingPortrait && notice.meetingPortraitAvailable == true
        meetingPortrait = false
        busy = true; failed = false; passportRead = false
        task = Task {
            defer { busy = false; cameraVisible = false; readyForCamera = false; camera.stop(); reader = nil; clearDocument(); failed = !completed && !Task.isCancelled }
            do {
                guard let configuration, let credential else { throw FlowError.rejected }
                let api = WalletAPI(configuration: configuration)
                var activeChip: [String: Any]?
                defer {
                    if let activeChip { Task { _ = try? await api.postObject("/native/cancel", body: activeChip) } }
                }
                phase = 1
                let key = try PassportAccessKey.encode(documentNumber: documentNumber, birth: birth, expiry: documentExpiry, document: selected)
                let service = DCAppAttestService.shared
                guard service.isSupported else { throw FlowError.rejected }
                stepTitle = "Ansluter säkert"
                status = "Kontrollerar anslutningen och appen."
                let start = try await api.postObject("/native/start", body: [:])
                try Task.checkCancellation()
                guard let id = start["id"] as? String, let challenge = start["challenge"] as? String else { throw FlowError.rejected }
                let keyID = try await service.generateKey()
                try Task.checkCancellation()
                let attestation = try await service.attestKey(keyID, clientDataHash: Data(SHA256.hash(data: Data(challenge.utf8))))
                try Task.checkCancellation()
                let registered = try await api.postObject("/native/attest", body: ["id": id, "keyId": keyID, "attestation": attestation.base64EncodedString()])
                guard let initialNonce = registered["nonce"] as? String else { throw FlowError.rejected }
                let receiptID = (UUID().uuidString + UUID().uuidString).replacingOccurrences(of: "-", with: "").lowercased()
                let choice: [String: Any] = ["id": id, "nonce": initialNonce, "receipt": receiptID,
                    "devicePublicKey": credential.publicKey.base64EncodedString(), "acceptance": acceptance]
                let choiceBytes = try JSONSerialization.data(withJSONObject: choice, options: [.sortedKeys])
                let choiceAssertion = try await service.generateAssertion(keyID, clientDataHash: Data(SHA256.hash(data: choiceBytes)))
                let deviceProof = try SecureVault().sign(choiceBytes, credential: credential, context: LAContext())
                try Task.checkCancellation()
                // Persist the reference BEFORE transmission so an uncertain reply
                // does not lose the holder's ability to request withdrawal.
                var receipt = EnrollmentReceipt(id: receiptID, credentialId: credential.id,
                    origin: configuration.origin, notice: notice, state: .submitted, review: review)
                try receipts.save(receipt)
                let accepted = try await api.postObject("/native/consent", body: ["id":id,
                    "payload":choiceBytes.base64EncodedString(), "assertion":choiceAssertion.base64EncodedString(),
                    "deviceProof":deviceProof.base64EncodedString()])
                guard accepted["id"] as? String == id, accepted["receipt"] as? String == receiptID,
                      let nonce = accepted["nonce"] as? String else { throw FlowError.rejected }
                receipt.state = .recorded; try receipts.save(receipt)
                try Task.checkCancellation()
                stepTitle = "Läser chipet"
                status = "Lägg \(selected.noun) plant och håll telefonens överkant stilla mot det tills läsningen är klar."
                let passportReader = PassportReader(); reader = passportReader
                let passport = try await passportReader.readPassport(mrzKey: key, tags: [.DG1, .DG2, .DG14, .SOD], skipCA: true, skipPACE: false, customDisplayMessage: { message in
                    switch message {
                    case .requestPresentPassport: return "Håll telefonens överkant mot \(selected.noun)."
                    case .authenticatingWithPassport: return "Chipet hittat. Håll telefonen stilla medan chipet öppnas."
                    case .readingDataGroupProgress(_, let progress): return "Läser chipet: \(progress) % av aktuell del. Håll kvar telefonen."
                    case .successfulRead: return "Chipet är läst. Nästa steg är serverns säkerhetskontroll."
                    case .error: return "Kontakten med \(selected.noun) misslyckades. Håll telefonen stilla och försök igen."
                    case .activeAuthentication: return "Kontrollerar chipet. Håll kvar telefonen."
                    }
                })
                try Task.checkCancellation()
                clearDocument()
                guard selected.matchesChip(mrz: passport.passportMRZ, accessKey: key) else {
                    status = "Chipet stämmer inte med ditt val eller de angivna uppgifterna. Kontrollera vilken id-handling du använder och försök igen."
                    return
                }
                passportRead = true
                guard let sod = passport.dataGroupsRead[.SOD]?.data,
                      let dg1 = passport.dataGroupsRead[.DG1]?.data,
                      let dg2 = passport.dataGroupsRead[.DG2]?.data,
                      let dg14 = passport.dataGroupsRead[.DG14]?.data else { throw FlowError.rejected }
                let document: [String: Any] = ["id": id, "nonce": nonce, "sod": Data(sod).base64EncodedString(),
                    "dg1": Data(dg1).base64EncodedString(), "dg2": Data(dg2).base64EncodedString(),
                    "dg14": Data(dg14).base64EncodedString(), "devicePublicKey": credential.publicKey.base64EncodedString()]
                let documentBytes = try Self.chipPayload(document, meetingPortrait: saveOriginal, documentType: selected)
                let documentAssertion = try await service.generateAssertion(keyID, clientDataHash: Data(SHA256.hash(data: documentBytes)))
                try Task.checkCancellation()
                stepTitle = "Kontrollerar att \(selected.noun) är äkta"
                status = "Servern kontrollerar signaturen och uppgifterna innan nästa chipläsning."
                let chipStart = try await api.postObject("/native/chip/start", body: ["id": id,
                    "payload": documentBytes.base64EncodedString(), "assertion": documentAssertion.base64EncodedString()])
                guard chipStart["id"] as? String == id, let chipToken = chipStart["chipToken"] as? String else { throw FlowError.rejected }
                activeChip = ["id": id, "chipToken": chipToken]
                try Task.checkCancellation()
                stepTitle = "Säkerhetskontroll av chipet"
                status = "Håll telefonen mot \(selected.noun) igen. Behåll kontakten tills säkerhetskontrollen är klar."
                let chipResult = try await chipRelay.authenticate(api: api, initial: chipStart, document: selected)
                try Task.checkCancellation()
                let plan = try ChipCapturePlan(chipResult, expectedID: id, review: review)
                phase = 2
                stepTitle = review == .manual ? "Foton för manuell granskning" : "Ansiktskontroll"
                status = "Båda chipkontrollerna är klara. Lägg undan \(selected.noun) och håll telefonen framför ansiktet."
                try await waitForCameraStart()
                try Task.checkCancellation()
                status = ""
                cameraVisible = true
                let frames = try await camera.capture(sequence: plan.poses, review: review)
                cameraVisible = false
                try Task.checkCancellation()
                let bytes = try plan.finishBytes(frames: frames)
                let assertion = try await service.generateAssertion(keyID, clientDataHash: Data(SHA256.hash(data: bytes)))
                try Task.checkCancellation()
                stepTitle = "Kontrollerar dina uppgifter"
                status = review == .manual ? "Skickar din ansökan för manuell granskning." : "Bilderna är tagna. Vänta medan servern slutför kontrollen."
                let result = try await api.postObject("/native/finish", body: ["id": id,"payload":bytes.base64EncodedString(),"assertion":assertion.base64EncodedString()])
                activeChip = nil
                try Task.checkCancellation()
                if review == .automatic, result["checksPassed"] as? Bool == false, let remaining = result["attemptsRemaining"] as? Int, (0...5).contains(remaining) {
                    // Only a count, never scores: the server does not reveal how close a failed attempt was.
                    stepTitle = "Ansiktskontrollen godkändes inte"
                    status = remaining > 0
                        ? "Bilderna kunde inte bekräfta att det är du på fotot i chipet. Följ vridningarna i den ordning appen visar, i jämnt ljus och utan glasögon eller mössa. Du har \(remaining) försök kvar just nu."
                        : WalletError.attemptLimit.localizedDescription
                    return
                }
                let state = try CredentialState.registrationResult(result, credentialID: credential.id, documentExpiry: documentExpiry, review: review)
                phase = 3; completed = true; stepTitle = state == .active ? "Ditt ID är klart" : "Ansökan är mottagen"
                status = state.guidance
            } catch is CancellationError { status = "Registreringen avbröts." }
            catch WalletError.cameraImageRejected(let frame) { status = WalletError.cameraImageRejected(frame).localizedDescription }
            catch WalletError.attemptLimit { status = WalletError.attemptLimit.localizedDescription }
            catch WalletError.registrationPaused { status = WalletError.registrationPaused.localizedDescription }
            catch WalletError.overloaded { status = WalletError.overloaded.localizedDescription }
            catch is URLError { status = "Anslutningen bröts. Gå till Mitt ID och uppdatera status innan du försöker igen." }
            catch let error as CaptureCamera.CaptureError { status = error.localizedDescription }
            catch {
                status = passportRead && phase == 1
                    ? "Chipet lästes men säkerhetskontrollen avbröts. Håll telefonen stilla mot handlingen under båda läsningarna och försök igen."
                    : "Kontrollen kunde inte slutföras. Hämta ID-status under Inställningar innan du försöker igen."
            }
        }
    }
    func cancel() { task?.cancel(); noticeGeneration = UUID(); notice = nil; noticeText = nil; loadingNotice = false; resetChoices(); let pending = cameraStart; cameraStart = nil; readyForCamera = false; pending?.resume(throwing: CancellationError()); chipRelay.cancel(); camera.stop(); clearDocument(); configuration = nil; credential = nil }
    func startCamera() {
        let pending = cameraStart; cameraStart = nil; readyForCamera = false
        pending?.resume()
    }
    private func waitForCameraStart() async throws {
        try await withTaskCancellationHandler(operation: {
            try Task.checkCancellation()
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                cameraStart = continuation; readyForCamera = true
            }
            try Task.checkCancellation()
        }, onCancel: { Task { @MainActor in
            let pending = self.cameraStart; self.cameraStart = nil; self.readyForCamera = false
            pending?.resume(throwing: CancellationError())
        } })
    }
    private func clearDocument() { documentNumber = ""; birth = ""; expiry = "" }
    enum FlowError: Error { case rejected }
}
