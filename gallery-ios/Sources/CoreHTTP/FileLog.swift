import CoreAPI
import Foundation
import Synchronization

/// The app's log, in two files that take turns. Redacted before it reaches the disk, and again on the way out, because a
/// secret may have become known since.
public final class FileLog: AppLog {
  private let folder: URL
  private let redactor: Redactor
  private let maxBytes: Int
  private let now: @Sendable () -> Date
  private let level = Mutex(LogLevel.info)
  private let queue = DispatchQueue(label: "log", qos: .utility)

  public init(folder: URL, redactor: Redactor, maxBytes: Int = 1_000_000, now: @escaping @Sendable () -> Date = { Date() }) {
    self.folder = folder
    self.redactor = redactor
    self.maxBytes = maxBytes
    self.now = now
  }

  private var current: URL { folder.appendingPathComponent("gallery.log") }
  private var previous: URL { folder.appendingPathComponent("gallery.1.log") }

  public func setLevel(_ new: LogLevel) { level.withLock { $0 = new } }

  public func write(_ lvl: LogLevel, _ tag: String, _ message: String, _ error: (any Error)?) {
    guard lvl >= level.withLock({ $0 }) else { return }
    // The time is when it was logged, not when the disk got to it.
    let at = now()
    let text = Self.cut(message + (error.map { "\n\(type(of: $0)): \($0)" } ?? ""), Self.longest * 4)
    queue.async { [self] in
      let line = "\(at.ISO8601Format()) \(lvl.letter) \(tag): \(Self.oneEntry(Self.cut(redactor.redact(text), Self.longest)))\n"
      append(Data(line.utf8))
    }
  }

  private static let longest = 8_000

  /// Between two words, so that half a secret is not left.
  private static func cut(_ text: String, _ length: Int) -> String {
    guard text.utf8.count > length else { return text }
    let start = text.unicodeScalars.prefix(length)
    return String(start[..<(start.lastIndex { $0.properties.isWhitespace } ?? start.startIndex)]) + " …"
  }

  /// Whatever its text is, it does not look like another entry.
  private static func oneEntry(_ text: String) -> String {
    let lines = text.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline)
    return lines.enumerated().map { $0 > 0 && $1.first?.isNumber == true ? "  " + $1 : $1 }.joined(separator: "\n")
  }

  /// A log that cannot be written is not a reason to fail.
  private func append(_ data: Data) {
    let files = FileManager.default
    try? files.createDirectory(at: folder, withIntermediateDirectories: true)
    let size = (try? files.attributesOfItem(atPath: current.path))?[.size] as? Int ?? 0
    if size > 0, size + data.count > maxBytes {
      try? files.removeItem(at: previous)
      try? files.moveItem(at: current, to: previous)
    }
    if let handle = try? FileHandle(forWritingTo: current) {
      defer { try? handle.close() }
      _ = try? handle.seekToEnd()
      try? handle.write(contentsOf: data)
    } else {
      try? data.write(to: current)
    }
  }

  private func onQueue<T: Sendable>(_ work: @escaping @Sendable () -> T) async -> T {
    await withCheckedContinuation { done in queue.async { done.resume(returning: work()) } }
  }

  private func all() -> String {
    [previous, current].compactMap { try? String(contentsOf: $0, encoding: .utf8) }.joined()
  }

  public func read(limit: Int) async -> [String] {
    await onQueue { [self] in
      redactor.redact(all()).split(separator: "\n").suffix(max(limit, 0)).map(String.init)
    }
  }

  public func export(about: [String]) async -> Data {
    await onQueue { [self] in
      Data(redactor.redact((about.map { $0 + "\n" }).joined() + all()).utf8)
    }
  }

  public func clear() async {
    await onQueue { [self] in
      for file in [current, previous] { try? FileManager.default.removeItem(at: file) }
    }
  }
}
