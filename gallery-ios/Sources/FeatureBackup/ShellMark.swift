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
