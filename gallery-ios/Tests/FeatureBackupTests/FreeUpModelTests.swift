import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureBackup

/// Free up space (33): what the page offers and when, and how a removal goes in batches.
@MainActor
struct FreeUpModelTests {
  /// Answers the check as told and counts what the system is asked.
  final class Deletion: DeviceDeletion {
    struct State {
      var isAllowed = true
      var refused: [DeviceKey: CopyRefusal] = [:]
      var declines = false
      var checks: [[DeviceKey]] = []
      var removals: [[DeviceKey]] = []
    }

    let state = Mutex(State())
    var isAllowed: Bool { state.withLock { $0.isAllowed } }
    private let version = DeviceVersion(adjustedAt: nil, createdAt: 0, width: nil, height: nil, resourceName: "")

    func deleteEverywhere(_: [DeviceKey]) async -> CopyDeletion {
      Issue.record("Free up space never deletes without a check")
      return CopyDeletion()
    }

    func check(_ copies: [DeviceKey]) async -> CheckedCopies {
      state.withLock { state in
        state.checks.append(copies)
        var out = CheckedCopies()
        for key in copies {
          if let refusal = state.refused[key] { out.kept[key] = refusal } else { out.sure[key] = version }
        }
        return out
      }
    }

    func remove(_ checked: CheckedCopies) async -> CopyDeletion {
      state.withLock { state in
        if checked.sure.isEmpty { return CopyDeletion(kept: checked.kept) }
        state.removals.append(checked.sure.keys.sorted { $0.localIdentifier < $1.localIdentifier })
        if state.declines { return CopyDeletion(kept: checked.kept, declined: true) }
        return CopyDeletion(deleted: Set(checked.sure.keys), kept: checked.kept)
      }
    }
  }

  final class Source: FreeUpSource {
    let found: FreeUpScan?
    init(found: FreeUpScan?) { self.found = found }
    let asked = Mutex<[FreeUpRules]>([])
    func scan(_ rules: FreeUpRules) async throws -> FreeUpScan? {
      asked.withLock { $0.append(rules) }
      return found
    }
  }

  nonisolated private static let day: Int64 = 86_400_000
  nonisolated private static let now: Int64 = 1_000 * day

  private func keys(_ n: Int) -> [DeviceKey] { (1...n).map { DeviceKey("p\($0)") } }

  private func scan(_ n: Int, parts: Int = 0, missing: Int = 0) -> FreeUpScan {
    FreeUpScan(
      photos: keys(n).enumerated().map { FreeUpPhoto(device: $1, row: RowKey(low: Int64($0)), name: "\($0)", createdAt: 0, bytes: 10) },
      partsNotUploaded: parts, notOnServer: missing
    )
  }

  // MARK: The removal

  @Test func itGoesInBatchesEachCheckedBeforeTheSystemIsAsked() async {
    let deletion = Deletion()
    deletion.state.withLock { $0.refused = [DeviceKey("p2"): .notOnServer, DeviceKey("p5"): .differs] }
    let told = Mutex<[Int]>([])
    let photos = keys(5) + [DeviceKey("p1")]
    let outcome = await FreeUpRemoval.remove(photos, with: deletion, batch: 2, step: 1) { n in told.withLock { $0.append(n) } }
    #expect(outcome == FreeUpOutcome(deleted: 3, kept: [.notOnServer: 1, .differs: 1]))
    let (checks, removals) = deletion.state.withLock { ($0.checks, $0.removals) }
    #expect(checks == keys(5).map { [$0] }, "each once, a few at a time")
    #expect(removals == [[DeviceKey("p1")], [DeviceKey("p3"), DeviceKey("p4")]], "a batch with nothing that passed asks nothing")
    #expect(told.withLock { $0 } == [1, 2, 3, 4, 5])
  }

  @Test func aBatchDeclinedEndsItAndWhatWentBeforeIsCounted() async {
    let deletion = Deletion()
    let first = await FreeUpRemoval.remove(keys(2), with: deletion, batch: 2)
    #expect(first.deleted == 2)
    deletion.state.withLock { $0.declines = true }
    let outcome = await FreeUpRemoval.remove(keys(6), with: deletion, batch: 2)
    #expect(outcome.declined && outcome.deleted == 0)
    #expect(deletion.state.withLock { $0.removals.count } == 2, "the batches after it are neither checked nor asked")
    #expect(deletion.state.withLock { $0.checks.flatMap { $0 } }.count == 4)
  }

  @Test func offOrCancelledNothingIsAsked() async {
    let off = Deletion()
    off.state.withLock { $0.isAllowed = false }
    #expect(await FreeUpRemoval.remove(keys(3), with: off) == FreeUpOutcome())
    #expect(off.state.withLock { $0.checks.isEmpty && $0.removals.isEmpty })
    let deletion = Deletion()
    let task = Task { await FreeUpRemoval.remove(self.keys(3), with: deletion) }
    task.cancel()
    _ = await task.value
    #expect(deletion.state.withLock { $0.removals.isEmpty })
  }

  // MARK: The page

  @Test func itIsOfferedOnlyWithDeletionOnAndSomethingToRead() {
    let deletion = Deletion()
    #expect(FreeUpModel(source: Source(found: nil), deletion: deletion, now: { Self.now }).isOffered)
    #expect(!FreeUpModel(source: nil, deletion: deletion, now: { Self.now }).isOffered)
    #expect(!FreeUpModel(source: Source(found: nil), deletion: NoDeviceDeletion(), now: { Self.now }).isOffered)
  }

