import CoreHTTP
import Foundation
import MetricKit

/// Hands what MetricKit reports to `SystemReports`, which keeps it with the log that Settings shares. The system delivers a
/// day's numbers about once a day and a crash or hang report at the next launch; what it delivered before this process is
/// read once at the start, and kept once.
final class SystemReporting: NSObject, MXMetricManagerSubscriber, Sendable {
  let reports: SystemReports

  init(_ reports: SystemReports) {
    self.reports = reports
    super.init()
  }

  func start() {
    let manager = MXMetricManager.shared
    manager.add(self)
    let past = manager.pastDiagnosticPayloads.map { $0.jsonRepresentation() }
    let days = manager.pastPayloads.map { $0.jsonRepresentation() }
    take(diagnostics: past, metrics: days)
  }

  func didReceive(_ payloads: [MXMetricPayload]) { take(diagnostics: [], metrics: payloads.map { $0.jsonRepresentation() }) }

  func didReceive(_ payloads: [MXDiagnosticPayload]) { take(diagnostics: payloads.map { $0.jsonRepresentation() }, metrics: []) }

  private func take(diagnostics: [Data], metrics: [Data]) {
    guard !diagnostics.isEmpty || !metrics.isEmpty else { return }
    Task.detached(priority: .utility) { [reports] in
      for d in diagnostics { await reports.add(diagnostics: d) }
      for m in metrics { await reports.add(metrics: m) }
    }
  }
}
