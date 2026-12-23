import SwiftUI
import AVFoundation
import Combine

struct QRScanView: View {
    let selected: (URL) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @StateObject private var reader = RequestQRReader()

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    Text("Rikta kameran mot QR-koden på sidan där du vill logga in eller skriva under.")
                        .font(.headline)
                    if reader.failed {
                        Image(systemName: "camera.fill").font(.largeTitle).accessibilityHidden(true)
                    } else {
                        RequestCameraPreview(session: reader.session)
                            .aspectRatio(3.0 / 4, contentMode: .fit).frame(maxHeight: 350)
                            .background(Color.black).clipShape(RoundedRectangle(cornerRadius: 24))
                            .opacity(phase == .active ? 1 : 0).accessibilityHidden(true)
                    }
                    if !reader.message.isEmpty {
                        Text(reader.message).font(.subheadline).accessibilityIdentifier("scanner.message")
                    }
                    Text("Skanna bara om du själv har startat ärendet. Du får se vem som frågar och ta ställning innan du godkänner.")
                        .font(.subheadline).foregroundStyle(Palette.muted)
                    Text("Har du en länk från tjänsten? Stäng kameran och välj Öppna en länk i stället under Legitimera.")
                        .font(.footnote).foregroundStyle(Palette.muted)
                }.multilineTextAlignment(.center).padding(24)
            }
            .tjippScreen().navigationTitle("Skanna QR-kod").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Avbryt") { cancel() }.accessibilityIdentifier("scanner.cancel")
                }
            }
        }
        .task(id: phase) { if phase == .active { await reader.start(selected: selected) } }
        .onChange(of: phase) { phase in
            // The camera permission alert makes the scene inactive before capture starts.
            if phase == .background || (phase == .inactive && reader.isReading) { cancel() }
        }
        .onDisappear { reader.stop() }
        .onReceive(NotificationCenter.default.publisher(for: AVCaptureSession.runtimeErrorNotification, object: reader.session)
            .merge(with: NotificationCenter.default.publisher(for: AVCaptureSession.wasInterruptedNotification, object: reader.session))
            .receive(on: DispatchQueue.main)) { _ in
                reader.fail("Kameran avbröts. Stäng och öppna skannern igen.")
            }
        .onChange(of: reader.message) { message in
            if !message.isEmpty && UIAccessibility.isVoiceOverRunning {
                UIAccessibility.post(notification: .announcement, argument: message)
            }
        }
    }

    private func cancel() {
        reader.stop()
        dismiss()
    }
}

// The shared face camera preview mirrors the image. Keep the rear camera
// unmirrored and show the whole frame that is being searched for QR codes.
private struct RequestCameraPreview: UIViewRepresentable {
    let session: AVCaptureSession
    func makeUIView(context: Context) -> PreviewView {
        let view = PreviewView()
        view.preview.videoGravity = .resizeAspect
        view.preview.session = session
        return view
    }
    func updateUIView(_ uiView: PreviewView, context: Context) {}
}

// The AVFoundation delegate is registered on .main below. Swift checks that
// isolation at runtime for this Objective-C protocol. All UI state stays here.
@MainActor private final class RequestQRReader: NSObject, ObservableObject, @preconcurrency AVCaptureMetadataOutputObjectsDelegate {
    private let camera = RequestCameraSession()
    var session: AVCaptureSession { camera.session }
    @Published private(set) var message = ""
    @Published private(set) var failed = false
    private var selected: ((URL) -> Void)?
    var isReading: Bool { selected != nil }

    func start(selected: @escaping (URL) -> Void) async {
        guard !isReading, !camera.stopped, !Task.isCancelled else { return }
        guard AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back) != nil else {
            fail("Den bakre kameran är inte tillgänglig.")
            return
        }
        if AVCaptureDevice.authorizationStatus(for: .video) == .notDetermined {
            _ = await AVCaptureDevice.requestAccess(for: .video)
        }
        guard !Task.isCancelled, !camera.stopped, !isReading else { return }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: break
        case .denied:
            fail("Tillåt Tjipp att använda kameran i din iPhones inställningar och försök igen.")
            return
        default:
            fail("Kameran är inte tillgänglig på den här telefonen.")
            return
        }
        self.selected = selected
        camera.start(delegate: self)
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
        guard let selected else { return }
        if objects.isEmpty {
            if !message.isEmpty { message = "" }
            return
        }
        guard objects.count == 1 else {
            let hint = "Visa bara en QR-kod åt gången."
            if message != hint { message = hint }
            return
        }
        guard let code = objects.first as? AVMetadataMachineReadableCodeObject, code.type == .qr,
              let text = code.stringValue, let url = RequestLink.url(from: text) else {
            let hint = "Den här koden går inte att använda. Skanna tjänstens QR-kod för Tjipp."
            if message != hint { message = hint }
            return
        }
        stop()
        selected(url)
    }

    func fail(_ reason: String) {
        guard !camera.stopped else { return }
        stop()
        failed = true
        message = reason
    }

    func stop() {
        selected = nil
        camera.stop()
    }
}

// AVCaptureSession has a blocking start/stop API. The preview only attaches
// the session. All changes to the capture graph and running state happen on
// one serial queue. Cancellation is the only mutable state shared across queues.
private final class RequestCameraSession: @unchecked Sendable {
    let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "se.openid.qr")
    private let lock = NSLock()
    private var cancelled = false
    var stopped: Bool { lock.withLock { cancelled } }

    func start(delegate: RequestQRReader) {
        queue.async {
            guard !self.stopped else { return }
            do {
                try self.configure(delegate: delegate)
                guard !self.stopped else { return }
                self.session.startRunning()
                guard self.session.isRunning else { throw WalletError.unavailable }
            } catch {
                DispatchQueue.main.async { delegate.fail("Kameran kunde inte starta. Stäng skannern och försök igen.") }
            }
        }
    }

    private func configure(delegate: RequestQRReader) throws {
        dispatchPrecondition(condition: .onQueue(queue))
        guard let camera = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back) else {
            throw WalletError.unavailable
        }
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        let input = try AVCaptureDeviceInput(device: camera)
        guard session.canAddInput(input) else { throw WalletError.unavailable }
        session.addInput(input)
        let output = AVCaptureMetadataOutput()
        guard session.canAddOutput(output) else { throw WalletError.unavailable }
        session.addOutput(output)
        guard output.availableMetadataObjectTypes.contains(.qr) else { throw WalletError.unavailable }
        output.metadataObjectTypes = [.qr]
        output.setMetadataObjectsDelegate(delegate, queue: .main)
    }

    func stop() {
        guard lock.withLock({
            if cancelled { return false }
            cancelled = true
            return true
        }) else { return }
        queue.async { [self] in
            for case let output as AVCaptureMetadataOutput in session.outputs {
                output.setMetadataObjectsDelegate(nil, queue: nil)
            }
            session.stopRunning()
        }
    }
}
