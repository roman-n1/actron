#if DEBUG && targetEnvironment(simulator)
import Foundation
import Network
import Shared

// Only an explicitly confirmed preview can invoke this one-shot Simulator loopback writer.
// A successful socket write is not evidence that Desktop accepted or opened the recording.
final class WeatherSimulatorPreviewSender: NSObject, IosSimulatorRecordingShare {
    func write(pairingCode: String, frozenRecording: KotlinByteArray,
               written: @escaping () -> Void,
               unavailable: @escaping () -> Void) -> () -> Void {
        guard let request = Self.frame(pairingCode: pairingCode, bytes: frozenRecording) else {
            unavailable()
            return {}
        }
        let write = PreviewLoopbackWrite(port: request.port, written: written, unavailable: unavailable)
        DispatchQueue.main.async { write.start(frame: request.bytes) }
        return { DispatchQueue.main.async { write.cancel() } }
    }

    private static func frame(pairingCode: String, bytes: KotlinByteArray) -> (port: NWEndpoint.Port, bytes: Foundation.Data)? {
        let count = Int(bytes.size)
        guard (1...(512 * 1024)).contains(count), (49...53).contains(pairingCode.utf8.count) else { return nil }
        let parts = pairingCode.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0] == "aw1",
              let number = UInt16(parts[1]), number > 0, String(number) == String(parts[1]),
              let port = NWEndpoint.Port(rawValue: number), parts[2].utf8.count == 43 else { return nil }
        let encoded = String(parts[2])
        let padded = encoded.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/") + "="
        guard let proof = Foundation.Data(base64Encoded: padded), proof.count == 32 else { return nil }
        let canonical = proof.base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        guard canonical == encoded else { return nil }

        var frame = Foundation.Data(capacity: 36 + count)
        frame.append(proof)
        var length = UInt32(count).bigEndian
        withUnsafeBytes(of: &length) { frame.append(contentsOf: $0) }
        for index in 0..<count { frame.append(UInt8(bitPattern: bytes.get(index: Int32(index)))) }
        return (port, frame)
    }
}

private final class PreviewLoopbackWrite {
    private let connection: NWConnection
    private let written: () -> Void
    private let unavailable: () -> Void
    private var timeout: DispatchWorkItem?
    private var finished = false

    init(port: NWEndpoint.Port, written: @escaping () -> Void, unavailable: @escaping () -> Void) {
        connection = NWConnection(host: "127.0.0.1", port: port, using: .tcp)
        self.written = written
        self.unavailable = unavailable
    }

    // start, state updates, timeout and cancel are serialized on the main queue.
    func start(frame: Foundation.Data) {
        guard !finished else { return }
        connection.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                connection.stateUpdateHandler = nil
                connection.send(content: frame, isComplete: true, completion: .contentProcessed { [weak self] error in
                    self?.finish(wrote: error == nil)
                })
            case .failed, .cancelled:
                finish(wrote: false)
            default:
                break
            }
        }
        let deadline = DispatchWorkItem { [weak self] in self?.finish(wrote: false) }
        timeout = deadline
        DispatchQueue.main.asyncAfter(deadline: .now() + .seconds(5), execute: deadline)
        connection.start(queue: .main)
    }

    func cancel() { finish(wrote: nil) }

    private func finish(wrote: Bool?) {
        guard !finished else { return }
        finished = true
        timeout?.cancel()
        timeout = nil
        connection.stateUpdateHandler = nil
        connection.cancel()
        switch wrote {
        case .some(true): written()
        case .some(false): unavailable()
        case .none: break
        }
    }
}
#endif
