import CoreAPI
import CoreModel
import CoreREST
import Foundation
import Testing
@testable import FeatureCleanup

/// The Library's row and the probe behind it (`library_cleanup_button_test`, `library_cleanup_support_test`).
@MainActor struct LibraryEntryTests {
  private func feature(_ h: Harness, _ probe: CleanupProbe, online: Bool = true) -> CleanupFeature {
    let ports = CleanupPorts(
      server: h.server, figures: h.server, store: h.store, user: { "u1" }, support: { await probe.support() },
      trashEnabled: { true }, isOnline: { online }, online: { AsyncStream { $0.finish() } }, today: { today },
      picture: { _, _ in nil }, loadPrefs: { nil }, savePrefs: { _ in })
    return CleanupFeature(ports, strings: english)
  }

  private func calendars(_ h: Harness) -> Int { h.server.calls.filter { $0 == "calendar" }.count }

  @Test func aStockServerIsNeverAsked() async {
    let h = Harness()
    let probe = CleanupProbe(h.server) { .stock }
    #expect(await probe.support() == .unsupported)
    #expect(h.server.calls.isEmpty)
  }

  @Test func aLastingAnswerIsAskedOnce() async {
    let h = Harness()
    h.day()
    let probe = CleanupProbe(h.server) { .gallery }
    guard case .supported = await probe.support() else { return #expect(Bool(false)) }
    _ = await probe.support()
    #expect(calendars(h) == 1)
    h.server.change { $0.refuseCalendar = .gone }
    let refused = CleanupProbe(h.server) { .gallery }
    #expect(await refused.support() == .unsupported)
    #expect(await refused.support() == .unsupported)
    #expect(calendars(h) == 2)
  }

  @Test func aFailureOrAnUnknownServerIsAskedAgain() async {
    let h = Harness()
    let kind = Shared(CleanupServerKind.unknown)
    let probe = CleanupProbe(h.server) { kind.value }
    #expect(await probe.support() == .unknown)
    #expect(h.server.calls.isEmpty)
    kind.value = .gallery
    h.server.change { $0.refuseCalendar = .unreachable }
    #expect(await probe.support() == .unavailable)
    h.server.change { $0.refuseCalendar = nil }
    guard case .supported = await probe.support() else { return #expect(Bool(false)) }
    #expect(calendars(h) == 2)
  }

  @Test func theKindIsTheServersFacts() {
    #expect(ServerFacts().cleanupKind == .unknown)
    var facts = ServerFacts(version: ServerVersion(3, 4, 2), features: ServerFeatures())
    #expect(facts.cleanupKind == .stock)
    facts.version = ServerVersion(5, 11, 1)
    #expect(facts.cleanupKind == .gallery)
    facts.features = ServerFeatures(syncRequestTypes: ["AssetsV1"])
    #expect(facts.cleanupKind == .stock)
  }

  @Test func theRowSaysTodaysPhotosAndYears() async {
    let h = Harness()
    h.day()
    let entry = CleanupLibraryEntry(feature(h, CleanupProbe(h.server) { .gallery }))
    #expect(!entry.isShown && entry.summary == nil)
    await entry.refresh()
    #expect(entry.isShown && entry.summary == "5 photos from 2 years")
    #expect(entry.line?.hasSuffix("5 photos from 2 years") == true && entry.line != entry.summary)
  }

  @Test func aDayWithoutPhotosSaysSo() async {
    let h = Harness()
    let entry = CleanupLibraryEntry(feature(h, CleanupProbe(h.server) { .gallery }))
    await entry.refresh()
    #expect(entry.isShown && entry.summary == "No photos were taken on this date.")
    #expect(entry.line == entry.summary, "no \"Today: \" in front of a sentence")
    #expect(!h.server.calls.contains { $0.hasPrefix("years") })
  }

  @Test func withoutCleanupThereIsNoRow() async {
    let h = Harness()
    h.server.change { $0.refuseCalendar = .forbidden }
    let entry = CleanupLibraryEntry(feature(h, CleanupProbe(h.server) { .gallery }))
    await entry.refresh()
    #expect(!entry.isShown)
    let stock = CleanupLibraryEntry(feature(h, CleanupProbe(h.server) { .stock }))
    await stock.refresh()
    #expect(!stock.isShown)
  }

  @Test func offlineTheProbesCalendarIsShownAndNothingIsAsked() async {
    let h = Harness()
    h.day()
    let probe = CleanupProbe(h.server) { .gallery }
    _ = await probe.support()
    let entry = CleanupLibraryEntry(feature(h, probe, online: false))
    await entry.refresh()
    #expect(entry.isShown && entry.summary == nil && h.server.calls == ["calendar"])
  }

  @Test func theMarksGoWithTheAccount() async throws {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("cleanup-\(UUID().uuidString)")
    let store = CleanupFileStore(folder: folder)
    await store.save("rewind-u1-815", Data("{}".utf8))
    let hook = clearCleanupMarks(folder)
    let account = AccountKey(userId: RemoteId(high: 1, low: 1), local: "u1")
    for end in SessionEnd.allCases {
      await store.save("rewind-u1-815", Data("{}".utf8))
      try await hook.onEnd(account, end)
      #expect(await store.load("rewind-u1-815") == nil, "\(end)")
    }
    // Nothing there is no failure.
    try await hook.onEnd(account, .signedOut)
  }
}
