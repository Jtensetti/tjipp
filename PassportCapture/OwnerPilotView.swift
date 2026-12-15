import SwiftUI

struct OwnerPilotActivation: View {
    @EnvironmentObject private var model: WalletModel
    @State private var review = false

    var body: some View {
        PrimaryButton(title: "Aktivera privat test-ID", symbol: "person.crop.rectangle") { review = true }
            .accessibilityIdentifier("pilot.start")
            .sheet(isPresented: $review) {
                NavigationStack {
                    TjippPage(title: "Privat test-ID") {
                        Text("Använd din tidigare passkontroll för att visa ett testkort på den här telefonen. Ditt ordinarie ID ändras inte.")
                        TjippSection("Bara för visning") {
                            Text("Kortet är ingen giltig legitimation. Du kan varken logga in eller skriva under med det.")
                            Text("Den som skannar QR-koden ser testets status och en kontrollkod. Namn och bild delas inte.")
                        }
                        TjippSection("Dina uppgifter") {
                            Text("Tjipp sparar ditt namn och passfoto i telefonens skyddade nyckelring. Pilottjänsten i AWS lagrar en nyckelreferens, status, tidpunkter och kortlivade koder.")
                            Text("Testkortet har inget fast slutdatum. Du kan spärra det permanent under Inställningar.")
                        }
                    }
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("Avbryt") { review = false } }
                    }
                    .safeAreaInset(edge: .bottom, spacing: 0) {
                        BottomActionBar {
                            PrimaryButton(title: "Aktivera på den här telefonen", symbol: "faceid") {
                                review = false
                                model.startOwnerPilot()
                            }.disabled(!model.canStartOwnerPilot).accessibilityIdentifier("pilot.confirm")
                        }
                    }
                }
            }
    }
}

struct OwnerPilotHome: View {
    @EnvironmentObject private var model: WalletModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var showCode = false
    @State private var revealRegular = false
    let openRegular: () -> Void

    var body: some View {
        if model.ownerPilotBlocked && model.ownerPilotEnrolled {
            TjippSection("Spärren behöver bekräftas") {
                Text("Kortet är dolt på telefonen. Slutför spärren när du har internetanslutning.")
                OwnerPilotRevoke()
            }
        } else {
            if model.ownerPilotBlocked {
                TjippSection("Privat test-ID spärrat") {
                    Text("Testkortet kan inte användas igen.")
                }
            } else if let display = model.ownerPilot {
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    let seconds = Int(ceil(display.expiresAt - context.date.timeIntervalSince1970))
                    if seconds > 0 {
                        VStack(spacing: 10) {
                            Button {
                                withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.32)) { showCode.toggle() }
                            } label: {
                                PilotCard(display: display, angle: showCode ? 180 : 0)
                            }
                            .buttonStyle(.plain)
                            .privacySensitive()
                            .disabled(model.busy)
                            .accessibilityIdentifier(showCode ? "pilot.back" : "pilot.front")
                            .accessibilityHint(showCode ? "Vänder tillbaka till ditt foto." : "Visar QR-koden för testet.")
                            Text("Visningen stängs om \(seconds) s")
                                .font(.footnote.monospacedDigit()).foregroundStyle(Palette.muted)
                                .frame(maxWidth: .infinity).accessibilityAddTraits(.updatesFrequently)
                        }
                    } else {
                        renew
                    }
                }
                .onDisappear { showCode = false }
                if showCode {
                    Text("Skanna med kameran på en annan telefon. Jämför de sex siffrorna på skärmarna. Bara testets status och kontrollkoden visas.")
                        .font(.subheadline).foregroundStyle(Palette.muted)
                }
            } else if !model.busy {
                renew
            }
            Button { revealRegular = true } label: {
                Label("Visa ordinarie ID", systemImage: "person.crop.rectangle")
            }.buttonStyle(TjippRowButtonStyle()).disabled(model.busy).accessibilityIdentifier("pilot.regular")
                .confirmationDialog("Visa ordinarie ID?", isPresented: $revealRegular, titleVisibility: .visible) {
                    Button("Visa mina uppgifter", action: openRegular)
                } message: {
                    Text("På nästa kort kan ditt födelsedatum och personnummer synas. Vänd skärmen mot dig först.")
                }
        }
        if model.busy { ProgressView("Kontrollerar test-ID…") }
        if !model.ownerPilotBlocked, let message = model.statusMessage {
            Text(message).font(.subheadline).foregroundStyle(Palette.muted).accessibilityIdentifier("home.statusMessage")
        }
    }

    private var renew: some View {
        TjippSection("Privat test-ID") {
            Text("För att visa kortet igen behöver Tjipp kontrollera att det inte är spärrat.")
            PrimaryButton(title: "Visa testkortet", symbol: "arrow.clockwise") {
                showCode = false
                model.refreshOwnerPilot()
            }.disabled(model.busy).accessibilityIdentifier("pilot.refresh")
        }
    }
}

