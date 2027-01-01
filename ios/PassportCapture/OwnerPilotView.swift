import SwiftUI

struct OwnerPilotSettings: View {
    @EnvironmentObject private var model: WalletModel

    var body: some View {
        TjippSection("Visningskort") {
            if model.ownerPilotEnrolled {
                if model.ownerPilotBlocked {
                    Text("Visningskortet är dolt. Spärren behöver bekräftas.").font(.subheadline)
                } else {
                    Text("Spärra det tidigare visningskortet för att ta bort namn och foto från telefonen.").font(.subheadline)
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
        }.disabled(model.busy).accessibilityIdentifier("card.revoke")
            .confirmationDialog("Spärra visningskortet permanent?", isPresented: $confirm, titleVisibility: .visible) {
                Button("Spärra visningskortet", role: .destructive) { model.revokeOwnerPilot() }
            } message: {
                Text("Du kan inte aktivera kortet igen. Namnet och bilden på telefonen tas bort. Registreringen från passkontrollen ligger kvar.")
            }
    }
}
