import CoreAPI

/// The moment between two uploads. The engine's list of what is on its way empties when one upload ends and fills again
/// when the next begins, often a second later; shown as it is, the page lost its "On their way" rows, its speed line and its
/// sentence in that moment and got them back, and everything below moved each time (issue 1419). While more can go now, the
/// last uploads stay on the page for `hold` milliseconds; the next upload, or the end of the hold, replaces them.
struct BetweenUploads: Equatable, Sendable {
  /// Milliseconds.
  static let hold: Int64 = 3000

  /// What was last shown as on its way, and since when the engine has said nothing is.
  private var shown: [RunningUpload] = []
  private var emptySince: Int64?

  /// The status to show for `status` at `now`, and when to ask again (epoch milliseconds) if it holds.
  mutating func show(_ status: BackupStatus, now: Int64) -> (status: BackupStatus, askAgainAt: Int64?) {
    guard status.running.isEmpty else {
      shown = status.running
      emptySince = nil
      return (status, nil)
    }
    guard !shown.isEmpty, moreCanGo(status) else { return clear(status) }
    let since = emptySince ?? now
    emptySince = since
    guard now - since < Self.hold else { return clear(status) }
    var held = status
    held.running = shown.map { upload in
      var upload = upload
      upload.speed = 0
      return upload
    }
    return (held, since + Self.hold)
  }

  private mutating func clear(_ status: BackupStatus) -> (status: BackupStatus, askAgainAt: Int64?) {
    shown = []
    emptySince = nil
    return (status, nil)
  }

  /// Nothing stands in the way and something is left to send, to download first or to read.
  private func moreCanGo(_ status: BackupStatus) -> Bool {
    guard status.reason == nil, let totals = status.totals else { return false }
    return totals.ready + totals.inCloud + totals.hashing > 0
  }
}
