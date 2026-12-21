#if DEBUG && targetEnvironment(simulator)
import Foundation
import Shared
import SwiftUI

// Only the disposable hosted test seeds synthetic data. This only displays a preview;
// it cannot write to a socket without the same explicit button as the normal Simulator UI.
struct WeatherPreviewLoopbackFixture: Decodable {
    let pairingCode: String
    let recording: String

    private static let directory = URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("tmp")

    static func publishReadiness() throws {
        let marker = directory.appendingPathComponent("actron-weather-preview-loopback.ready")
        try Foundation.Data([1]).write(to: marker, options: .atomic)
    }

    static func consume() -> Self? {
        let path = directory.appendingPathComponent("actron-weather-preview-loopback.fixture")
        let maximum = 1024 * 1024 + 4096
        do {
            let input = try FileHandle(forReadingFrom: path)
            defer { try? input.close() }
            try FileManager.default.removeItem(at: path)
            guard let data = try input.read(upToCount: maximum + 1),
                  (1...maximum).contains(data.count) else { return nil }
            return try JSONDecoder().decode(Self.self, from: data)
        } catch {
            return nil
        }
    }
}
struct WeatherPreviewLoopbackHost: View {
    private enum State {
        case waiting
        case ready(WeatherPreviewLoopbackFixture)
        case markerFailed
        case timedOut
    }

    @SwiftUI.State private var state: State = .waiting

    var body: some View {
        Group {
            switch state {
            case .waiting:
                Text("Waiting for synthetic handoff fixture")
            case .ready(let fixture):
                WeatherPreviewLoopbackComposeView(fixture: fixture).ignoresSafeArea()
            case .markerFailed:
                Text("Synthetic handoff readiness marker could not be written")
            case .timedOut:
                Text("Synthetic handoff fixture did not arrive")
            }
        }.task {
            do {
                try WeatherPreviewLoopbackFixture.publishReadiness()
            } catch {
                state = .markerFailed
                return
            }
            do {
                for _ in 0..<150 {
                    if let fixture = WeatherPreviewLoopbackFixture.consume() {
                        state = .ready(fixture)
                        return
                    }
                    try await Task.sleep(nanoseconds: 100_000_000)
                }
                state = .timedOut
            } catch {
                if !Task.isCancelled { state = .timedOut }
            }
        }
    }
}

private struct WeatherPreviewLoopbackComposeView: UIViewControllerRepresentable {
    let fixture: WeatherPreviewLoopbackFixture

    func makeUIViewController(context: Context) -> UIViewController {
        RecordingPreviewLoopbackViewControllerKt.RecordingPreviewLoopbackViewController(
            recording: fixture.recording, pairingCode: fixture.pairingCode,
            writer: WeatherSimulatorPreviewSender()
        )
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
#endif
