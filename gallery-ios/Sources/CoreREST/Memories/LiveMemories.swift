import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Memories of the signed-in user: the server's, and where it cannot be asked what it said last and what was synced. Photos are as
/// they are known here, where they are. Nothing of one account's outlives it.
public final class LiveMemories: Memories {
  public let isOn = LiveValue(true)
  public let lane = LiveValue<[Memory]?>(nil)

  private let keeper: LaneKeeper
  private let sessions: any SessionPort
  private let local: any SyncedMemories
  private let transport: @Sendable (Session) -> any HTTPTransport
  private let today: @Sendable () -> CalendarDay
  private let now: @Sendable () -> Date
  private let onProblem: @Sendable (String, any Error) -> Void
  private let preferences: LiveValue<UserPreferences?>
  private let tasks = Mutex<[Task<Void, Never>]>([])

  /// `onProblem` is for the log.
  public convenience init(
    _ sessions: any SessionPort, link: LiveValue<ServerLink?>, sync: any SyncStatusPort, local: any SyncedMemories,
    cache: any ServerCache, transport: @escaping @Sendable (Session) -> any HTTPTransport,
    onProblem: @escaping @Sendable (String, any Error) -> Void = { _, _ in }
  ) {
    self.init(
      sessions, link: link, preferences: sync.preferences, status: sync.status, local: local, cache: cache, transport: transport,
      now: { Date() }, zone: { .autoupdatingCurrent }, rest: { try await Task.sleep(for: $0) }, onProblem: onProblem
    )
  }

  init(
    _ sessions: any SessionPort, link: LiveValue<ServerLink?>, preferences: LiveValue<UserPreferences?>, status: LiveValue<SyncStatus>,
    local: any SyncedMemories, cache: any ServerCache, transport: @escaping @Sendable (Session) -> any HTTPTransport,
    now: @escaping @Sendable () -> Date, zone: @escaping @Sendable () -> TimeZone,
    rest: @escaping @Sendable (Duration) async throws -> Void, onProblem: @escaping @Sendable (String, any Error) -> Void = { _, _ in }
  ) {
    self.sessions = sessions
    self.local = local
    self.transport = transport
    self.onProblem = onProblem
    self.preferences = preferences
    let today: @Sendable () -> CalendarDay = { CalendarDay(now(), in: zone()) }
    self.today = today
    self.now = now
    let keeper = LaneKeeper(sessions, link, local, cache, transport, today, lane, isOn, onProblem)
    self.keeper = keeper
    preferences.observe { [weak self] in self?.follow() }
    sessions.state.observe { keeper.forget() }
    follow()
    let state = sessions.state, dirty = Flag()
    tasks.withLock {
      $0 = [
        Task { for await _ in state.values() { await keeper.update() } },
        Task { [isOn] in
          var was = isOn.value
          for await now in isOn.values() where now != was {
            was = now
            await keeper.update(.unlessAsked)
          }
        },
        Task {
          // Whenever the server starts to answer.
          var was = false
          for await now in link.values() {
            let isUp = now?.state == .reachable && now?.isAvailable == true
            if isUp != was { await keeper.update(isUp ? .andIfThatFails : nil) }
            was = isUp
          }
        },
        Task {
          for await _ in local.memoryChanges() { dirty.isSet.store(true, ordering: .relaxed) }
        },
        Task {
          // A sync that changed a memory: the server has others now. Not with each of its commits.
          var completed = status.value.completedAt
          for await now in status.values() where now.completedAt != completed {
            completed = now.completedAt
            if dirty.isSet.exchange(false, ordering: .relaxed) { await keeper.update(.afterwards) }
          }
        },
        Task {
          for await _ in local.photoChanges() {
            await keeper.update()
            // A sync writes often.
            try? await rest(.seconds(1))
          }
        },
        Task {
          // Until a few seconds after midnight: the server's clock may be behind. Not in one piece, because a clock that is set,
          // another zone, and a phone that slept are not told.
          var told = today()
          while !Task.isCancelled {
            let next = told.adding(1).start(in: zone()).timeIntervalSince(now()) + 5
            do { try await rest(.seconds(min(max(next, 1), 60))) } catch { return }
            let day = today()
            if day != told { await keeper.update(.afterwards) }
            told = day
          }
        },
      ]
    }
  }

  deinit { tasks.withLock { $0.forEach { $0.cancel() } } }

  private func follow() { isOn.set((preferences.value ?? UserPreferences()).memories) }

  public func refresh() { Task { [keeper] in await keeper.update(.unlessAsked) } }