  @Test func theCutoffStartsAtThirtyDaysAndPresetsAreDays() {
    let model = FreeUpModel(source: Source(found: nil), deletion: Deletion(), now: { Self.now })
    #expect(model.rules.before == Self.now - 30 * Self.day && model.preset == 30 && model.rules.keepFavorites)
    model.keep(days: 365)
    #expect(model.rules.before == Self.now - 365 * Self.day && model.preset == 365)
    model.rules.before -= 3 * Self.day
    #expect(model.preset == nil)
  }

  private final class Kept: SettingsStore {
    let text = Mutex<String?>(nil)
    func read() -> String? { text.withLock { $0 } }
    func write(_ text: String) { self.text.withLock { $0 = text } }
  }

  /// U21: the cutoff and what stays are kept in the app's settings, so the next start of the app finds them. A preset stays that
  /// many days back from whenever the page is opened; a date picked by hand stays that date.
  @Test func theChoicesOutliveTheApp() {
    let store = Kept()
    let first = FreeUpModel(source: Source(found: nil), deletion: Deletion(), now: { Self.now }, kept: AppSettingsPort(store))
    first.keep(days: 365)
    first.rules.keepFavorites = false
    first.rules.keep = .videos
    first.rules.keptAlbums = ["h"]
    let later = Self.now + 10 * Self.day
    let again = FreeUpModel(source: Source(found: nil), deletion: Deletion(), now: { later }, kept: AppSettingsPort(store))
    #expect(again.rules == FreeUpRules(before: later - 365 * Self.day, keepFavorites: false, keep: .videos, keptAlbums: ["h"]))
    #expect(again.preset == 365)
    // The user's albums were chosen: messaging apps' are not added again.
    again.albumsKnown([DeviceAlbum(id: "w", name: "WhatsApp", kind: .user, count: 3)])
    #expect(again.rules.keptAlbums == ["h"])

    again.rules.before = Self.now - 1000 * Self.day
    let third = FreeUpModel(source: Source(found: nil), deletion: Deletion(), now: { later + Self.day }, kept: AppSettingsPort(store))
    #expect(third.rules.before == Self.now - 1000 * Self.day && third.preset == nil)
  }

  /// 33.2 (e): albums of messaging apps keep their photos on first use, and once the user chose, that choice stands.
  @Test func messagingAlbumsAreKeptOnFirstUseOnly() {
    let model = FreeUpModel(source: Source(found: nil), deletion: Deletion(), now: { Self.now })
    let albums = [
      DeviceAlbum(id: "w", name: "WhatsApp", kind: .user, count: 3), DeviceAlbum(id: "t", name: "Telegram Images", kind: .user, count: 1),
      DeviceAlbum(id: "h", name: "Holidays", kind: .user, count: 9),
    ]
    model.albumsKnown([])
    #expect(model.rules.keptAlbums.isEmpty)
    model.albumsKnown(albums)
    #expect(model.rules.keptAlbums == ["w", "t"])
    model.rules.keptAlbums.remove("w")
    model.albumsKnown(albums + [DeviceAlbum(id: "s", name: "Signal", kind: .user, count: 1)])
    #expect(model.rules.keptAlbums == ["t"])
  }

  @Test func whatWasFoundIsRemovedAfterwardsAndWhatStayedIsSaid() async {
    let deletion = Deletion()
    deletion.state.withLock { $0.refused = [DeviceKey("p3"): .inCloud] }
    let source = Source(found: scan(3, parts: 2, missing: 4))
    let model = FreeUpModel(source: source, deletion: deletion, now: { Self.now }, batch: 10)
    await model.remove()
    #expect(model.stage == .choosing && deletion.state.withLock { $0.checks.isEmpty }, "nothing before a scan")
    await model.scan()
    #expect(model.stage == .found(scan(3, parts: 2, missing: 4)) && source.asked.withLock { $0 } == [model.rules])
    await model.remove()
    let skipped = FreeUpScan(partsNotUploaded: 2, notOnServer: 4)
    #expect(model.stage == .done(FreeUpOutcome(deleted: 2, kept: [.inCloud: 1]), skipped: skipped))
    #expect(deletion.state.withLock { $0.removals } == [[DeviceKey("p1"), DeviceKey("p2")]])
    // Changing what stays starts again from the choices.
    model.rules.keepFavorites = false
    #expect(model.stage == .choosing)
  }

  @Test func beforeTheServerIsKnownNothingIsOffered() async {
    let model = FreeUpModel(source: Source(found: nil), deletion: Deletion(), now: { Self.now })
    await model.scan()
    #expect(model.stage == .found(nil))
    await model.remove()
    #expect(model.stage == .found(nil))
  }

  /// Backup's first screen says that backing up only copies, not that nothing is ever deleted from the device: Free up space
  /// does, when the user asks (U22).
  @Test func backupsFirstScreenPromisesNothingForTheWholeApp() {
    for locale in StringCatalog.shared.locales where ["en", "de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"].contains(locale.tag) {
      let words = StringCatalog.shared.strings(locale)
      #expect(words(S.backup_point_kept_text_ios).contains(words(S.free_up_space)), "\(locale.tag)")
    }
  }

  @Test func theWordsSayWhatWentWhatStayedAndWhy() {
    let tr = StringCatalog.shared.strings(.english)
    #expect(tr.count(S.free_up_space_parts_kept, 2).contains("RAW"))
    #expect(tr.count(S.free_up_space_not_backed_up, 1) == "1 photo is not on your server yet and stays")
    #expect(tr(S.free_up_space_recently_deleted).contains("Recently Deleted"))
    #expect(tr(S.action_remove_copies_alert).contains("iCloud") && tr(S.action_remove_copies_alert).contains("Recently Deleted"))
    for locale in StringCatalog.shared.locales {
      let words = StringCatalog.shared.strings(locale)
      #expect(words(S.action_remove_copies_alert).contains("iCloud"), "\(locale.tag)")
    }
  }
}
