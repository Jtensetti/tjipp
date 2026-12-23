import SwiftUI

struct PilotTermsView: View {
    var body: some View {
        TjippPage(title: "Användarvillkor") {
            Text("Tjipp får användas för att prova inloggning och underskrift hos anslutna testtjänster. Digg har inte godkänt Tjipp som e-legitimation.")
            PilotNoticeSection(document: .terms)
            TjippSection("När du registrerar dig") {
                Text("Använd din egen iPhone och ditt eget giltiga pass eller nationella id-kort från Polisen. Du behöver internet, NFC och kamera.")
                Text("Du godkänner villkoren och tar separat ställning till ansiktskontrollen. Kontrollen krävs för registrering. Du kan avbryta innan du lämnar ditt samtycke.")
                Text("När ditt ID är aktivt kan du logga in och skriva under. Ett privat visningskort kan bara användas på plats. Det ersätter inte en fysisk legitimation.")
            }
            TjippSection("Innan du godkänner") {
                Text("Skanna bara QR-koden på sidan där du själv har startat ärendet. Att skanna öppnar en begäran och innebär inget godkännande. Avbryt om någon ber dig logga in åt dem eller skanna en kod de har skickat.")
                Text("Läs vem som frågar, vad du ska göra och vilka uppgifter du delar. Jämför kontrollkoden på båda skärmarna. Läs hela texten om du ska skriva under. Avböj om något är oklart, även om koden stämmer.")
                Text("Använd bara testuppgifter i texten du skriver under. Tjänsten du går till har egna villkor.")
            }
            TjippSection("Skydda ditt ID") {
                Text("Låt ingen annan använda ditt ID. Håll telefonens kod och din säkerhetskod för Tjipp hemliga. Om du får en spärrkod, spara den på en säker plats utanför telefonen.")
                Text("Spärra genast ditt ID om du förlorat telefonen eller misstänker att någon annan kan använda det. Välj spärr under Inställningar. Har du ett visningskort kan du spärra enbart kortet eller både kortet och ditt ID. Kontrollera att varje spärr har bekräftats. Saknar du telefonen kan du använda din sparade spärrkod på spärrsidan eller kontakta den ansvariga som anges vid registreringen.")
            }
            TjippSection("Om du vill sluta") {
                Text("Spärra ditt ID och kontrollera att spärren har bekräftats. Den är permanent. Du kan därefter ta bort nyckeln från telefonen. Spara först de kvitton du vill behålla.")
                Text("Att avinstallera appen spärrar inte ditt ID. Kontakta den ansvariga som anges vid registreringen om du vill begära att uppgifter på servern raderas.")
            }
        }.navigationTitle("Användarvillkor").navigationBarTitleDisplayMode(.inline)
    }
}

