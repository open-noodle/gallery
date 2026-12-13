import GalleryStrings
import UIDesign

extension FeatureBackup.BackupMark {
  /// As the shell's header draws it. Its picture has no failing: what fails needs looking at, as attention does.
  public var shown: UIDesign.BackupMark {
    switch self {
    case .off: .off
    case .working: .working
    case .waiting: .waiting
    case .attention, .failing: .attention
    case .done: .done
    }
  }
}

extension Strings {
  /// While the picture has its "!": the one sentence and what to press, for the account sheet to say first. Without them the
  /// mark was a worry with nothing behind it.
  public func backupTrouble(_ said: Said, now: Int64) -> BackupTrouble? {
    guard mark(said)?.shown == .attention else { return nil }
    return BackupTrouble(text: sentence(said, now), action: said.remedy.map(label) ?? self(S.backup_look))
  }
}
