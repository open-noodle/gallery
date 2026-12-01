// Which photos of an album stand for their stack (13, 17): the rule of the server's `withAlbumStackCollapse` and the Flutter
// app's `album_stack_collapse.dart`, over rows already chosen. A query that says the same in SQL is tested against it.

public struct AlbumStack: Hashable, Sendable {
  public let owner: RemoteId
  public let primary: RemoteId
  public init(owner: RemoteId, primary: RemoteId) {
    self.owner = owner
    self.primary = primary
  }
}

/// A row the album shows: in it, not trashed, with a visibility and in a period that it shows.
public struct AlbumStackRow: Hashable, Sendable {
  public let id: RemoteId
  public let stack: RemoteId?
  /// `fileCreatedAt`, in milliseconds.
  public let createdAt: Int64
  public init(id: RemoteId, stack: RemoteId?, createdAt: Int64) {
    self.id = id
    self.stack = stack
    self.createdAt = createdAt
  }
}

/// True for rows hidden behind another of their stack: the primary shows where the album has it, else its earliest photo, by
/// id if two are as early. Only the viewer's own stacks collapse; those of others in a shared album stay as they are, and so
/// does a stack that is not known.
public func hiddenInStacks(_ rows: [AlbumStackRow], stacks: [RemoteId: AlbumStack], viewer: RemoteId?) -> [Bool] {
  func leads(_ a: AlbumStackRow, _ b: AlbumStackRow, _ primary: RemoteId) -> Bool {
    if a.id == primary || b.id == primary { return a.id == primary }
    return a.createdAt != b.createdAt ? a.createdAt < b.createdAt : (a.id.high, a.id.low) < (b.id.high, b.id.low)
  }
  func mine(_ row: AlbumStackRow) -> (id: RemoteId, stack: AlbumStack)? {
    guard let viewer, let id = row.stack, let stack = stacks[id], stack.owner == viewer else { return nil }
    return (id, stack)
  }
  var first: [RemoteId: AlbumStackRow] = [:]
  for row in rows {
    guard let own = mine(row) else { continue }
    if first[own.id].map({ leads(row, $0, own.stack.primary) }) ?? true { first[own.id] = row }
  }
  return rows.map { row in mine(row).map { first[$0.id]?.id != row.id } ?? false }
}