struct PilotPrivacyView: View {
    var body: some View {
        TjippPage(title: "Integritetspolicy") {
            Text("Så använder Tjipp dina uppgifter när du registrerar dig, legitimerar dig och skriver under.")
            PilotNoticeSection(document: .privacy)
            TjippSection("När du registrerar dig") {
                Text("Tjipp använder Apples tjänst App Attest för att kontrollera appen. Sedan skickar telefonen uppgifter och foto från chipet till Tjipps server.")
                Text("Servern kontrollerar handlingen och jämför fotot med tre bilder som appen tar av dig. Den kontrollerar också hur du vrider huvudet. Om kontrollen misslyckas avbryts registreringen.")
                Text("Kamerabilderna och de ansiktsmått som räknas fram sparas inte i registret. Fotot från ett nationellt id-kort används bara för kontrollen. Med pass sparas en liten profilbild.")
            }
            TjippSection("Vad sparas på servern?") {
                Text("För att känna igen dig sparar tjänsten en krypterad profil med namn, födelsedatum, nationalitet, utfärdarland och sista giltighetsdag. Personnummer kan ingå om det finns i chipet. Dokumentnumret används för att känna igen samma handling utan att spara själva numret i profilen.")
                Text("För att kontrollera ditt ID och kunna utreda fel sparas också telefonens publika nyckel, ID-status, försök och händelser. En begäran kan innehålla texten du ska skriva under. Ett kvitto på dina val kan finnas kvar även om registreringen avbröts.")
            }
            TjippSection("Vad sparas på telefonen?") {
                Text("Din privata nyckel är bunden till din iPhone. Telefonens nyckelring skyddar uppgifterna om din anslutning, dina kvitton och en eventuell spärrkod.")
                Text("Väljer du ett tilltalsnamn sparas valet i telefonens nyckelring. Det gäller hälsningen och kortets framsida. Du kan ta bort valet under Inställningar → Tilltalsnamn → Hela namnet.")
                Text("Du bekräftar med Face ID, Touch ID eller telefonens kod. Om en tjänst kräver Tjipps sexsiffriga säkerhetskod skickas den krypterat till servern för kontroll. Servern sparar ett kontrollvärde för koden.")
            }
            TjippSection("När du skannar en kod") {
                Text("Telefonen läser QR-koden och använder den för att hämta en begäran från servern. Kamerabilden stannar i telefonen. Du godkänner ingenting genom att skanna.")
                Text("Efter ditt godkännande kan testtjänsten få en identifierare, namn, födelsedatum och en liten passbild. Vissa testtjänster i Sweden Connect kan få ditt personnummer. Läs också mottagarens information om hur uppgifterna används.")
            }
            TjippSection("När du visar din egen kod") {
                Text("Om din anslutning erbjuder ID på plats kan du välja att spara passets originalbild krypterad. Då kan du visa din egen QR-kod via texten på ID-kortet. Koden gäller en kort stund och innehåller varken namn eller foto. Kontrollanten får dem först om du godkänner delningen.")
                Text("Du kan radera originalbilden under Inställningar → Personuppgifter. Den lilla profilbilden finns kvar. Registrerar du dig med nationellt id-kort sparas ingen profilbild och du kan inte visa en egen kod.")
            }
            TjippSection("Privat visningskort") {
                Text("När du låser upp Tjipp hämtas ID-status. Om du har aktiverat ett visningskort sparas ditt namn och en liten passbild i telefonens nyckelring. En separat tjänst hos AWS hanterar en nyckelreferens, kortets status, tidpunkter och kortlivade koder.")
                Text("När du vänder kortet får du en ny QR-kod. Den gäller i högst 90 sekunder. Den som skannar kan kontrollera status och jämföra sex siffror med dig. Varken namn eller foto skickas till den andra telefonen.")
                Text("Om du spärrar enbart visningskortet raderas kortets lokala kopia av namn och foto. Din registrering finns kvar.")
            }
            TjippSection("Om du ångrar dig") {
                Text("Du kan när som helst återkalla ditt samtycke till ansiktskontrollen under Inställningar → Personuppgifter → Dina samtycken. Om du saknar telefonen eller inte får en bekräftelse, kontakta den ansvariga som anges vid registreringen.")
                Text("När servern har bekräftat återkallelsen kan registreringen med det kvittot inte slutföras. En eventuell originalbild kopplad till kvittot raderas också.")
                Text("Återkallelsen påverkar inte tidigare behandling. Appen spärrar även ett privat visningskort i samband med återkallelsen. Kontrollera att spärren har bekräftats. Ditt ordinarie ID spärrar du separat.")
            }
            TjippSection("Dina rättigheter") {
                Text("Kontakta den ansvariga som anges vid registreringen om du vill få en kopia av dina uppgifter eller rätta ett fel. Du kan i vissa fall få uppgifter raderade eller flyttade, begära att användningen begränsas eller invända mot den.")
                Text("En spärr eller borttagen nyckel raderar inte automatiskt alla uppgifter på servern. Be den ansvariga som anges vid registreringen förklara hur länge uppgifter, kvitton och säkerhetskopior finns kvar om det är oklart.")
                Text("Du kan lämna klagomål till Integritetsskyddsmyndigheten (IMY).")
                if let url = URL(string: "https://www.imy.se/") {
                    Link("Besök IMY", destination: url)
                }
            }
        }.navigationTitle("Integritet").navigationBarTitleDisplayMode(.inline)
    }
}

