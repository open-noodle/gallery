import CoreAPI
import CryptoKit
import Foundation
import Synchronization

/// What the system reports about the app a while later (MetricKit): crashes, hangs, too much CPU or disk, slow launches, and
/// each day's numbers. Written as text into a log of its own beside the app's, redacted as that one is, and shared with it. A
/// payload the system hands over again (it does after a launch) is kept once.
public final class SystemReports: Sendable {
  private let text: FileLog
  private let seenFile: URL
  private let seen: Mutex<[String]?> = Mutex(nil)
  private static let remembered = 200

  public init(folder: URL, redactor: Redactor, maxBytes: Int = 500_000) {
    text = FileLog(folder: folder, redactor: redactor, maxBytes: maxBytes)
    seenFile = folder.appendingPathComponent("seen")
  }

  /// A diagnostic payload as `MXDiagnosticPayload.jsonRepresentation()` writes it. How many reports it added.
  @discardableResult public func add(diagnostics json: Data) async -> Int {
    guard isNew(json) else { return 0 }
    let reports = Self.describe(diagnostics: json)
    for report in reports { text.write(.error, "system", report, nil) }
    await settle()
    return reports.count
  }

  /// A day's numbers, as `MXMetricPayload.jsonRepresentation()` writes them.
  public func add(metrics json: Data) async {
    guard isNew(json), let report = Self.describe(metrics: json) else { return }
    text.write(.info, "system", report, nil)
    await settle()
  }

  public func export() async -> Data { await text.export(about: []) }

  /// The app's log, and what the system reported after it.
  public func export(after log: Data) async -> Data {
    let system = await export()
    return system.isEmpty ? log : log + Data("\nReported by the system (MetricKit):\n".utf8) + system
  }

  /// The text. What was seen stays seen, or the next launch would bring it back.
  public func clear() async { await text.clear() }

  /// Until what was written is on the disk.
  private func settle() async { _ = await text.read(limit: 0) }

  private func isNew(_ json: Data) -> Bool {
    let digest = SHA256.hash(data: json).map { String(format: "%02x", $0) }.joined()
    return seen.withLock { kept in
      var list = kept ?? ((try? String(contentsOf: seenFile, encoding: .utf8)).map { $0.split(separator: "\n").map(String.init) } ?? [])
      defer { kept = list }
      guard !list.contains(digest) else { return false }
      list = Array((list + [digest]).suffix(Self.remembered))
      try? FileManager.default.createDirectory(at: seenFile.deletingLastPathComponent(), withIntermediateDirectories: true)
      try? Data(list.joined(separator: "\n").utf8).write(to: seenFile, options: .atomic)
      return true
    }
  }

  // MARK: reading them

  private static let kinds = [
    ("crashDiagnostics", "crash"), ("hangDiagnostics", "hang"), ("cpuExceptionDiagnostics", "cpu"),
    ("diskWriteExceptionDiagnostics", "disk writes"), ("appLaunchDiagnostics", "launch"),
  ]

  /// One text a report, or a line that says the payload could not be read.
  public static func describe(diagnostics json: Data) -> [String] {
    guard let payload = try? JSONDecoder().decode(Payload.self, from: json) else {
      return ["a report of the system that could not be read (\(json.count) bytes)"]
    }
    let when = period(payload.timeStampBegin, payload.timeStampEnd)
    return kinds.flatMap { key, name in
      (payload.diagnostics[key] ?? []).map { d in
        var lines = [name + when]
        lines += leaves(d.diagnosticMetaData.map(Value.object) ?? .null, "").map { "  " + $0 }
        if let stack = d.callStackTree?.chosen {
          var binaries: [String] = []
          for (n, f) in stack.enumerated() {
            let binary = f.binaryName ?? "?"
            lines.append("  \(n) \(binary) +0x\(String(f.offsetIntoBinaryTextSegment ?? 0, radix: 16))")
            let named = "\(binary) \(f.binaryUUID ?? "?")"
            if !binaries.contains(named) { binaries.append(named) }
          }
          lines += ["  binaries:"] + binaries.map { "    " + $0 }
        }
        return lines.joined(separator: "\n")
      }
    }
  }

  /// One line a number. Nil for what is no payload.
  public static func describe(metrics json: Data) -> String? {
    guard let value = try? JSONDecoder().decode(Value.self, from: json), case let .object(all) = value else { return nil }
    var rest = all
    let begin = rest.removeValue(forKey: "timeStampBegin")?.text, end = rest.removeValue(forKey: "timeStampEnd")?.text
    return (["day" + period(begin, end)] + leaves(.object(rest), "").map { "  " + $0 }).joined(separator: "\n")
  }

