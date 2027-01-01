import SwiftUI

struct EnrollmentNoticeView: View {
    let notice: EnrollmentText
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Innan du registrerar dig").font(.title3.weight(.semibold))
            Text("Ansvarig: \(notice.controller)")
            Text("Kontakt: \(notice.contact)").textSelection(.enabled)
            Text("Version: \(notice.version)").font(.caption)
            DisclosureGroup("Användarvillkor") { Text(notice.terms).textSelection(.enabled).padding(.top, 8) }
            DisclosureGroup("Så behandlas dina personuppgifter") { Text(notice.privacy).textSelection(.enabled).padding(.top, 8) }
            Text("Biometrisk identitetskontroll").font(.headline)
            Text(notice.biometrics).textSelection(.enabled)
            Text("Återkalla samtycket").font(.headline)
            Text(notice.withdrawal).textSelection(.enabled)
        }.font(.subheadline)
    }
}

struct EnrollmentReceiptsView: View {
    @EnvironmentObject var model: WalletModel
    @Environment(\.dismiss) private var dismiss
    @State private var receipts: [EnrollmentReceipt] = []
    @State private var issue: String?
    @State private var selected: EnrollmentReceipt?

    private func reload() {
        receipts = []; selected = nil; issue = nil
        do {
            guard model.unlocked, model.credential != nil, let origin = model.configuration?.origin else { return }
            let values = try model.enrollmentReceipts()
            guard values.allSatisfy({ $0.origin == origin }) else { throw WalletError.rejected }
            receipts = values.reversed()
        } catch { issue = "Kvittona kunde inte läsas från telefonen." }
    }

    var body: some View {
        TjippPage(title: "Dina samtycken") {
            TjippSection {
                Text("Du kan återkalla ditt samtycke till automatisk analys eller avbryta en väntande manuell granskning. När återkallelsen har bekräftats kan kvittot inte längre användas för registrering. Om en originalbild för id-kontroller på plats är kopplad till kvittot raderas den också. Redan utförd behandling kan inte göras ogjord.")
                if model.ownerPilotEnrolled {
                    Text("Om du återkallar samtycket spärras även ditt tidigare visningskort permanent. Den ursprungliga registreringen finns kvar.")
                } else {
                    Text("Ditt ID spärras separat under Inställningar.")
                }
                Text("För radering, andra rättigheter eller förlorad telefon använder du kontakten i informationen nedan. Återkallelse kräver att registreringsservern är tillgänglig.")
            }
            if receipts.isEmpty {
                Text("Inga versionsbundna kvitton finns för den här nyckeln på telefonen. Äldre registreringar behöver kontrolleras separat.")
            }
            ForEach(model.unlocked ? receipts : []) { receipt in
                TjippSection {
                    Text(receipt.method.description).font(.headline)
                    if let text = try? receipt.notice.text() { EnrollmentNoticeView(notice: text) }
                    Text(receipt.state == .withdrawn ? "Återkallelsen är bekräftad" : receipt.state == .recorded ? "Valet är registrerat" : "Serverns mottagande är inte bekräftat")
                        .font(.headline)
                    Text("Kvitto: \(receipt.id)").font(.caption.monospaced()).textSelection(.enabled)
                    if let data = try? JSONEncoder().encode(receipt), let copy = String(data: data, encoding: .utf8) {
                        ShareLink("Spara en kopia av kvittot", item: copy)
                    }
                    if receipt.state != .withdrawn && (receipt.method == .automatic || model.credentialState == .pending || model.credentialState == nil) {
                        Button(receipt.method == .manual ? "Avbryt manuell granskning" : "Återkalla biometriskt samtycke", role: .destructive) { selected = receipt }
                            .disabled(model.busy)
                    }
                }
            }
            if let message = model.statusMessage { Text(message) }
            if let error = model.error { Text(error) }
            if let issue { Text(issue) }
        }.navigationTitle("Dina samtycken")
            .task { reload() }
            .onChange(of: model.unlocked) { unlocked in
                if !unlocked { receipts = []; selected = nil; issue = nil; dismiss() }
            }
            .onChange(of: model.busy) { busy in if !busy { reload() } }
            .confirmationDialog(selected?.method == .manual ? "Avbryt manuell granskning?" : "Återkalla detta samtycke?", isPresented: Binding(
                get: { selected != nil }, set: { if !$0 { selected = nil } }), titleVisibility: .visible) {
                if let selected { Button(selected.method == .manual ? "Avbryt granskningen" : "Återkalla samtycket", role: .destructive) { model.withdrawEnrollmentConsent(selected.id) } }
            } message: {
                Text(model.ownerPilotEnrolled
                     ? "Ditt tidigare visningskort spärras permanent. Registrering med kvittot stoppas och en eventuell originalbild för id-kontroller kopplad till kvittot raderas. Den ursprungliga registreringen och övriga profiluppgifter finns kvar."
                     : "Pågående registrering med kvittot stoppas. En eventuell originalbild för id-kontroller på plats kopplad till kvittot raderas. Ditt ID och övriga profiluppgifter finns kvar.")
            }
    }
}