private struct PilotCard: View, Animatable {
    @Environment(\.tjippTheme) private var theme
    let display: OwnerPilotDisplay
    var angle: Double
    var animatableData: Double {
        get { angle }
        set { angle = newValue }
    }
    private var back: Bool { angle >= 90 }

    var body: some View {
        VStack(spacing: 16) {
            HStack(spacing: 10) {
                TjippSymbol(size: 38)
                Text("Privat test-ID").font(.headline)
                Spacer(minLength: 0)
                Label("Aktivt", systemImage: "checkmark.circle.fill").font(.caption.weight(.semibold))
            }
            if back {
                MeetingQR(payload: display.qrPayload)
                    .id(display.qrPayload)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("QR-kod för teststatus")
                ControlCodeView(code: display.code)
            } else {
                if let data = Data(base64Encoded: display.portraitJpeg), let image = UIImage(data: data) {
                    Image(uiImage: image).resizable().scaledToFill()
                        .frame(width: 112, height: 112).clipShape(Circle())
                        .overlay { Circle().stroke(Palette.surface, lineWidth: 4) }.accessibilityLabel("Passfoto")
                }
                Text(verbatim: display.displayName).font(.title2.weight(.medium))
                    .fixedSize(horizontal: false, vertical: true)
            }
            Text("Ej giltig legitimation").font(.subheadline.weight(.semibold))
                .padding(.horizontal, 12).padding(.vertical, 7)
                .background(Palette.surface, in: RoundedRectangle(cornerRadius: 12))
            Divider()
            Label(back ? "Vänd tillbaka" : "Vänd för QR-kod", systemImage: back ? "arrow.uturn.backward" : "qrcode")
                .font(.subheadline.weight(.medium)).foregroundStyle(theme.accent)
        }
        .multilineTextAlignment(.center).foregroundStyle(Palette.ink)
        .padding(20).frame(maxWidth: .infinity).background(TjippCardBackground())
        .rotation3DEffect(.degrees(back ? angle - 180 : angle), axis: (x: 0, y: 1, z: 0), perspective: 0.55)
    }
}

struct OwnerPilotSettings: View {
    @EnvironmentObject private var model: WalletModel
    var body: some View {
        TjippSection("Privat test-ID") {
            Text(model.ownerPilotBlocked
                 ? "Spärren behöver bekräftas. Kortet är dolt på telefonen."
                 : "Testkortet visas under Mitt ID. Det går att spärra separat utan att ändra ditt ordinarie ID.")
                .font(.subheadline).foregroundStyle(Palette.muted)
            OwnerPilotRevoke()
        }
    }
}

private struct OwnerPilotRevoke: View {
    @EnvironmentObject private var model: WalletModel
    @State private var confirm = false

    var body: some View {
        Button(model.ownerPilotBlocked ? "Slutför spärren" : "Spärra privat test-ID", role: .destructive) {
            confirm = true
        }.disabled(model.busy).accessibilityIdentifier("pilot.revoke")
            .confirmationDialog("Spärra ditt privata test-ID permanent?", isPresented: $confirm, titleVisibility: .visible) {
                Button("Spärra testkortet", role: .destructive) { model.revokeOwnerPilot() }
            } message: {
                Text("Testkortet kan inte aktiveras igen. Namnet och bilden som sparats för visning tas bort från telefonen. Din ordinarie registrering finns kvar.")
            }
    }
}
