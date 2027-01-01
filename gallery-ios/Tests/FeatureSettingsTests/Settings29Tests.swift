@testable import FeatureSettings
import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing

private final class Store: SettingsStore {
  let text = Mutex<String?>(nil)
  init(_ text: String? = nil) { self.text.withLock { $0 = text } }
  func read() -> String? { text.withLock { $0 } }
  func write(_ text: String) { self.text.withLock { $0 = text } }
}

private struct Failure: Error {}

private struct NoConnection: ConnectionSettings {
  let headers = LiveValue<[String: [CustomHeader]]>.fixed([:])
  let certificate = LiveValue<ClientCertificate?>.fixed(nil)
  func originOf(_: String) -> String? { nil }
  func setHeaders(_: String, _: [CustomHeader]) async throws {}
  func importCertificate(_: String, pkcs12 _: Data, password _: String) async throws -> Bool { false }
  func removeCertificate() async throws {}
}

private struct NoLog: LogSettings {
  let level = LiveValue<LogLevel>.fixed(.info)
  func chooseLevel(_: LogLevel) async throws {}
  func write(_: LogLevel, _: String, _: String, _: (any Error)?) {}
  func setLevel(_: LogLevel) {}
  func read(limit _: Int) async -> [String] { [] }
  func export(about _: [String]) async -> Data { Data() }
  func clear() async {}
}

/// What the jobs and actions of the sync status page touched, in order.
private final class Calls: Sendable {
  let made = Mutex<[String]>([])
  func add(_ call: String) { made.withLock { $0.append(call) } }
  var all: [String] { made.withLock { $0 } }
}

private final class Catalog: DeviceCatalog {
  let index = LiveValue(IndexStatus(access: .full))
  let hashing = LiveValue(HashStatus(phase: .upToDate))
  let calls: Calls
  let refuses = Mutex(false)
  init(_ calls: Calls) { self.calls = calls }

  func requestAccess() async -> PhotoAccess { .full }
  func pickMore() async {}
  func albums(_: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error> { AsyncThrowingStream { $0.finish() } }
  func choose(_: AccountKey, _: [String: AlbumSelection]) async throws { calls.add("choose") }
  func refresh() async { calls.add("refresh") }
  func retryFailed() async throws {
    calls.add("retry")
    if refuses.withLock({ $0 }) { throw Failure() }
  }
  func storeChecksum(_: DeviceKey, _: DeviceVersion, sha1 _: Data, paired _: Data?) async throws -> Bool { false }
  func rememberUploaded(_: DeviceKey, sha1 _: Data) async throws {}
}

private final class Syncing: SyncStatusPort {
  let status = LiveValue(SyncStatus())
  let preferences = LiveValue<UserPreferences?>(nil)
  let release = LiveValue<ServerRelease?>(nil)
  let calls: Calls
  let answer = Mutex(true)
  init(_ calls: Calls) { self.calls = calls }

  func edited() -> AsyncStream<RemoteId> { AsyncStream { $0.finish() } }
  func sync() async -> Bool {
    calls.add("sync")
    return answer.withLock { $0 }
  }
  func request() { calls.add("request") }
  func resync() async -> Bool {
    calls.add("resync")
    return true
  }
}

@MainActor
private func waitFor(_ condition: () -> Bool) async throws {
  for _ in 0..<500 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
  #expect(condition())
}

/// Each job does its one thing, and the destructive actions only theirs, in their order.
@MainActor struct SyncStatusTests {
  private final class Parts: Sendable {
    let calls = Calls()
    let catalog: Catalog
    let syncing: Syncing
    let signOutFails = Mutex(false)
    let wipeFails = Mutex(false)
    init() {
      catalog = Catalog(calls)
      syncing = Syncing(calls)
    }

    func tools() -> SyncTools {
      let calls = calls
      return SyncTools(
        device: catalog, sync: syncing,
        counts: {
          calls.add("counts")
          var counts = StoredCounts()
          counts.devicePhotos = 3
          return counts
        },
        clearFiles: { calls.add("clear files") },
        signOut: { [self] in
          calls.add("sign out")
          if signOutFails.withLock({ $0 }) { throw Failure() }
        },
        wipe: { [self] in
          calls.add("wipe")
          if wipeFails.withLock({ $0 }) { throw Failure() }
        }
      )
    }
  }

