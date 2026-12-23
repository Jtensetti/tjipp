import SwiftUI

struct OwnerPilotActivation: View {
    @EnvironmentObject private var model: WalletModel
    @State private var review = false

    var body: some View {
        PrimaryButton(title: "Aktivera visningskort", symbol: "person.crop.rectangle") { review = true }
            .accessibilityIdentifier("pilot.start")
            .sheet(isPresented: $review) {
                NavigationStack {
                    TjippPage(title: "Visningskort") {
                        Text("Använd din tidigare passkontroll för att visa ditt ID på den här telefonen.")
                        TjippSection("ID på plats") {
                            Text("Ditt namn och din profilbild sparas i telefonens skyddade nyckelring. Den som skannar ser bara att ditt ID är aktivt och kan jämföra en kontrollkod.")
                            Text("Det här privata ID:t gäller tills du spärrar det. Det kan inte användas som godkänd e-legitimation, för inloggning eller för underskrift.")
                        }
                        Text("Tjipp sparar en nyckelreferens, status, tidpunkter och kortlivade koder i AWS. Din tidigare registrering ligger kvar.")
                            .font(.footnote).foregroundStyle(Palette.muted)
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

struct DeviceCardActions: View {
    @EnvironmentObject private var model: WalletModel
    var body: some View {
        if model.ownerPilotBlocked {
            Text("Visningskortet är dolt. Slutför spärren under Inställningar.")
        } else if model.currentOwnerCard == nil {
            Button("Hämta visningskort", action: model.refreshOwnerPilot)
                .buttonStyle(TjippSecondaryButtonStyle()).disabled(model.busy)
        }
        Button("Hämta ID-status", action: model.refresh)
            .buttonStyle(TjippSecondaryButtonStyle()).disabled(model.busy)
    }
}

struct OwnerPilotSettings: View {
    @EnvironmentObject private var model: WalletModel

    var body: some View {
        TjippSection("Visningskort") {
            if model.ownerPilotEnrolled {
                if model.ownerPilotBlocked {
                    Text("Visningskortet är dolt. Spärren behöver bekräftas.").font(.subheadline)
                }
                OwnerPilotRevoke()
            } else {
                Label("Ditt ID är spärrat", systemImage: "lock")
            }
        }
    }
}

private struct OwnerPilotRevoke: View {
    @EnvironmentObject private var model: WalletModel
    @State private var confirm = false

    var body: some View {
        Button(model.ownerPilotBlocked ? "Slutför spärren" : "Spärra visningskortet", role: .destructive) {
            confirm = true
        }.disabled(model.busy).accessibilityIdentifier("pilot.revoke")
            .confirmationDialog("Spärra visningskortet permanent?", isPresented: $confirm, titleVisibility: .visible) {
                Button("Spärra visningskortet", role: .destructive) { model.revokeOwnerPilot() }
            } message: {
                Text("Du kan inte aktivera kortet igen. Namnet och bilden på telefonen tas bort. Registreringen från passkontrollen ligger kvar.")
            }
    }
}
