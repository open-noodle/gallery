@testable import CoreHTTP
import Foundation
import Network
import Synchronization

/// A listener of this process, on a port of its own.
private func listen(_ queue: DispatchQueue, _ accept: @escaping @Sendable (NWConnection) -> Void) async throws -> (NWListener, UInt16) {
  let parameters = NWParameters.tcp
  parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
  let listener = try NWListener(using: parameters)
  let started = Later<UInt16>()
  listener.newConnectionHandler = accept
  listener.stateUpdateHandler = { [weak listener] state in
    if case .ready = state { started.finish(.success(listener?.port?.rawValue ?? 0)) }
    if case let .failed(error) = state { started.finish(.failure(error)) }
  }
  listener.start(queue: queue)
  return (listener, try await started.value())
}

/// Answers whatever it is sent with bytes of the test's choice, then ends the connection.
final class RawServer: Sendable {
  typealias Talk = @Sendable (NWConnection, _ request: String) async -> Void
  private let listener: NWListener
  private let connections: Shared<[NWConnection]>
  /// Connections that are over.
  let ended: Events
  let port: UInt16

  init(_ talk: @escaping Talk) async throws {
    let queue = DispatchQueue(label: "raw-server", attributes: .concurrent)
    let connections = Shared<[NWConnection]>([]), ended = Events()
    (self.connections, self.ended) = (connections, ended)
    (listener, port) = try await listen(queue) { connection in
      connections.change { $0.append(connection) }
      connection.begin(on: queue)
      Task {
        guard let data = await connection.read() else { return }
        await talk(connection, String(decoding: data, as: UTF8.self))
        ended.add("end")
        connection.cancel()
      }
    }
  }

  deinit {
    listener.cancel()
    connections.value.forEach { $0.forceCancel() }
  }

  var endpoint: ServerURL { ServerURL("http://127.0.0.1:\(port)/api")! }

  /// Spaces, until the other side hangs up. `sent` is how many it took, with what is on the way.
  static func endless(_ sent: Shared<Int> = Shared(0)) -> Talk {
    { connection, _ in
      guard await connection.write(Data("HTTP/1.1 200 X\r\nContent-Type: application/json\r\n\r\n".utf8)) else { return }
      let piece = Data(repeating: 0x20, count: 256 * 1024)
      // A client without a limit must not fill the machine.
      while sent.value < 400_000_000, await connection.write(piece) { sent.change { $0 += piece.count } }
    }
  }
}

/// A relay in the process, as the app might have one: each connection a session opens is asked about before it exists.
final class Relay: Sendable {
  /// Where a connection goes; nil refuses it.
  typealias Route = @Sendable (_ host: String, _ port: UInt16, _ number: Int) -> UInt16?
  private let listener: NWListener
  private let count: Shared<Int>
  let port: UInt16

  init(_ route: @escaping Route) async throws {
    let queue = DispatchQueue(label: "relay", attributes: .concurrent)
    let count = Shared(0)
    self.count = count
    (listener, port) = try await listen(queue) { client in
      client.begin(on: queue)
      Task { await Self.serve(client, queue, count, route) }
    }
  }

  deinit { listener.cancel() }

  var connections: Int { count.value }

  func apply(_ configuration: URLSessionConfiguration) {
    configuration.proxyConfigurations = [ProxyConfiguration(socksv5Proxy: .hostPort(host: "127.0.0.1", port: .init(integerLiteral: port)))]
  }

  private static func serve(_ client: NWConnection, _ queue: DispatchQueue, _ count: Shared<Int>, _ route: Route) async {
    guard let hello = await client.read(), hello.first == 5, await client.write(Data([5, 0])), let ask = await client.read(), ask.count > 6 else {
      return client.cancel()
    }
    let bytes = [UInt8](ask)
    let host: String, rest: Int
    switch bytes[3] {
    case 1: (host, rest) = (bytes[4..<8].map(String.init).joined(separator: "."), 8)
    case 3: (host, rest) = (String(decoding: bytes[5..<(5 + Int(bytes[4]))], as: UTF8.self), 5 + Int(bytes[4]))
    default: (host, rest) = ("v6", 20)
    }
    count.change { $0 += 1 }
    guard let to = route(host, UInt16(bytes[rest]) << 8 | UInt16(bytes[rest + 1]), count.value) else {
      // 2: not allowed.
      _ = await client.write(Data([5, 2, 0, 1, 0, 0, 0, 0, 0, 0]))
      return client.cancel()
    }
    guard let server = await NWConnection.open(to, on: queue) else {
      // 5: refused.
      _ = await client.write(Data([5, 5, 0, 1, 0, 0, 0, 0, 0, 0]))
      return client.cancel()
    }
    guard await client.write(Data([5, 0, 0, 1, 0, 0, 0, 0, 0, 0])) else {
      server.cancel()
      return client.cancel()
    }
    pipe(client, server)
    pipe(server, client)
  }

  private static func pipe(_ from: NWConnection, _ to: NWConnection) {
    Task {
      while let data = await from.read() { guard await to.write(data) else { break } }
      from.cancel()
      to.cancel()
    }
  }
}

/// What gzip makes of that many zeros, about a thousandth of them.
func bomb(_ bytes: Int) throws -> Data {
  let process = Process(), out = Pipe()
  process.executableURL = URL(fileURLWithPath: "/bin/sh")
  process.arguments = ["-c", "head -c \(bytes) /dev/zero | gzip -9"]
  process.standardOutput = out
  try process.run()
  let data = out.fileHandleForReading.readDataToEndOfFile()
  process.waitUntilExit()
  return data
}
