#if DEBUG && targetEnvironment(simulator)
import Foundation
import Network

// A simulator integration test entry point, not a user-facing recording action.
enum WeatherSimulatorHandoff {
    private static let probeArgument = "--actron-weather-loopback-probe"
    private static let fixtureArgument = "--actron-weather-loopback-fixture"
    private static let proofLength = 32
    private static let maxRecordingBytes = 512 * 1024

    static func runFromLaunchArguments(arguments: [String] = ProcessInfo.processInfo.arguments) {
        let options = arguments.indices.filter {
            arguments[$0] == probeArgument || arguments[$0] == fixtureArgument
        }
        guard options.count == 1, let index = options.first,
              arguments.indices.contains(index + 1),
              let number = UInt16(arguments[index + 1]), number > 0,
              let port = NWEndpoint.Port(rawValue: number) else { return }
        let message = arguments[index] == probeArgument
            ? frame(proof: Data(repeating: 0xA7, count: proofLength),
                    recording: Data("actron-weather-simulator-synthetic".utf8))
            : consumePreparedFixture()
        guard let message else { return }
        send(message, to: port)
    }

    // Only the disposable simulator test writes this file. No app history,
    // document picker, caller-supplied path, or persistent credential is read.
    private static func consumePreparedFixture() -> Data? {
        let fixture = URL(fileURLWithPath: NSHomeDirectory())
            .appendingPathComponent("tmp/actron-weather-handoff.fixture")
        do {
            let input = try FileHandle(forReadingFrom: fixture)
            defer { try? input.close() }
            // Finalize one-time consumption before any connection can start.
            try FileManager.default.removeItem(at: fixture)
            let limit = proofLength + maxRecordingBytes
            guard let bytes = try input.read(upToCount: limit + 1),
                  (proofLength + 1...limit).contains(bytes.count) else { return nil }
            return frame(proof: Data(bytes.prefix(proofLength)),
                         recording: Data(bytes.dropFirst(proofLength)))
        } catch {
            return nil
        }
    }

    private static func send(_ message: Data, to port: NWEndpoint.Port) {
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
        guard proof.count == proofLength, (1...maxRecordingBytes).contains(recording.count) else { return nil }
        var length = UInt32(recording.count).bigEndian
        var result = proof
        withUnsafeBytes(of: &length) { result.append(contentsOf: $0) }
        result.append(recording)
        return result
    }
}
#endif
