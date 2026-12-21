#if DEBUG && targetEnvironment(simulator)
import Foundation

// Only the disposable hosted test seeds synthetic data. This only displays a preview;
// it cannot write to a socket without the same explicit button as the normal Simulator UI.
struct WeatherPreviewLoopbackFixture: Decodable {
    let pairingCode: String
    let recording: String

    static func consume() -> Self? {
        let path = URL(fileURLWithPath: NSHomeDirectory())
            .appendingPathComponent("tmp/actron-weather-preview-loopback.fixture")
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
#endif
