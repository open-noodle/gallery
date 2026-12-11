import CoreModel
import CryptoKit
import Foundation
import Synchronization

/// Hand-overs from the share extension to the app, in the app group (31.1). One folder each, named by its id:
///
/// - the forms, `0`, `1` and so on, and a small picture of each, `0.jpg`;
/// - `manifest.json`, written last and whole: before it the folder is a copy that may never end, and nobody sends from it;
/// - `outcome-0.json` and so on, what the system's background session heard, written by whichever process heard it;
/// - `done-0.json` and so on, written by the app once its journal has the end, so a new process does not send it again.
///
/// The folders are never renamed: the system may be reading a form while the app looks. Everything is readable after the first
/// unlock, so the app can finish on a locked phone, and nothing of it is in a backup of the device.
public struct ShareInbox: Sendable {
  public let root: URL

  public init(_ root: URL) { self.root = root }

  /// How long a copy may take before it counts as abandoned.
  public static let abandonedAfter: TimeInterval = 86_400

  public func folder(_ id: String) -> URL { root.appendingPathComponent(id, isDirectory: true) }
  public func form(_ id: String, _ item: ShareItem) -> URL { folder(id).appendingPathComponent(item.file) }
  public func picture(_ id: String, _ item: ShareItem) -> URL { folder(id).appendingPathComponent(item.file + ".jpg") }

  // The extension

  /// A new, empty hand-over for `account`.
  public func draft(_ account: AccountKey, freeSpace: @escaping @Sendable () -> Int64) throws -> ShareDraft {
    try Self.makeFolder(root)
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    var excluded = root
    try? excluded.setResourceValues(values)
    let id = UUID().uuidString
    try Self.makeFolder(folder(id))
    return ShareDraft(self, id: id, account: account, freeSpace: freeSpace)
  }

  // The app

  /// Every finished hand-over, oldest first. Another account's, an unreadable one and one that breaks a limit are removed: none
  /// of them will ever be sent.
  public func waiting(_ account: AccountKey) -> [ShareManifest] {
    var out: [ShareManifest] = []
    for id in ids() {
      guard let data = try? Data(contentsOf: folder(id).appendingPathComponent(ShareManifest.fileName)) else { continue }
      guard let manifest = try? ShareManifest.read(data), manifest.id == id, manifest.account == account, isWhole(manifest) else {
        remove(id)
        continue
      }
      out.append(manifest)
    }
    return out.sorted { ($0.createdAt, $0.id) < ($1.createdAt, $1.id) }
  }

  /// Whether a hand-over waits for anybody at all.
  public var isEmpty: Bool { ids().isEmpty }

  /// Every form has the length its manifest says.
  private func isWhole(_ manifest: ShareManifest) -> Bool {
    manifest.items.allSatisfy { item in
      let size = (try? FileManager.default.attributesOfItem(atPath: form(manifest.id, item).path)[.size] as? NSNumber)??.int64Value
      return size == item.formLength(manifest.boundary)
    }
  }

  public func outcome(_ id: String, _ item: ShareItem) -> ShareOutcome? {
    read(folder(id).appendingPathComponent("outcome-\(item.file).json"))
  }

  public func write(_ outcome: ShareOutcome, _ id: String, file: String) throws {
    guard file.wholeMatch(of: /[0-9]{1,3}/) != nil, FileManager.default.fileExists(atPath: folder(id).path) else { return }
    try Self.write(JSONEncoder().encode(outcome), to: folder(id).appendingPathComponent("outcome-\(file).json"))
  }

  public func end(_ id: String, _ item: ShareItem) -> ShareEnd? { read(folder(id).appendingPathComponent("done-\(item.file).json")) }

  public func setEnd(_ end: ShareEnd, _ id: String, _ item: ShareItem) throws {
    try Self.write(JSONEncoder().encode(end), to: folder(id).appendingPathComponent("done-\(item.file).json"))
  }

  /// Everything of it.
  public func remove(_ id: String) { try? FileManager.default.removeItem(at: folder(id)) }

