import CoreAPI
import CoreModel
import Foundation
import Observation

// Free up space (33): choose what stays, look at what may go, and have the system take that out of the photo library. Nothing
// goes that the server does not have byte for byte when it goes (`FreeUpRemoval`), and the system asks first.

/// The steps of the page.
public enum FreeUpStage: Hashable, Sendable {
  case choosing
  case scanning
  /// Nil: it is not known yet what the server has, so nothing is offered.
  case found(FreeUpScan?)
  case removing(checked: Int, of: Int)
  /// `skipped` is the scan without its photos: what stayed before anything was checked.
  case done(FreeUpOutcome, skipped: FreeUpScan)
}

@MainActor @Observable
public final class FreeUpModel {
  /// The presets of the Flutter app, in days.
  public static let presets = [30, 60, 90, 365, 730, 1095]
  /// Albums of messaging apps keep their photos on first use (33.2), as in the Flutter app.
  static let messaging = ["whatsapp", "telegram", "signal", "messenger", "viber", "wechat", "line"]

  public var rules: FreeUpRules { didSet { if rules != oldValue, !isBusy { stage = .choosing } } }
  public private(set) var stage = FreeUpStage.choosing
  private var albumsChosen = false

  @ObservationIgnored private let source: (any FreeUpSource)?
  @ObservationIgnored private let deletion: any DeviceDeletion
  @ObservationIgnored private let now: @Sendable () -> Int64
  @ObservationIgnored private let batch: Int

  public init(
    source: (any FreeUpSource)?, deletion: any DeviceDeletion, now: @escaping @Sendable () -> Int64, batch: Int = FreeUpRemoval.batch
  ) {
    self.source = source
    self.deletion = deletion
    self.now = now
    self.batch = batch
    rules = FreeUpRules(before: now() - Int64(Self.presets[0]) * 86_400_000)
  }

  /// Shown at all: there is something to read, and deleting photos of this device is on.
  public var isOffered: Bool { source != nil && deletion.isAllowed }

  public var isBusy: Bool {
    switch stage {
    case .scanning, .removing: true
    default: false
    }
  }

  /// Taken `days` days back from now.
  public func keep(days: Int) { rules.before = now() - Int64(days) * 86_400_000 }

  /// The preset the cutoff is, to the day.
  public var preset: Int? {
    Self.presets.first { abs(rules.before - (now() - Int64($0) * 86_400_000)) < 86_400_000 }
  }

  /// The first time albums are known, those of messaging apps are kept.
  public func albumsKnown(_ albums: [DeviceAlbum]) {
    guard !albumsChosen, !albums.isEmpty else { return }
    albumsChosen = true
    let names = albums.filter { album in Self.messaging.contains { album.name.lowercased().contains($0) } }.map(\.id)
    rules.keptAlbums.formUnion(names)
  }

  public func scan() async {
    guard isOffered, let source, !isBusy else { return }
    stage = .scanning
    let found = try? await source.scan(rules)
    stage = .found(found)
  }

  /// What the scan found, after the user confirmed. Each photo is read again and the server asked again, then the system asks.
  public func remove() async {
    guard case let .found(scan?) = stage, !scan.photos.isEmpty else { return }
    let keys = scan.photos.map(\.device), total = keys.count
    stage = .removing(checked: 0, of: total)
    let outcome = await FreeUpRemoval.remove(keys, with: deletion, batch: batch) { checked in
      Task { @MainActor [weak self] in
        guard let self, case .removing = self.stage else { return }
        self.stage = .removing(checked: checked, of: total)
      }
    }
    stage = .done(outcome, skipped: FreeUpScan(partsNotUploaded: scan.partsNotUploaded, notOnServer: scan.notOnServer))
  }

  /// Back to the choices, as after a removal.
  public func again() { if !isBusy { stage = .choosing } }
}