  @Test func theCountsAreReadAndAFailureSaysSo() async {
    let parts = Parts(), model = SyncStatusModel(parts.tools())
    await model.load()
    #expect(model.counts?.devicePhotos == 3 && !model.countsFailed)
    let broken = SyncStatusModel(SyncTools(
      device: parts.catalog, sync: parts.syncing, counts: { throw Failure() }, clearFiles: {}, signOut: {}, wipe: {}
    ))
    await broken.load()
    #expect(broken.counts == nil && broken.countsFailed)
  }

  @Test func eachJobRunsItsOwnWorkThenCountsAgain() async {
    let parts = Parts(), model = SyncStatusModel(parts.tools())
    await model.run(.device)
    #expect(parts.calls.all == ["refresh", "counts"] && model.state(.device) == .done)
    await model.run(.server)
    #expect(parts.calls.all.suffix(2) == ["sync", "counts"] && model.state(.server) == .done)
    parts.syncing.answer.withLock { $0 = false }
    await model.run(.server)
    #expect(model.state(.server) == .failed)
    await model.run(.hash)
    #expect(parts.calls.all.suffix(2) == ["retry", "counts"] && model.state(.hash) == .done)
    #expect(!parts.calls.all.contains { ["sign out", "wipe", "clear files", "choose", "resync"].contains($0) })
  }

  @Test func hashingLastsUntilNothingWaitsAndFailsWithoutAccessOrSession() async throws {
    let parts = Parts(), model = SyncStatusModel(parts.tools())
    parts.catalog.hashing.set(HashStatus(phase: .running))
    let task = Task { await model.run(.hash) }
    try await waitFor { parts.calls.all.contains("retry") }
    #expect(model.state(.hash) == .running)
    var waiting = HashCounts()
    waiting.waiting = 2
    parts.catalog.hashing.set(HashStatus(phase: .upToDate, counts: waiting))
    try await Task.sleep(for: .milliseconds(50))
    #expect(model.state(.hash) == .running, "photos still wait")
    parts.catalog.hashing.set(HashStatus(phase: .upToDate))
    await task.value
    #expect(model.state(.hash) == .done)
    parts.catalog.hashing.set(HashStatus(phase: .noAccess))
    await model.run(.hash)
    #expect(model.state(.hash) == .failed)
    parts.catalog.hashing.set(HashStatus(phase: .upToDate))
    parts.catalog.refuses.withLock { $0 = true }
    await model.run(.hash)
    #expect(model.state(.hash) == .failed)
  }

  @Test func clearingFilesClearsFilesAndNothingElse() async {
    let parts = Parts(), model = SyncStatusModel(parts.tools())
    await model.clearFiles()
    #expect(parts.calls.all == ["clear files"] && model.message == .filesCleared)
  }

  @Test func aResetSignsOutFirstAndRemovesNothingWhileTheSessionGoesOn() async {
    let parts = Parts(), model = SyncStatusModel(parts.tools())
    #expect(await model.reset())
    #expect(parts.calls.all == ["sign out", "wipe"] && !model.isResetting)

    let refused = Parts(), stays = SyncStatusModel(refused.tools())
    refused.signOutFails.withLock { $0 = true }
    #expect(await stays.reset() == false)
    #expect(refused.calls.all == ["sign out"] && stays.message == .resetFailed)

    let half = Parts(), broken = SyncStatusModel(half.tools())
    half.wipeFails.withLock { $0 = true }
    #expect(await broken.reset() == false)
    #expect(half.calls.all == ["sign out", "wipe"] && broken.message == .resetFailed)
  }

  @Test func everyJobStateSaysSomethingToVoiceOverButIdle() {
    let strings = StringCatalog.shared.strings(.english)
    #expect(JobState.idle.spoken == nil)
    let said = [JobState.running, .done, .failed].compactMap(\.spoken).map { strings($0) }
    #expect(Set(said).count == 3 && said.allSatisfy { !$0.isEmpty })
  }
}

/// The first level, in order, with what needs a session or the system only where they exist.
struct SettingsSectionTests {
  private struct NoAddresses: ServerAddresses {
    let settings = LiveValue<AddressSettings>.fixed(AddressSettings())
    let checks = LiveValue<[Int: AddressCheck]>.fixed([:])
    func setEnabled(_: Bool) async {}
    func disclose() async {}
    func setWifi(_: String) async {}
    func addressOf(_: String) -> String? { nil }
    func originOf(_: Int) -> String? { nil }
    func setLocal(_: String?) async -> Int? { nil }
    func addExternal(_: String) async -> Int? { nil }
    func changeExternal(_: Int, _: String) async -> Bool { false }
    func removeExternal(_: Int) async {}
    func moveExternal(_: Int, to _: Int) async {}
    func check(_: Int, yes _: AddressCheck?) async {}
    func useCurrent() async -> Bool { false }
  }

