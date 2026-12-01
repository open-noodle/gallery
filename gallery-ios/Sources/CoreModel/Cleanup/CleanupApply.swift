// Applying marks (39.3): the questions before, the requests, and what came of them.

/// What has to be confirmed before anything is trashed.
public struct CleanupTrashCheck: Hashable, Sendable {
  public let trashCount: Int
  /// In a shared space too, so they go for its members as well.
  public let inSpaces: Int
  /// From an external library: its next scan may bring the file back, and no space is freed.
  public let external: Int
  public let trashEnabled: Bool

  public init(trashCount: Int, inSpaces: Int, external: Int, trashEnabled: Bool) {
    self.trashCount = trashCount
    self.inSpaces = inSpaces
    self.external = external
    self.trashEnabled = trashEnabled
  }

  /// With the trash off it is for good, so it is always asked.
  public var needsConfirmation: Bool { trashCount > 0 && (!trashEnabled || inSpaces > 0 || external > 0) }
}

public struct CleanupProgress: Hashable, Sendable {
  public let done: Int
  public let total: Int
  public init(done: Int, total: Int) {
    self.done = done
    self.total = total
  }
}

public struct CleanupApplied: Sendable {
  public enum Status: Hashable, Sendable {
    case applied
    /// Declined: nothing was sent.
    case cancelled
    /// It could not be asked what has to be confirmed: nothing was sent.
    case lookupFailed
    /// Part of it went through; the rest is still pending.
    case failed
  }

  public var status: Status
  /// What the server trashed, which is what Undo brings back.
  public var trashed: [String] = []
  public var favorited = 0
  public var kept = 0
  public var skipped: [CleanupSkipped] = []
  /// Every id of a request that went through, those skipped included.
  public var ids: Set<String> = []
  public var progress = CleanupProgress(done: 0, total: 0)
  public var error: AppError?
  public var canUndoTrash = false
  public var dayCompleted = false
}

/// Asked once before a trash that needs it. Without anyone to ask the answer is no.
public typealias CleanupConfirm = @MainActor (CleanupTrashCheck) async -> Bool

extension CleanupCommit {
  /// Lists of at most 1000 ids, the same part of each list in one request. Only the last one may say that the day is done,
  /// and one is sent for that alone.
  public static func requests(
    _ queue: CleanupQueue, trash: [String], favorite: [String], keep: [String], completeMonthDay: Int?
  ) -> [CleanupCommit] {
    let lists = [chunked(trash), chunked(favorite), chunked(keep)]
    let count = max(lists.map(\.count).max() ?? 0, completeMonthDay == nil ? 0 : 1)
    func part(_ list: [[String]], _ at: Int) -> [String] { at < list.count ? list[at] : [] }
    return (0..<count).map { at in
      var request = CleanupCommit(queue)
      request.trash = part(lists[0], at)
      request.favorite = part(lists[1], at)
      request.keep = part(lists[2], at)
      request.completeMonthDay = at == count - 1 ? completeMonthDay : nil
      return request
    }
  }

  var ids: [String] { trash + favorite + keep }
}

extension CleanupServer {
  func check(_ trash: [String], trashEnabled: Bool) async throws -> CleanupTrashCheck {
    let found = try await lookUp(trash)
    return CleanupTrashCheck(
      trashCount: trash.count, inSpaces: found.inSpaces.count, external: found.external.count, trashEnabled: trashEnabled
    )
  }

  /// Nil to go ahead. Nothing is committed without the answer, and nothing is asked when nothing is trashed.
  func refusal(_ trash: [String], trashEnabled: Bool, _ confirm: CleanupConfirm?) async -> CleanupApplied? {
    guard !trash.isEmpty else { return nil }
    let check: CleanupTrashCheck
    do {
      check = try await self.check(trash, trashEnabled: trashEnabled)
    } catch {
      return CleanupApplied(status: .lookupFailed, error: appError(error))
    }
    guard check.needsConfirmation else { return nil }
    if let confirm, await confirm(check) { return nil }
    return CleanupApplied(status: .cancelled)
  }

  /// Takes exactly what was trashed back out. Nothing with the trash off.
  func undoTrash(_ applied: CleanupApplied) async throws -> Set<String> {
    guard applied.canUndoTrash else { return [] }
    try await restore(applied.trashed)
    return Set(applied.trashed)
  }
}

func appError(_ error: any Error) -> AppError { error as? AppError ?? .bug(error) }
