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
                    if reader.failed {
                        Image(systemName: "camera.fill").font(.largeTitle).accessibilityHidden(true)
                    } else {
                        Color.black.aspectRatio(1, contentMode: .fit)
                            .overlay { RequestCameraPreview(reader: reader) }
                            .overlay {
                                ScanCorners().stroke(.white, style: StrokeStyle(lineWidth: 4, lineCap: .round))
                                    .shadow(color: .black.opacity(0.7), radius: 2)
                            }
                            .clipShape(RoundedRectangle(cornerRadius: 24))
                            .opacity(phase == .active ? 1 : 0).accessibilityHidden(true)
                    }
                    if !reader.message.isEmpty {
                        Text(reader.message).font(.headline).accessibilityIdentifier("scanner.message")
                    } else {
                        Text("Håll QR-koden inom ramen.").font(.headline)
                    }
                    if !reader.failed {
                        Text("Skanna bara om du själv har startat ärendet.")
                            .font(.subheadline).foregroundStyle(Palette.muted)
                    }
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

// Use the very same target in the view and for converted metadata bounds.
// The camera can detect a code in the portion cropped out by aspect fill.
enum RequestScanTarget {
    static func frame(in bounds: CGRect) -> CGRect {
        let side = min(bounds.width, bounds.height) * 0.78
        return CGRect(x: bounds.midX - side / 2, y: bounds.midY - side / 2, width: side, height: side)
    }

    static func contains(_ code: CGRect, in bounds: CGRect) -> Bool {
        !bounds.isEmpty && !code.isEmpty && frame(in: bounds).contains(code)
    }
}

private struct ScanCorners: Shape {
    func path(in rect: CGRect) -> Path {
        let target = RequestScanTarget.frame(in: rect)
        let arm = target.width * 0.17
        var path = Path()
        for dx in [CGFloat(-1), CGFloat(1)] {
            for dy in [CGFloat(-1), CGFloat(1)] {
                let x = target.midX + dx * target.width / 2
                let y = target.midY + dy * target.height / 2
                path.move(to: CGPoint(x: x - dx * arm, y: y))
                path.addArc(tangent1End: CGPoint(x: x, y: y),
                            tangent2End: CGPoint(x: x, y: y - dy * arm), radius: arm / 2)
                path.addLine(to: CGPoint(x: x, y: y - dy * arm))
            }
        }
        return path
    }
}

private struct RequestCameraPreview: UIViewRepresentable {
    let reader: RequestQRReader
    func makeUIView(context: Context) -> PreviewView {
        let view = PreviewView()
        view.preview.videoGravity = .resizeAspectFill
        view.preview.session = reader.session
        reader.preview = view.preview
        return view
    }
    func updateUIView(_ uiView: PreviewView, context: Context) {}
}

// The AVFoundation delegate is registered on .main below. Swift checks that
// isolation at runtime for this Objective-C protocol. All UI state stays here.
@MainActor private final class RequestQRReader: NSObject, ObservableObject, @preconcurrency AVCaptureMetadataOutputObjectsDelegate {
    weak var preview: AVCaptureVideoPreviewLayer?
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
              let preview, let visible = preview.transformedMetadataObject(for: code),
              RequestScanTarget.contains(visible.bounds, in: preview.bounds) else {
            let hint = "Håll hela QR-koden inom ramen."
            if message != hint { message = hint }
            return
        }
        guard let text = code.stringValue, let url = RequestLink.url(from: text) else {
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
