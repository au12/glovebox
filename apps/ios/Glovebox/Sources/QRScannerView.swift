import AVFoundation
import SwiftUI

/// The camera, reading one code: a QR code, or whatever `types` says.
struct QRScannerView: UIViewControllerRepresentable {
    let onCode: (String) -> Void
    var types: [AVMetadataObject.ObjectType] = [.qr]
    /// Whether this is the code that was looked for; the camera goes on when it isn't.
    var accepts: (String) -> Bool = { _ in true }

    func makeUIViewController(context: Context) -> Controller { Controller(onCode: onCode, types: types, accepts: accepts) }
    func updateUIViewController(_ c: Controller, context: Context) {}

    final class Controller: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
        private let session = AVCaptureSession()
        private let onCode: (String) -> Void, types: [AVMetadataObject.ObjectType], accepts: (String) -> Bool
        private var done = false

        init(onCode: @escaping (String) -> Void, types: [AVMetadataObject.ObjectType], accepts: @escaping (String) -> Bool) {
            self.onCode = onCode
            self.types = types
            self.accepts = accepts
            super.init(nibName: nil, bundle: nil)
        }
        required init?(coder: NSCoder) { fatalError() }

        override func viewDidLoad() {
            super.viewDidLoad()
            view.backgroundColor = .black
            guard let cam = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: cam), session.canAddInput(input) else {
                let l = UILabel()
                l.text = "The camera isn't available."
                l.textColor = .white
                l.frame = view.bounds
                l.textAlignment = .center
                view.addSubview(l)
                return
            }
            session.addInput(input)
            let out = AVCaptureMetadataOutput()
            if session.canAddOutput(out) {
                session.addOutput(out)
                out.setMetadataObjectsDelegate(self, queue: .main)
                out.metadataObjectTypes = types.filter { out.availableMetadataObjectTypes.contains($0) }
            }
            let preview = AVCaptureVideoPreviewLayer(session: session)
            preview.videoGravity = .resizeAspectFill
            preview.frame = view.layer.bounds
            view.layer.addSublayer(preview)
            DispatchQueue.global(qos: .userInitiated).async { [session] in session.startRunning() }
        }

        override func viewDidLayoutSubviews() {
            super.viewDidLayoutSubviews()
            view.layer.sublayers?.compactMap { $0 as? AVCaptureVideoPreviewLayer }.forEach { $0.frame = view.layer.bounds }
        }

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            session.stopRunning()
        }

        func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
            guard !done, let s = objects.compactMap({ ($0 as? AVMetadataMachineReadableCodeObject)?.stringValue }).first(where: accepts) else { return }
            done = true
            onCode(s)
        }
    }
}
