import CoreImage.CIFilterBuiltins
import SwiftUI

struct MeetingCard: View {
    @EnvironmentObject private var model: WalletModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var phase

    var body: some View {
        ZStack {
            if model.presentingMeeting {
                MeetingCardBack(session: model.snapshot?.meeting,
                                portrait: model.snapshot?.hasMeetingPortrait,
                                credentialExpires: model.snapshot?.expiresAt ?? 0,
                                busy: model.busy, sharing: model.sharingMeeting,
                                close: model.closeMeeting, check: model.checkMeeting,
                                share: model.shareMeeting)
                    .transition(turn)
                    .task(id: model.snapshot?.meeting?.id) {
                        while let session = model.snapshot?.meeting, session.request == nil,
                              session.expiresAt > Date().timeIntervalSince1970 {
                            do { try await Task.sleep(nanoseconds: 3_000_000_000) } catch { return }
                            if phase == .active, !Task.isCancelled { model.checkMeeting() }
                        }
                    }
            } else if model.canPresentMeeting {
                Button(action: model.openMeeting) { IdentityCard() }
                    .buttonStyle(.plain)
                    .disabled(model.busy)
                    .accessibilityHint("Vänder kortet för en frivillig id-kontroll på plats.")
                    .accessibilityIdentifier("meeting.open")
                    .transition(turn)
            } else {
                IdentityCard()
            }
        }
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.32), value: model.presentingMeeting)
    }

    private var turn: AnyTransition {
        guard !reduceMotion else { return .identity }
        let flat = CardAngle(degrees: 0)
        return .asymmetric(
            insertion: .modifier(active: CardAngle(degrees: -90), identity: flat)
                .animation(.easeOut(duration: 0.16).delay(0.16)),
            removal: .modifier(active: CardAngle(degrees: 90), identity: flat)
                .animation(.easeIn(duration: 0.16)))
    }
}

private struct CardAngle: ViewModifier {
    let degrees: Double
    func body(content: Content) -> some View {
        content.rotation3DEffect(.degrees(degrees), axis: (x: 0, y: 1, z: 0), perspective: 0.55)
    }
}

struct MeetingCardBack: View {
    let session: MeetingSession?
    let portrait: Bool?
    let credentialExpires: TimeInterval
    let busy: Bool
    let sharing: Bool
    let close: () -> Void
    let check: () -> Void
    let share: (WalletRequest) -> Void

    var body: some View {
        VStack(spacing: 16) {
            HStack {
                Text("ID på plats").font(.title2.bold())
                Spacer()
                Button(action: close) {
                    Image(systemName: "xmark.circle.fill").font(.title2)
                        .frame(width: 44, height: 44)
                }.accessibilityLabel("Stäng och vänd tillbaka")
                    .accessibilityIdentifier("meeting.close").disabled(sharing)
            }
            if portrait != true {
                Text(portrait == false
                     ? "Det här ID:t saknar en sparad originalbild. Du kan välja att spara bilden när du registrerar ett nytt ID."
                     : "Kontroll på plats är inte tillgänglig för det här ID:t.")
                Text("Använd fysisk legitimation. Du kan fortfarande logga in som vanligt.")
                    .font(.subheadline).foregroundStyle(Palette.mint)
            } else if let session {
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    let end = min(session.expiresAt, credentialExpires)
                    let remaining = Int(ceil(end - context.date.timeIntervalSince1970))
                    if remaining <= 0 {
                        Text(sharing ? "Inväntar svar…" : "Tiden har gått ut. Stäng och vänd kortet igen för en ny kontroll.")
                            .accessibilityIdentifier("meeting.expired")
                    } else {
                        if let request = session.request {
                            confirmation(request)
                        } else {
                            MeetingQR(payload: session.qrPayload)
                            Text("Låt kontrollanten skanna koden. Du väljer sedan om du vill dela namn och ansiktsbild.")
                                .font(.subheadline)
                            Button("Redan skannad? Uppdatera", action: check)
                                .frame(minHeight: 44).disabled(busy)
                                .accessibilityIdentifier("meeting.check")
                        }
                        Text("Giltig i \(remaining) sekunder till").font(.footnote.monospacedDigit())
                            .foregroundStyle(Palette.mint).accessibilityAddTraits(.updatesFrequently)
                    }
                }
            } else {
                ProgressView("Hämtar engångskod…").tint(Palette.mint).frame(minHeight: 160)
            }
        }
        .buttonStyle(.plain)
        .padding(22).foregroundStyle(.white).multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .background(LinearGradient(colors: [Palette.cardStart, Palette.cardEnd], startPoint: .topLeading,
                                   endPoint: .bottomTrailing), in: RoundedRectangle(cornerRadius: 25))
    }

    private func confirmation(_ request: WalletRequest) -> some View {
        VStack(spacing: 14) {
            Text("Mottagare").font(.subheadline).foregroundStyle(Palette.mint)
            Text(verbatim: request.relyingParty).font(.title2.bold()).fixedSize(horizontal: false, vertical: true)
            ControlCodeView(code: request.code)
            Text("Jämför koden med kontrollantens skärm. Avbryt om koden eller mottagaren inte stämmer.")
                .font(.subheadline)
            Button { share(request) } label: {
                Label("Dela namn och ansiktsbild", systemImage: "faceid")
                    .font(.headline).fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, minHeight: 44).padding(10)
                    .foregroundStyle(Palette.cardStart).background(Palette.mint, in: RoundedRectangle(cornerRadius: 16))
            }.disabled(busy).accessibilityIdentifier("meeting.share")
            Button("Avbryt", action: close).frame(minHeight: 44).disabled(sharing)
        }
    }
}

struct MeetingQR: View {
    let payload: String
    @State private var image: UIImage?
    @State private var failed = false

    var body: some View {
        Group {
            if let image {
                Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                    .frame(maxWidth: 226).padding(8).background(.white, in: RoundedRectangle(cornerRadius: 14))
                    .accessibilityLabel("QR-kod för kontroll på plats")
                    .accessibilityIdentifier("meeting.qr")
            } else if failed {
                Text("QR-koden kunde inte visas. Stäng kortet och försök igen.")
            } else {
                ProgressView().tint(Palette.mint)
            }
        }.task(id: payload) {
            image = Self.render(payload)
            failed = image == nil
        }
    }

    static func render(_ payload: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(payload.utf8)
        filter.correctionLevel = "M"
        guard let matrix = filter.outputImage else { return nil }
        let code = matrix.composited(over: CIImage(color: CIColor(red: 1, green: 1, blue: 1)))
            .cropped(to: matrix.extent.insetBy(dx: -4, dy: -4))
            .transformed(by: CGAffineTransform(scaleX: 10, y: 10))
        guard let pixels = CIContext(options: [.cacheIntermediates: false]).createCGImage(code, from: code.extent) else { return nil }
        return UIImage(cgImage: pixels)
    }
}
