import Foundation
import Network
import Synchronization

/// Receivers by Bonjour (`_googlecast._tcp`, declared in the app's `NSBonjourServices`) and TLS to them, with Network
/// alone: our own client, as the spec has it (section 7), where Flutter has the `cast` package.
public final class NetworkCast: CastNetwork {
  private let queue = DispatchQueue(label: "cast")
  /// Where each found receiver is, by its id.
  private let endpoints = Mutex<[String: NWEndpoint]>([:])

  public init() {}

  public func devices() -> AsyncStream<[CastDevice]> {
    let (stream, out) = AsyncStream.makeStream(of: [CastDevice].self, bufferingPolicy: .bufferingNewest(1))
    let browser = NWBrowser(for: .bonjourWithTXTRecord(type: "_googlecast._tcp", domain: nil), using: .tcp)
    browser.browseResultsChangedHandler = { [self] results, _ in
      var found: [CastDevice] = []
      endpoints.withLock { places in
        for result in results {
          guard case let .bonjour(txt) = result.metadata, case let .service(name, _, _, _) = result.endpoint else { continue }
          let record = CastRecord(name: name, txt: txt.dictionary)
          guard let device = record.device else { continue }
          places[device.id] = result.endpoint
          found.append(device)
        }
      }
      out.yield(found)
    }
    browser.stateUpdateHandler = { state in
      switch state {
      case .failed, .cancelled: out.finish()
      // No permission for the local network: nothing is found, and the list says so.
      case .waiting: out.yield([])
      default: break
      }
    }
    out.onTermination = { _ in browser.cancel() }
    browser.start(queue: queue)
    return stream
  }

  public func open(_ device: CastDevice) async throws -> any CastLine {
    guard let endpoint = endpoints.withLock({ $0[device.id] }) else { throw CastFailure.unknown }
    let line = NetworkCastLine(endpoint, queue: queue)
    try await line.start()
    return line
  }
}

public enum CastFailure: Error, Sendable { case unknown, refused }

/// What a receiver announces in its TXT record: `id`, `fn` (its name), `ca` (what it can do; bit 0 is a screen).
public struct CastRecord: Sendable {
  public let name: String
  public let txt: [String: String]

  public init(name: String, txt: [String: String]) {
    self.name = name
    self.txt = txt
  }

  /// Nil for a receiver without a screen, such as a speaker (Flutter's `isDisplay`).
  public var device: CastDevice? {
    let can = Int(txt["ca"] ?? "") ?? 0
    guard can & 1 != 0 else { return nil }
    let shown = txt["fn"].flatMap { $0.isEmpty ? nil : $0 } ?? "Google Cast"
    return CastDevice(id: txt["id"].flatMap { $0.isEmpty ? nil : $0 } ?? name, name: shown)
  }
}

/// One TLS connection to a receiver. Receivers prove who they are with certificates of their own that no authority signs;
/// like Flutter's `cast` package, any is taken. What goes over it is a session of 15 minutes the server can end.
final class NetworkCastLine: CastLine, @unchecked Sendable {
  let incoming: AsyncStream<CastEnvelope>
  private let out: AsyncStream<CastEnvelope>.Continuation
  private let connection: NWConnection
  private let queue: DispatchQueue

  init(_ endpoint: NWEndpoint, queue: DispatchQueue) {
    self.queue = queue
    let tls = NWProtocolTLS.Options()
    sec_protocol_options_set_verify_block(tls.securityProtocolOptions, { _, _, complete in complete(true) }, queue)
    let tcp = NWProtocolTCP.Options()
    tcp.connectionTimeout = 6
    let parameters = NWParameters(tls: tls, tcp: tcp)
    // A receiver is on this network; nothing of the account goes over a phone's own data.
    parameters.prohibitedInterfaceTypes = [.cellular]
    connection = NWConnection(to: endpoint, using: parameters)
    (incoming, out) = AsyncStream.makeStream(of: CastEnvelope.self)
  }

  func start() async throws {
    let once = Mutex(false)
    try await withCheckedThrowingContinuation { (done: CheckedContinuation<Void, any Error>) in
      @Sendable func finish(_ error: (any Error)?) {
        guard once.withLock({ was in defer { was = true }; return !was }) else { return }
        if let error { done.resume(throwing: error) } else { done.resume() }
      }
      connection.stateUpdateHandler = { [out] state in
        switch state {
        case .ready: finish(nil)
        case .failed, .waiting:
          finish(CastFailure.refused)
          out.finish()
        case .cancelled:
          finish(CastFailure.refused)
          out.finish()
        default: break
        }
      }
      connection.start(queue: queue)
    }
    readHead()
  }

  private func readHead() {
    connection.receive(minimumIncompleteLength: 4, maximumLength: 4) { [weak self] data, _, done, error in
      guard let self else { return }
      guard error == nil, !done, let data, let length = CastWire.length(data) else { return close() }
      readBody(length)
    }
  }

  private func readBody(_ length: Int) {
    guard length > 0 else { return readHead() }
    connection.receive(minimumIncompleteLength: length, maximumLength: length) { [weak self] data, _, done, error in
      guard let self else { return }
      guard error == nil, let data, data.count == length else { return close() }
      if let e = CastWire.read(data) { out.yield(e) }
      if done { return close() }
      readHead()
    }
  }

  func send(_ e: CastEnvelope) {
    connection.send(content: CastWire.frame(e), completion: .contentProcessed { _ in })
  }

  func close() {
    connection.cancel()
    out.finish()
  }
}