  /// Copies that never ended, and what is no hand-over at all.
  public func sweep(now: Date = Date()) {
    let files = FileManager.default
    for name in (try? files.contentsOfDirectory(atPath: root.path)) ?? [] {
      let url = root.appendingPathComponent(name)
      guard UUID(uuidString: name)?.uuidString == name else {
        try? files.removeItem(at: url)
        continue
      }
      if files.fileExists(atPath: url.appendingPathComponent(ShareManifest.fileName).path) { continue }
      let changed = (try? files.attributesOfItem(atPath: url.path)[.modificationDate] as? Date) ?? .distantPast
      if now.timeIntervalSince(changed) > Self.abandonedAfter || changed > now.addingTimeInterval(Self.abandonedAfter) {
        try? files.removeItem(at: url)
      }
    }
  }

  /// Everything, also what is being copied now: on sign-out nothing of the account stays.
  public func clear() {
    for id in (try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? [] {
      try? FileManager.default.removeItem(at: root.appendingPathComponent(id))
    }
  }

  private func ids() -> [String] {
    ((try? FileManager.default.contentsOfDirectory(atPath: root.path)) ?? []).filter { UUID(uuidString: $0)?.uuidString == $0 }
  }

  private func read<T: Decodable>(_ url: URL) -> T? {
    guard let data = try? Data(contentsOf: url), data.count <= 128 * 1024, isShallowJSON(data) else { return nil }
    return try? JSONDecoder().decode(T.self, from: data)
  }

  static var protection: [FileAttributeKey: Any] {
    #if os(iOS)
    [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
    #else
    [:]
    #endif
  }

  static func makeFolder(_ url: URL) throws {
    try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true, attributes: protection)
  }

  static func write(_ data: Data, to url: URL) throws {
    try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
  }
}

/// What the system's background session heard of one form.
public struct ShareOutcome: Codable, Hashable, Sendable {
  /// Nil: no answer, or one from something that is not the server.
  public let code: Int?
  public let body: Data

  public init(code: Int?, body: Data) {
    self.code = code
    self.body = body
  }

  public var answer: ShareAnswer { code.map { ShareAnswer.read($0, body) } ?? .unknown }
}

/// How one item ended, as the app wrote it down.
public enum ShareEnd: Codable, Hashable, Sendable {
  case uploaded(String)
  case failed(String?)
}

/// A hand-over being copied. Removing an item removes its files; nothing is visible to the app before `commit`.
public final class ShareDraft: Sendable {
  public enum Refusal: Error, Equatable, Sendable { case tooMany, tooLarge, noSpace, unreadable, committed }

  private struct State {
    var items: [Int: ShareItem] = [:]
    var next = 0
    var isOver = false
  }

  public let inbox: ShareInbox
  public let id: String
  public let account: AccountKey
  public let boundary = ShareForm.newBoundary()
  private let freeSpace: @Sendable () -> Int64
  private let state = Mutex(State())

  init(_ inbox: ShareInbox, id: String, account: AccountKey, freeSpace: @escaping @Sendable () -> Int64) {
    self.inbox = inbox
    self.id = id
    self.account = account
    self.freeSpace = freeSpace
  }

  public var items: [ShareItem] { state.withLock { $0.items.sorted { $0.key < $1.key }.map(\.value) } }