  public func page(saved: Bool, after cursor: MemoryCursor?) async throws -> MemoryPage {
    guard case let .active(session) = sessions.state.value else { throw AppError.unauthorized }
    guard isOn.value else { return MemoryPage([]) }
    let page = try await MemoryCalls(transport: transport(session)).page(saved: saved, after: cursor)
    let memories = try await local.shown(page.memories)
    // Not to whoever signed in meanwhile.
    guard sessions.state.value == .active(session) else { throw AppError.unauthorized }
    return MemoryPage(memories, next: page.next)
  }

  public func synced(saved: Bool) async -> [Memory] {
    guard let account = keeper.account, isOn.value else { return [] }
    do {
      return try await local.all(of: account, by: today(), saved: saved).map { $0.with(data: cleanedText(of: $0.data)) }.newRecapFirst(on: today())
    } catch {
      onProblem("synced memories cannot be read", error)
      return []
    }
  }

  public func one(_ id: RemoteId) async -> Memory? {
    guard let account = keeper.account else { return nil }
    do {
      return try await local.one(of: account, id).map { $0.with(data: cleanedText(of: $0.data)) }
    } catch {
      onProblem("a memory cannot be read", error)
      return nil
    }
  }

  public func markSeen(_ id: RemoteId) async {
    _ = await update(id, DTO.MemoryUpdateDto(seenAt: now().formatted(.iso8601)))
  }

  public func setSaved(_ id: RemoteId, _ on: Bool) async -> Bool { await update(id, DTO.MemoryUpdateDto(isSaved: on)) }

  /// The lane is asked for again: its order may be another now.
  private func update(_ id: RemoteId, _ change: DTO.MemoryUpdateDto) async -> Bool {
    guard case let .active(session) = sessions.state.value else { return false }
    do {
      try await MemoryCalls(transport: transport(session)).update(id, change)
    } catch {
      onProblem("a memory cannot be changed", error)
      return false
    }
    await keeper.update(.afterwards)
    return true
  }

  public func space(of photo: MemoryPhoto) async -> RemoteId? {
    guard let account = keeper.account, let id = photo.id, photo.facts.owner != account.userId else { return nil }
    do {
      return try await local.space(with: id, for: account.userId)
    } catch {
      // The jump happens either way.
      onProblem("a photo's space cannot be read", error)
      return nil
    }
  }
}

extension SyncedMemories {
  fileprivate func shown(_ memories: [ServerMemory]) async throws -> [Memory] {
    let known = try await known(memories.flatMap { $0.photos.map(\.id) })
    return memories.compactMap { $0.memory(known).map { $0.with(data: cleanedText(of: $0.data)) } }
  }
}

extension CalendarDay {
  /// Its first moment in `zone`, which is not midnight where a clock change skips that.
  func start(in zone: TimeZone) -> Date {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    let noon = Date(timeIntervalSince1970: Double(number) * 86_400 + 43_200 - Double(zone.secondsFromGMT()))
    return calendar.startOfDay(for: noon)
  }
}

private final class Flag: Sendable { let isSet = Atomic(false) }

/// The server's answer for a day, kept across restarts.
private struct KeptLane: Codable, Equatable, Sendable {
  var day: String
  var memories: [ServerMemory]
}

