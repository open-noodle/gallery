import CoreAPI
import CoreModel
import Foundation

/// Fetches photos and adds them to the photo library (16.6). Belongs to a session: its end stops what runs and removes the files.
/// What an ended process had whole is saved by the next; what it had in parts is said to be interrupted.
public actor PhotoDownloads: Downloads {
  /// What the journal has of one.
  private struct Entry: Codable {
    let id: RemoteId
    let name: String
    let isVideo: Bool
    let motion: RemoteId?
  }

  public nonisolated let all = LiveValue<[Download]>([])
  private let folder: URL
  private let saver: any PhotoSaver
  private let source: @Sendable (Session) -> any FileSource
  /// Photos that are in the library now.
  private let onSaved: @Sendable ([DeviceKey]) async -> Void
  /// Keeps the app running for a moment when it is left, and says when that is over.
  private let keepsRunning: @Sendable () async -> @Sendable () -> Void
  private let log: any AppLog
  private let atOnce: Int
  private let pause: Double
  private var files: FileManager { .default }

  private var session: Session?
  private var entries: [RemoteId: Entry] = [:]
  private var waiting: [RemoteId] = []
  private var running: [RemoteId: Task<Void, Never>] = [:]
  private var permission: Task<Bool, Never>?

  public init(
    _ folder: URL, saver: any PhotoSaver, log: any AppLog, atOnce: Int = 3, pause: Double = 1,
    keepsRunning: @escaping @Sendable () async -> @Sendable () -> Void = { {} },
    onSaved: @escaping @Sendable ([DeviceKey]) async -> Void, source: @escaping @Sendable (Session) -> any FileSource
  ) {
    self.folder = folder
    self.saver = saver
    self.log = log
    self.atOnce = atOnce
    self.pause = pause
    self.keepsRunning = keepsRunning
    self.onSaved = onSaved
    self.source = source
  }

  // MARK: The session

  /// Of `session` from here on. Call it at every start and sign-in; the same one again changes nothing.
  public func begin(_ session: Session) async {
    if self.session == session { return }
    await stop()
    self.session = session
    let kept = journal(session)
    for entry in kept {
      entries[entry.id] = entry
      let whole = files.fileExists(atPath: photo(entry).path) && (entry.motion == nil || files.fileExists(atPath: video(entry).path))
      put(entry, whole ? .waiting : .failed(.interrupted))
      if whole { waiting.append(entry.id) } else { try? files.removeItem(at: place(entry.id)) }
    }
    write()
    fill()
  }

  /// Ends with the session, and takes its files along. They are the account's.
  public nonisolated var hook: SessionEndHook {
    SessionEndHook { [self] account, reason in
      await stop()
      if reason.clears.contains(.caches) { await remove(account) }
    }
  }

  private func remove(_ account: AccountKey) { try? files.removeItem(at: home(account)) }

  private func stop() async {
    session = nil
    waiting = []
    let tasks = Array(running.values)
    tasks.forEach { $0.cancel() }
    for task in tasks { await task.value }
    running = [:]
    entries = [:]
    all.set([])
  }

  // MARK: The port

  @discardableResult
  public func add(_ photos: [ViewerRow]) async -> Int {
    guard session != nil else { return 0 }
    var added = 0
    for photo in photos where photo.ref.device == nil {
      guard let id = photo.ref.remote, running[id] == nil, !waiting.contains(id) else { continue }
      let motion = photo.isVideo || ShareNames.isAndroidMotion(photo.name) ? nil : photo.motion
      let entry = Entry(id: id, name: ShareNames.original(photo), isVideo: photo.isVideo, motion: motion)
      entries[id] = entry
      put(entry, .waiting)
      waiting.append(id)
      added += 1
    }
    if added > 0 {
      write()
      fill()
    }
    return added
  }

  public func cancel(_ id: RemoteId) async {
    waiting.removeAll { $0 == id }
    if let task = running[id] {
      task.cancel()
      await task.value
    }
    forget(id)
  }

  public func retry(_ id: RemoteId) async {
    guard let entry = entries[id], running[id] == nil, !waiting.contains(id) else { return }
    permission = nil
    put(entry, .waiting)
    waiting.append(id)
    fill()
  }

  public func clear() async {
    waiting = []
    let tasks = Array(running.values)
    tasks.forEach { $0.cancel() }
    for task in tasks { await task.value }
    for id in all.value.map(\.id) { forget(id) }
  }

  private func forget(_ id: RemoteId) {
    entries[id] = nil
    try? files.removeItem(at: place(id))
    all.update { $0.removeAll { $0.id == id } }
    write()
  }

  // MARK: Running

  private func fill() {
    while running.count < atOnce, !waiting.isEmpty, let session {
      let id = waiting.removeFirst()
      guard let entry = entries[id] else { continue }
      running[id] = Task { await self.run(entry, session) }
    }
  }

  private func run(_ entry: Entry, _ session: Session) async {
    let done = await keepsRunning()
    defer { done() }
    do {
      try await get(entry, session)
      // Ended meanwhile: nothing goes into the library.
      try Task.checkCancellation()
      put(entry, .saving)
      let key = try await save(entry)
      // Not a part of the task: what is in the library is hashed, whatever was cancelled meanwhile.
      if let key { await Task.detached { [onSaved] in await onSaved([key]) }.value }
      entries[entry.id] = nil
      try? files.removeItem(at: place(entry.id))
      put(entry, .saved)
    } catch {
      if !Task.isCancelled {
        let problem = Self.problem(error)
        log.warning("download", "not saved: \(problem.rawValue)", error)
        put(entry, .failed(problem))
      }
    }
    running[entry.id] = nil
    write()
    fill()
  }

  private func get(_ entry: Entry, _ session: Session) async throws {
    guard await mayAdd() else { throw SaveError.notAllowed }
    try files.createDirectory(at: photo(entry).deletingLastPathComponent(), withIntermediateDirectories: true)
    let fetcher = FileFetcher(source: source(session), pause: pause)
    let share = entry.motion == nil ? 1.0 : 0.5
    put(entry, .running(nil))
    try await get(.original(entry.id, edited: true), photo(entry), fetcher, entry, from: 0, share: share)
    guard let motion = entry.motion else { return }
    try await get(.original(motion, edited: false), video(entry), fetcher, entry, from: 0.5, share: share)
  }

  /// Whole under its own name, so that a file that is there is whole.
  private func get(
    _ file: RemoteFile, _ url: URL, _ fetcher: FileFetcher, _ entry: Entry, from start: Double, share: Double
  ) async throws {
    if files.fileExists(atPath: url.path) { return }
    let part = url.appendingPathExtension("part")
    try await fetcher.fetch(file, to: part) { [all] come, total in
      guard let total, total > 0 else { return }
      let now = start + share * min(1, Double(come) / Double(total))
      // Once for every hundredth.
      all.update { list in
        guard let i = list.firstIndex(where: { $0.id == entry.id }) else { return }
        if case let .running(before?) = list[i].state, Int(before * 100) >= Int(now * 100) { return }
        if case .running = list[i].state { list[i].state = .running(now) }
      }
    }
    try files.moveItem(at: part, to: url)
  }

  private func save(_ entry: Entry) async throws -> DeviceKey? {
    let image = photo(entry)
    if entry.isVideo { return try await saver.save(.video(image), name: entry.name) }
    if entry.motion != nil {
      do {
        return try await saver.save(.livePhoto(image: image, video: video(entry)), name: entry.name)
      } catch SaveError.refused {
        // Not the halves of one Live Photo, as of an Android motion photo: the picture alone.
      }
    }
    return try await saver.save(.image(image), name: entry.name)
  }

  /// Asked once for all that were added together.
  private func mayAdd() async -> Bool {
    if let permission { return await permission.value }
    let asking = Task { [saver] in await saver.mayAdd() }
    permission = asking
    let answer = await asking.value
    if !answer { permission = nil }
    return answer
  }

  private static func problem(_ error: any Error) -> DownloadProblem {
    switch error {
    case SaveError.notAllowed: .notAllowed
    case SaveError.noSpace: .noSpace
    case SaveError.refused: .refused
    case AppError.offline, AppError.unreachable, AppError.unverifiedNetwork, AppError.localNetworkNotAllowed: .offline
    case AppError.gone, AppError.forbidden: .gone
    case is URLError, is FileFetcher.Short: .offline
    case let error as CocoaError where error.code == .fileWriteOutOfSpace: .noSpace
    default: .failed
    }
  }

  private func put(_ entry: Entry, _ state: Download.State) {
    all.update { list in
      if let i = list.firstIndex(where: { $0.id == entry.id }) {
        list[i].state = state
      } else {
        list.append(Download(id: entry.id, name: entry.name, state: state))
      }
    }
  }

  // MARK: On the disk

  private func home(_ account: AccountKey) -> URL { folder.appendingPathComponent("\(account.userId)-\(account.local)") }
  private var home: URL { session.map { home($0.account) } ?? folder.appendingPathComponent("nobody") }
  private func place(_ id: RemoteId) -> URL { home.appendingPathComponent(id.description) }

  /// The library reads the type of a file from its name, and calls the photo by it.
  private func photo(_ entry: Entry) -> URL { place(entry.id).appendingPathComponent("photo").appendingPathComponent(entry.name) }
  private func video(_ entry: Entry) -> URL { place(entry.id).appendingPathComponent("moving.mov") }

  private func journal(_ session: Session) -> [Entry] {
    let url = home(session.account).appendingPathComponent("journal.json")
    return (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode([Entry].self, from: $0) } ?? []
  }

  private func write() {
    guard session != nil else { return }
    do {
      var attributes: [FileAttributeKey: Any] = [:]
      #if os(iOS)
        attributes[.protectionKey] = FileProtectionType.completeUntilFirstUserAuthentication
      #endif
      try files.createDirectory(at: home, withIntermediateDirectories: true, attributes: attributes)
      var here = folder
      var values = URLResourceValues()
      values.isExcludedFromBackup = true
      try here.setResourceValues(values)
      // What failed may be tried again in this process, and is over in the next.
      let data = try JSONEncoder().encode(all.value.filter { !$0.state.isOver }.compactMap { entries[$0.id] })
      try data.write(to: home.appendingPathComponent("journal.json"), options: .atomic)
    } catch {
      log.warning("download", "the journal cannot be written", error)
    }
  }
}