  /// Copies `source` into a form, hashing it on the way. `fields` come before the file. `onCopied` hears the bytes copied so
  /// far. Throws `Refusal`, or `CancellationError`.
  public func add(
    _ source: URL, name: String, kind: ShareItem.Kind, isPairedVideo: Bool = false,
    fields: [(String, String)] = [], onCopied: (Int64) -> Void = { _ in }
  ) throws -> ShareItem {
    let size = ((try? FileManager.default.attributesOfItem(atPath: source.path)[.size]) as? NSNumber)?.int64Value
    guard let size else { throw Refusal.unreadable }
    let file = try state.withLock { state -> String in
      if state.isOver { throw Refusal.committed }
      guard state.items.count < ShareLimits.items else { throw Refusal.tooMany }
      guard size <= ShareLimits.fileBytes, state.items.values.reduce(0, { $0 + $1.size }) + size <= ShareLimits.totalBytes else {
        throw Refusal.tooLarge
      }
      defer { state.next += 1 }
      return "\(state.next)"
    }
    if freeSpace() - size - ShareLimits.headBytes < ShareLimits.keepFree { throw Refusal.noSpace }
    let url = inbox.folder(id).appendingPathComponent(file)
    let clean = ShareManifest.cleanName(name, fallback: "\(file).\(kind == .video ? "mov" : "jpg")")
    do {
      // The checksum is the file's, known only once it is read: the form carries none, the request header does.
      let head = ShareForm.head(fields, fileName: clean, boundary: boundary)
      guard Int64(head.count) <= ShareLimits.headBytes else { throw Refusal.unreadable }
      let sha1 = try copy(source, into: url, head: head, size: size, onCopied: onCopied)
      let item = ShareItem(
        file: file, name: clean, kind: kind, size: size, offset: Int64(head.count), sha1: sha1, isPairedVideo: isPairedVideo)
      try state.withLock { state in
        if state.isOver { throw Refusal.committed }
        state.items[Int(file) ?? 0] = item
      }
      return item
    } catch {
      try? FileManager.default.removeItem(at: url)
      throw error
    }
  }

  /// A small picture for the list, made by whoever can read the original.
  public func setPicture(_ jpeg: Data, of item: ShareItem) {
    guard jpeg.count <= 512 * 1024 else { return }
    try? ShareInbox.write(jpeg, to: inbox.picture(id, item))
  }

  public func remove(_ item: ShareItem) {
    state.withLock { _ = $0.items.removeValue(forKey: Int(item.file) ?? -1) }
    try? FileManager.default.removeItem(at: inbox.form(id, item))
    try? FileManager.default.removeItem(at: inbox.picture(id, item))
  }

  /// From now on it is the app's. Throws when nothing is left to hand over.
  @discardableResult
  public func commit(isSent: Bool, now: Date = Date()) throws -> ShareManifest {
    let items = try state.withLock { state in
      if state.isOver { throw Refusal.committed }
      state.isOver = true
      return state.items.sorted { $0.key < $1.key }.map(\.value)
    }
    let manifest = ShareManifest(
      id: id, account: account, createdAt: Int64(now.timeIntervalSince1970 * 1000), boundary: boundary, isSent: isSent,
      items: items
    )
    do {
      try manifest.check()
      try ShareInbox.write(JSONEncoder().encode(manifest), to: inbox.folder(id).appendingPathComponent(ShareManifest.fileName))
    } catch {
      discard()
      throw error
    }
    return manifest
  }

  /// Cancelled: nothing of it stays.
  public func discard() {
    state.withLock { $0.isOver = true }
    inbox.remove(id)
  }

  private func copy(_ source: URL, into url: URL, head: Data, size: Int64, onCopied: (Int64) -> Void) throws -> String {
    guard FileManager.default.createFile(atPath: url.path, contents: nil, attributes: ShareInbox.protection) else {
      throw Refusal.noSpace
    }
    guard let input = try? FileHandle(forReadingFrom: source) else { throw Refusal.unreadable }
    defer { try? input.close() }
    let output = try FileHandle(forWritingTo: url)
    defer { try? output.close() }
    var sha1 = Insecure.SHA1(), copied: Int64 = 0
    do {
      try output.write(contentsOf: head)
      while true {
        if Task.isCancelled { throw CancellationError() }
        let chunk = try autoreleasepool { try input.read(upToCount: 1 << 20) } ?? Data()
        if chunk.isEmpty { break }
        copied += Int64(chunk.count)
        // A file that grows while it is read is not the one that was measured.
        if copied > size { throw Refusal.unreadable }
        sha1.update(data: chunk)
        try output.write(contentsOf: chunk)
        onCopied(copied)
      }
      guard copied == size else { throw Refusal.unreadable }
      try output.write(contentsOf: ShareForm.tail(boundary))
      try output.synchronize()
    } catch let error as Refusal {
      throw error
    } catch is CancellationError {
      throw CancellationError()
    } catch {
      // Writing failed: the disk is full, whatever the error says.
      throw freeSpace() < ShareLimits.keepFree ? Refusal.noSpace : Refusal.unreadable
    }
    return sha1.finalize().map { String(format: "%02x", $0) }.joined()
  }
}