// These summaries never replace the versioned text used for enrollment. A receipt
// can belong to an unfinished attempt, so never select one as the active policy.
private struct PilotNoticeSection: View {
    enum Document { case terms, privacy }
    let document: Document
    @EnvironmentObject private var model: WalletModel

    var body: some View {
        TjippSection("Din registrering") {
            if document == .terms {
                Text("Det här är en sammanfattning. De fullständiga villkoren och kontaktuppgifterna visas före registreringen. På varje kvitto ser du den version som gällde när du gjorde dina val.")
            } else {
                Text("Före registreringen ska du få veta vem som ansvarar för dina uppgifter, vad de används till, vilken rättslig grund som gäller, vem som får dem och hur länge de sparas. Om något saknas, vänta med registreringen och fråga den som bjöd in dig.")
            }
            if model.unlocked, let credential = model.credential, let origin = model.configuration?.origin {
                PilotReceiptTexts(document: document, origin: origin)
                    .id(credential.id)
            } else if !model.unlocked {
                Text("Lås upp Tjipp för att se dina sparade kvitton.").font(.subheadline)
            }
        }
    }
}

// The parent removes this entire view and its state on lock or credential change.
private struct PilotReceiptTexts: View {
    let document: PilotNoticeSection.Document
    let origin: String
    @EnvironmentObject private var model: WalletModel
    @State private var receipts: [EnrollmentReceipt] = []
    @State private var issue: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            receiptTexts
            if let issue { Text(issue).font(.subheadline) }
            if !receipts.isEmpty {
                NavigationLink { EnrollmentReceiptsView() } label: {
                    TjippNavigationRow(title: "Dina samtycken", symbol: "doc.text")
                }
            }
        }.onAppear {
            do {
                let values = try model.enrollmentReceipts()
                guard values.allSatisfy({ $0.origin == origin }) else { throw WalletError.rejected }
                receipts = values.reversed()
                issue = receipts.isEmpty ? "Det finns inga sparade kvitton för det här ID:t på telefonen. Kontakta den som bjöd in dig om du behöver en tidigare version." : nil
            } catch {
                receipts = []
                issue = "Kvittona kunde inte läsas. Kontakta den som bjöd in dig."
            }
        }
    }

    @ViewBuilder private var receiptTexts: some View {
        ForEach(receipts) { receipt in
            if let notice = try? receipt.notice.text() {
                Divider()
                Text("Ansvarig vid registreringen").font(.subheadline.weight(.semibold))
                Text(verbatim: notice.controller).textSelection(.enabled)
                Text(verbatim: notice.contact).textSelection(.enabled)
                Text(status(receipt.state)).font(.subheadline)
                DisclosureGroup("Läs version \(notice.version)") {
                    VStack(alignment: .leading, spacing: 12) {
                        if document == .terms {
                            Text(verbatim: notice.terms)
                        } else {
                            Text(verbatim: notice.privacy)
                            Text("Biometrisk identitetskontroll").font(.headline)
                            Text(verbatim: notice.biometrics)
                            Text("Återkalla samtycket").font(.headline)
                            Text(verbatim: notice.withdrawal)
                        }
                    }.textSelection(.enabled).padding(.top, 8)
                }
            } else {
                Text("Texten i ett kvitto kunde inte verifieras. Kontakta den som bjöd in dig.")
            }
        }
    }

    private func status(_ state: EnrollmentReceipt.State) -> String {
        switch state {
        case .submitted: return "Servern har inte bekräftat mottagandet."
        case .recorded: return "Servern har registrerat dina val."
        case .withdrawn: return "Du har återkallat ditt biometriska samtycke."
        }
    }
}