  private func tools(notifications: Bool, sync: Bool, addresses: Bool = true) -> SettingsTools {
    var tools = SettingsTools(connection: NoConnection(), log: NoLog(), app: AppSettingsPort(Store()))
    if addresses { tools.addresses = NoAddresses() }
    if notifications { tools.notifications = NotificationAccess(status: { .allowed }, request: { .allowed }, openSettings: {}) }
    if sync {
      let calls = Calls()
      tools.sync = SyncTools(
        device: Catalog(calls), sync: Syncing(calls), counts: { StoredCounts() }, clearFiles: {}, signOut: {}, wipe: {}
      )
    }
    return tools
  }

  @Test func syncStatusOnlyWhileSignedInTheRestBeforeToo() {
    let all = SettingsSection.shown(tools(notifications: true, sync: true), isSignedIn: true)
    #expect(all == [.preferences, .grid, .viewer, .language, .notifications, .syncStatus, .networking, .advanced, .whatsNew, .logs])
    // The addresses belong to the session.
    #expect(
      SettingsSection.shown(tools(notifications: true, sync: true), isSignedIn: false) == all.filter { $0 != .syncStatus && $0 != .networking }
    )
    #expect(SettingsSection.shown(tools(notifications: false, sync: false, addresses: false), isSignedIn: true) == all.filter {
      $0 != .syncStatus && $0 != .notifications && $0 != .networking
    })
  }

  @Test func everySectionHasItsOwnRouteNameAndRow() {
    let strings = StringCatalog.shared.strings(.english)
    let all = SettingsSection.allCases
    #expect(Set(all.map(\.route)).count == all.count && Set(all.map(\.identifier)).count == all.count)
    #expect(Set(all.map { strings($0.title) }).count == all.count)
    #expect(all.allSatisfy { !$0.symbol.isEmpty })
  }
}

/// What's new: once per batch, never on a fresh install or right after a sign-in, and a damaged mark shows it rather than never.
struct WhatsNewTests {
  @Test func releasesCompareAsVersions() {
    #expect(WhatsNew.isNewer("5.6.0", than: nil))
    #expect(WhatsNew.isNewer("5.6.0", than: "5.5.9") && WhatsNew.isNewer("5.10.0", than: "5.9.0"))
    #expect(!WhatsNew.isNewer("5.6.0", than: "5.6.0") && !WhatsNew.isNewer("5.6.0", than: "6.0.0"))
    for damaged in ["", "five", "5.6", "5.6.0.1", "-1.0.0", "5..0"] {
      #expect(WhatsNew.isNewer("5.6.0", than: damaged), "\(damaged)")
    }
    #expect(!WhatsNew.isNewer("broken", than: nil))
  }

