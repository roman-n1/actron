#if DEBUG && targetEnvironment(simulator)
import Foundation
import Network

// A synthetic loopback probe, not the user-facing recording action.
// Until a Desktop integration test supplies a real prepared recording and grant,
// neither app history nor an authorization token is read by this entry point.
enum WeatherSimulatorHandoff {
    private static let argument = "--actron-weather-loopback-probe"

    static func runSyntheticProbe(arguments: [String] = ProcessInfo.processInfo.arguments) {
        guard let index = arguments.firstIndex(of: argument),
              arguments.indices.contains(index + 1),
              let number = UInt16(arguments[index + 1]), number > 0,
              let port = NWEndpoint.Port(rawValue: number),
              let message = frame(
                proof: Data(repeating: 0xA7, count: 32),
                recording: Data("actron-weather-simulator-synthetic".utf8)
              ) else { return }

        let queue = DispatchQueue(label: "actron.weather.simulator.handoff")
        let connection = NWConnection(host: "127.0.0.1", port: port, using: .tcp)
        connection.stateUpdateHandler = { [weak connection] state in
            guard let connection else { return }
            switch state {
            case .ready:
                connection.stateUpdateHandler = nil
                connection.send(content: message, isComplete: true, completion: .contentProcessed { _ in
                    connection.cancel()
                })
            case .failed, .cancelled:
                connection.stateUpdateHandler = nil
                connection.cancel()
            default:
                break
            }
        }
        // Bounds the whole connect/write operation; never retries or reconnects.
        queue.asyncAfter(deadline: .now() + .seconds(5)) {
            connection.cancel()
        }
        connection.start(queue: queue)
    }

    private static func frame(proof: Data, recording: Data) -> Data? {
        guard proof.count == 32, (1...512 * 1024).contains(recording.count) else { return nil }
        var length = UInt32(recording.count).bigEndian
        var result = proof
        withUnsafeBytes(of: &length) { result.append(contentsOf: $0) }
        result.append(recording)
        return result
    }
}
#endif
