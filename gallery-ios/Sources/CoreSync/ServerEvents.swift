import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// `data` is what the server sent along: its first argument, if that is an object.
struct ServerEvent: Sendable {
  let name: String
  let data: JSONObject?
}

/// The server's events. As much of Socket.IO 4 over Engine.IO 4 as it speaks: a websocket from the start, the main namespace,
/// text. Who this app is goes in the headers of the handshake, like on every request; that follows no redirect (`Wire`).
struct ServerEvents: Sendable {
  static let connected = "connect"
  private static let kept = 512
  /// No event is longer. What is, is not read: the sync brings what it was about.
  private static let longest = 65_536
  static let unread = "unread"
  private static let pingInterval = 25_000
  private static let pingTimeout = 20_000

  private let connection: ServerConnection

  init(_ connection: ServerConnection) { self.connection = connection }

  /// Events until the connection ends, first of all `connected`. The caller opens the next one. Ends with the task.
  func listen(_ session: Session, _ handle: @Sendable (ServerEvent) async -> Void) async {
    guard let socket = try? await connection.openSocket(
      session, ["socket.io", ""], query: [("EIO", ["4"]), ("transport", ["websocket"])]
    ) else { return }
    let (events, sink) = AsyncStream.makeStream(of: ServerEvent.self, bufferingPolicy: .bufferingOldest(Self.kept))
    // Read apart from what the events cause: a ping has to be answered meanwhile.
    let reading = Task {
      await Self.read(socket, into: sink)
      sink.finish()
    }
    await withTaskCancellationHandler {
      for await event in events {
        if Task.isCancelled { break }
        await handle(event)
      }
    } onCancel: {
      socket.close()
      reading.cancel()
      sink.finish()
    }
    socket.close()
    await reading.value
  }

  private static func read(_ socket: EventSocket, into sink: AsyncStream<ServerEvent>.Continuation) async {
    let heard = Heard()
    var watch: Task<Void, Never>?
    defer {
      watch?.cancel()
      socket.close()
    }
    while !Task.isCancelled {
      let received: String?
      do { received = try await socket.receive() } catch { return }
      heard.count.add(1, ordering: .relaxed)
      guard let text = received, let kind = text.first else { continue }
      switch kind {
      case "0":
        let patience = patience(String(text.dropFirst()))
        watch?.cancel()
        watch = Task { [weak socket] in
          await heard.isSilent(for: .milliseconds(patience))
          if !Task.isCancelled { socket?.close() }
        }
        try? await socket.send("40")
      case "1": return
      case "2": try? await socket.send("3" + text.dropFirst())
      case "4":
        guard let event = message(text.dropFirst()) else { continue }
        guard let event = event.value else { return }
        // Too many to keep up with: what is lost here, the sync after the next connection brings.
        if case .dropped = sink.yield(event) { return }
      default: continue
      }
    }
  }

  private struct Message {
    /// Nil: the connection is over.
    let value: ServerEvent?
  }

  private static func message(_ text: Substring) -> Message? {
    switch text.first {
    case "0": return Message(value: ServerEvent(name: connected, data: nil))
    // Disconnect, or an error of the connection.
    case "1", "4": return Message(value: nil)
    case "2": return event(text.dropFirst()).map { Message(value: $0) }
    default: return nil
    }
  }

  /// `["name", …]`, perhaps after the number of an acknowledgement nobody waits for.
  static func event(_ text: Substring) -> ServerEvent? {
    guard text.utf8.count <= longest else { return ServerEvent(name: unread, data: nil) }
    let array = text.drop { $0.isASCII && $0.isNumber }
    guard let parts = parsedJSON(Data(array.utf8)) as? [Any], let name = parts.first as? String else {
      return nil
    }
    return ServerEvent(name: name, data: parts.count > 1 ? JSONObject(parts[1]) : nil)
  }

  /// How long a silent connection may still be one, in milliseconds: the server pings.
  static func patience(_ handshake: String) -> Int {
    let json = JSONObject(parsing: handshake)
    let parts = [json?.int("pingInterval") ?? pingInterval, json?.int("pingTimeout") ?? pingTimeout]
    return max(100, parts.reduce(0) { $0 + min(max($1, 0), 300_000) })
  }

  private final class Heard: Sendable {
    let count = Atomic(0)

    /// Returns when nothing has come for `time`, or the task is cancelled.
    func isSilent(for time: Duration) async {
      var before: Int
      repeat {
        before = count.load(ordering: .relaxed)
        guard (try? await Task.sleep(for: time)) != nil else { return }
      } while count.load(ordering: .relaxed) != before
    }
  }
}