  private static func period(_ begin: String?, _ end: String?) -> String {
    guard let begin, let end else { return "" }
    return ", \(begin) to \(end)"
  }

  /// `path=value`, a histogram as its buckets from the fastest.
  private static func leaves(_ value: Value, _ path: String) -> [String] {
    switch value {
    case .null: return []
    case let .object(o):
      if case let .object(buckets)? = o["histogramValue"] {
        let shown = buckets.values.compactMap { b -> (Double, String)? in
          guard case let .object(b) = b, let start = b["bucketStart"]?.text, let end = b["bucketEnd"]?.text else { return nil }
          return (Double(start.prefix { $0.isNumber || $0 == "." }) ?? 0, "\(start)-\(end) x\(b["bucketCount"]?.text ?? "?")")
        }
        return ["\(path)=" + shown.sorted { $0.0 < $1.0 }.map(\.1).joined(separator: ", ")]
      }
      return o.keys.sorted().flatMap { leaves(o[$0] ?? .null, path.isEmpty ? $0 : "\(path).\($0)") }
    case let .list(l): return l.enumerated().flatMap { leaves($1, "\(path).\($0)") }
    default: return ["\(path)=\(value.text ?? "")"]
    }
  }

  private struct Payload: Decodable {
    let timeStampBegin: String?, timeStampEnd: String?
    let diagnostics: [String: [Diagnostic]]

    private struct Key: CodingKey {
      let stringValue: String
      init(stringValue: String) { self.stringValue = stringValue }
      var intValue: Int? { nil }
      init?(intValue: Int) { nil }
    }

    init(from decoder: any Decoder) throws {
      let c = try decoder.container(keyedBy: Key.self)
      timeStampBegin = try? c.decode(String.self, forKey: Key(stringValue: "timeStampBegin"))
      timeStampEnd = try? c.decode(String.self, forKey: Key(stringValue: "timeStampEnd"))
      var all: [String: [Diagnostic]] = [:]
      for (key, _) in SystemReports.kinds {
        all[key] = try c.decodeIfPresent([Diagnostic].self, forKey: Key(stringValue: key))
      }
      diagnostics = all
    }
  }

  private struct Diagnostic: Decodable {
    let diagnosticMetaData: [String: Value]?
    let callStackTree: Tree?
  }

  private struct Tree: Decodable {
    let callStacks: [Stack]?

    /// The thread the report is about, from its first frame, along where most samples went.
    var chosen: [Frame]? {
      guard let stacks = callStacks, let stack = stacks.first(where: { $0.threadAttributed == true }) ?? stacks.first,
            var frame = stack.callStackRootFrames?.max(by: { ($0.sampleCount ?? 0) < ($1.sampleCount ?? 0) })
      else { return nil }
      var out = [frame]
      while out.count < 128, let next = frame.subFrames?.max(by: { ($0.sampleCount ?? 0) < ($1.sampleCount ?? 0) }) {
        out.append(next)
        frame = next
      }
      return out
    }
  }

  private struct Stack: Decodable {
    let threadAttributed: Bool?
    let callStackRootFrames: [Frame]?
  }

  private struct Frame: Decodable {
    let binaryName: String?
    let binaryUUID: String?
    let offsetIntoBinaryTextSegment: UInt64?
    let sampleCount: Int?
    let subFrames: [Frame]?
  }

  private indirect enum Value: Decodable {
    case null, bool(Bool), number(Double), string(String), list([Value]), object([String: Value])

    init(from decoder: any Decoder) throws {
      let c = try decoder.singleValueContainer()
      if c.decodeNil() { self = .null } else if let b = try? c.decode(Bool.self) { self = .bool(b) } else if let n = try? c.decode(Double.self) {
        self = .number(n)
      } else if let s = try? c.decode(String.self) { self = .string(s) } else if let l = try? c.decode([Value].self) { self = .list(l) } else {
        self = .object(try c.decode([String: Value].self))
      }
    }

    var text: String? {
      switch self {
      case let .bool(b): "\(b)"
      case let .number(n): n == n.rounded() && abs(n) < 1e15 ? String(Int64(n)) : "\(n)"
      case let .string(s): s
      default: nil
      }
    }
  }
}