  @Test func theDialogShowsOnceAndASignInOnlyMarksIt() {
    let settings = AppSettingsPort(Store(#"{"whatsNewSeen":"5.5.0"}"#))
    #expect(WhatsNew.decide(settings, signedInNow: false))
    #expect(settings.value.whatsNewSeen == WhatsNew.release)
    #expect(!WhatsNew.decide(settings, signedInNow: false), "once")

    let fresh = AppSettingsPort(Store())
    #expect(!WhatsNew.decide(fresh, signedInNow: true))
    #expect(fresh.value.whatsNewSeen == WhatsNew.release)
    #expect(!WhatsNew.decide(fresh, signedInNow: false), "nor after it")
  }

  /// A fresh install has nothing to catch up on, however it comes to the photos: signed in, or a session that was there.
  @Test func aFreshInstallOnlyMarksIt() {
    let fresh = AppSettingsPort(Store())
    #expect(!WhatsNew.decide(fresh, signedInNow: false))
    #expect(fresh.value.whatsNewSeen == WhatsNew.release)
    #expect(!WhatsNew.decide(fresh, signedInNow: false), "nor later")
  }

  @Test func aNewerMarkIsLeftAsItIs() {
    let settings = AppSettingsPort(Store(#"{"whatsNewSeen":"9.0.0"}"#))
    #expect(!WhatsNew.decide(settings, signedInNow: false))
    #expect(settings.value.whatsNewSeen == "9.0.0")
  }

  /// A stock Immich server has no picture of a person to choose; one that has not answered yet is not promised it either.
  @Test func theDialogLeavesOutWhatTheServerLacks() {
    let supported = Capabilities([.sharedSpaces, .spacePersonAutoAdd], loaded: true)
    #expect(WhatsNew.highlights(on: supported) == WhatsNew.highlights)
    for server in [Capabilities([.memories], loaded: true), .unknown] {
      let ids = WhatsNew.highlights(on: server).map(\.id)
      #expect(ids == WhatsNew.highlights.map(\.id).filter { $0 != "person-picture" && $0 != "person-auto-add" })
    }
  }

  @Test func personAutoAddIsAnnouncedOnlyWhenTheServerSupportsIt() {
    let spaces = Capabilities([.sharedSpaces], loaded: true)
    let supported = Capabilities([.sharedSpaces, .spacePersonAutoAdd], loaded: true)
    let cards = WhatsNew.highlights(on: supported)
    #expect(cards.filter { $0.id == "person-auto-add" }.count == 1)
    #expect(WhatsNew.highlights(on: spaces) == cards.filter { $0.id != "person-auto-add" })
  }

  @Test func theBatchHasWordsInEveryLanguage() {
    #expect(!WhatsNew.highlights.isEmpty && WhatsNew.isNewer(WhatsNew.release, than: "5.5.0"))
    for tag in ["en", "de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"] {
      let strings = StringCatalog.shared.strings(AppLocale(tag))
      for highlight in WhatsNew.highlights { #expect(!strings(highlight.title).isEmpty && !strings(highlight.body).isEmpty) }
    }
  }
}

/// Notifications: asking, and pointing to the Settings app once the system no longer asks.
@MainActor struct NotificationTests {
  @Test func askingWhileNotAllowedAndPointingToSettingsOnceRefused() async {
    let answer = Mutex(NotificationPermission.allowed), asked = Mutex(0)
    let model = NotificationModel(NotificationAccess(
      status: { .notAsked },
      request: {
        asked.withLock { $0 += 1 }
        return answer.withLock { $0 }
      },
      openSettings: {}
    ))
    await model.load()
    #expect(model.permission == .notAsked)
    await model.enable()
    #expect(model.permission == .allowed && !model.isPointingToSettings && asked.withLock { $0 } == 1)
    answer.withLock { $0 = .denied }
    await model.enable()
    #expect(model.permission == .denied && model.isPointingToSettings)
  }
}

/// Clearing the caches of pictures says what it freed, and only clears.
struct ClearImagesTests {
  @Test func whatItFreedIsWhatTheCachesHeldLessWhatTheyHoldAfter() async {
    let held = Mutex((thumbnails: 300, previews: 700)), cleared = Mutex(0)
    let caches = PictureCaches(
      status: .fixed(nil), sizes: { held.withLock { $0 } }, free: { nil },
      clear: {
        cleared.withLock { $0 += 1 }
        held.withLock { $0 = (thumbnails: 0, previews: 50) }
      }
    )
    #expect(await caches.clearNow() == 950)
    #expect(cleared.withLock { $0 } == 1)
    #expect(await caches.clearNow() == 0)
  }
}

/// A switch writes its setting at once, which the viewer reads at the next photo.
@MainActor struct ViewerSettingsTests {
  @Test func aSwitchCountsAtOnce() {
    let settings = AppSettingsPort(Store()), form = SettingsForm(settings)
    let paths: [WritableKeyPath<AppSettings, Bool> & Sendable] = [
      \AppSettings.tapToNavigate, \.loadOriginal, \.videosStartMuted, \.troubleshooting,
    ]
    for path in paths {
      form.binding(path).wrappedValue = true
      #expect(settings.value[keyPath: path])
    }
    form.binding(\.autoplay).wrappedValue = false
    #expect(!settings.value.viewer.autoplay && settings.value.viewer.tapToNavigate && settings.value.viewer.startsMuted)
  }

  /// Live Text's switch is on to start and the viewer reads it at the next photo.
  @Test func liveTextsSwitchCountsAtOnce() {
    let settings = AppSettingsPort(Store()), form = SettingsForm(settings)
    #expect(form.binding(\.liveText).wrappedValue && settings.value.viewer.liveText)
    form.binding(\.liveText).wrappedValue = false
    #expect(!settings.value.liveText && !settings.value.viewer.liveText)
  }

  @Test func theChosenMapsAppCountsAtOnce() {
    let settings = AppSettingsPort(Store()), form = SettingsForm(settings)
    #expect(form.binding(\.mapsApp).wrappedValue == .apple)
    form.binding(\.mapsApp).wrappedValue = .google
    #expect(settings.value.mapsApp == .google)
  }
}