/// Asks, remembers and puts together. One thing at a time.
private actor LaneKeeper {
  private let sessions: any SessionPort
  private let link: LiveValue<ServerLink?>
  private let local: any SyncedMemories
  private let cache: any ServerCache
  private let transport: @Sendable (Session) -> any HTTPTransport
  private let today: @Sendable () -> CalendarDay
  private let lane: LiveValue<[Memory]?>
  private let isOn: LiveValue<Bool>
  private let onProblem: @Sendable (String, any Error) -> Void

  /// Whose the lane is. What another account saw is gone when the session has changed, not some time after.
  private nonisolated let shownFor = Mutex<AccountKey?>(nil)
  private var session: Session?
  private var said: KeptLane?
  /// Whether the cache was asked for what was said before.
  private var remembered = false
  private var hasFailed = false
  private var fetch: Task<Void, Never>?
  private var asksAgain = false
  private var asksIfThatFails = false
  private var isUpdating = false
  private var isDue = false

  private static let key = "memory-lane"
  /// A document of the cache, which is read whole.
  private static let mostBytes = 4 << 20

  init(
    _ sessions: any SessionPort, _ link: LiveValue<ServerLink?>, _ local: any SyncedMemories, _ cache: any ServerCache,
    _ transport: @escaping @Sendable (Session) -> any HTTPTransport, _ today: @escaping @Sendable () -> CalendarDay,
    _ lane: LiveValue<[Memory]?>, _ isOn: LiveValue<Bool>, _ onProblem: @escaping @Sendable (String, any Error) -> Void
  ) {
    self.sessions = sessions
    self.link = link
    self.local = local
    self.cache = cache
    self.transport = transport
    self.today = today
    self.lane = lane
    self.isOn = isOn
    self.onProblem = onProblem
  }

  /// Also after a 401, while what was synced is still shown.
  nonisolated var account: AccountKey? {
    switch sessions.state.value {
    case let .active(session): session.account
    case let .expired(account): account
    case .signedOut: nil
    }
  }

  nonisolated func forget() { shownFor.withLock { if $0 != nil, $0 != account { hide(&$0) } } }

  private nonisolated func hide(_ shown: inout AccountKey?) {
    shown = nil
    lane.set(nil)
  }

  private func show(_ memories: [Memory], to account: AccountKey) {
    shownFor.withLock { shown in
      guard account == self.account else { return hide(&shown) }
      shown = account
      lane.set(memories)
    }
  }

  /// What to do about a question that is on its way.
  enum Asking {
    /// Its answer is new enough.
    case unlessAsked
    /// It may have been asked too early to be answered.
    case andIfThatFails
    /// Its answer is out of date.
    case afterwards
  }

  /// Something that the lane is made of may have changed. `asking`: the server is asked.
  func update(_ asking: Asking? = nil) async {
    let now: Session? = if case let .active(active) = sessions.state.value { active } else { nil }
    if now != session {
      fetch?.cancel()
      fetch = nil
      asksAgain = false
      asksIfThatFails = false
      if now?.account != session?.account {
        said = nil
        remembered = false
      }
      hasFailed = false
      session = now
      if now != nil { ask() }
    } else if let asking {
      if fetch == nil { ask() } else if asking == .afterwards { asksAgain = true } else if asking == .andIfThatFails { asksIfThatFails = true }
    }
    if isUpdating {
      isDue = true
      return
    }
    isUpdating = true
    repeat {
      isDue = false
      await compose()
    } while isDue
    isUpdating = false
  }

  private func ask() {
    guard let session, isOn.value else { return }
    let day = today()
    fetch = Task { [sessions, transport] in
      do {
        let outcome = try await sessions.run(
          session, work: { try await MemoryCalls(transport: transport(session)).lane(day) },
          commit: { [self] memories in await answered(session, KeptLane(day: day.iso, memories: memories)) }
        )
        if outcome == .dropped { await failed(session, nil) }
      } catch {
        await failed(session, error)
      }
    }
  }

  private func answered(_ of: Session, _ new: KeptLane) async {
    guard of == session else { return }
    done(failed: false)
    remembered = true
    let isNew = new != said
    said = new
    if isNew, let text = try? JSONEncoder().encode(new), text.count <= Self.mostBytes {
      do {
        try await cache.write(of.account, Self.key, String(decoding: text, as: UTF8.self))
      } catch {
        onProblem("the memory lane cannot be kept", error)
      }
    }
    await update()
  }

  private func failed(_ of: Session, _ error: (any Error)?) async {
    guard of == session, !Task.isCancelled else { return }
    if let error { onProblem("the memory lane cannot be read", error) }
    done(failed: true)
    await update()
  }

  private func done(failed: Bool) {
    fetch = nil
    hasFailed = failed
    let again = asksAgain || failed && asksIfThatFails
    asksAgain = false
    asksIfThatFails = false
    if again { ask() }
  }

  private func compose() async {
    guard let account else { return forget() }
    guard isOn.value else { return show([], to: account) }
    if !remembered, said == nil {
      let kept = try? await cache.read(account, Self.key)
      if !remembered, said == nil, account == self.account {
        remembered = true
        said = kept.flatMap { isShallowJSON(Data($0.utf8)) ? try? JSONDecoder().decode(KeptLane.self, from: Data($0.utf8)) : nil }
      }
    }
    let day = today(), said = said, isToday = said?.day == day.iso
    // Asked for today and not answered yet: what comes is not guessed at, unless the server is known not to answer.
    if !isToday, !hasFailed, session != nil, link.value?.isAvailable != false { return }
    do {
      var memories: [Memory] = []
      if let said, isToday {
        memories = try await local.shown(said.memories)
      } else {
        memories = try await local.lane(of: account, on: day).map { $0.with(data: cleanedText(of: $0.data)) }
        // What it said before and still lasts: only there are those of somebody else's photos.
        let here = Set(memories.map(\.id))
        memories += try await local.shown((said?.memories ?? []).filter { !here.contains($0.id) && $0.isShown(on: day) })
      }
      if isOn.value { show(memories.newRecapFirst(on: day), to: account) }
    } catch {
      onProblem("the memory lane cannot be put together", error)
    }
  }
}
