@testable import CoreAPI
@testable import FeatureShell
import CoreGraphics
import CoreModel
import CoreREST
import Foundation
import ImageIO
import Synchronization
import Testing
import UIDesign

private final class FakeAccount: Account {
  let facts = LiveValue(AccountFacts())
  let picture = LiveValue<AccountPicture?>(nil)
  let sent = Mutex<[Data]>([])
  let refuses = Mutex(false)
  func refresh() async {}
  func setPicture(jpeg: Data) async throws {
    if refuses.withLock({ $0 }) { throw AppError.validation("no") }
    sent.withLock { $0.append(jpeg) }
  }
}

private final class FakeSync: SyncStatusPort {
  let status = LiveValue(SyncStatus())
  let preferences = LiveValue<UserPreferences?>(nil)
  let release = LiveValue<ServerRelease?>(nil)
  func edited() -> AsyncStream<RemoteId> { AsyncStream { $0.finish() } }
  func sync() async -> Bool { true }
  func request() {}
  func resync() async -> Bool { true }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct AccountModelTests {
  private let account = FakeAccount()
  private let sync = FakeSync()
  private let facts = LiveValue(ServerFacts())
  private let link = LiveValue<ServerLink?>(nil)

  private final class Calls: Sendable {
    let signOuts = Mutex(0)
    let works = Mutex(true)
    let approved = Mutex<[UnverifiedNetwork]>([])
  }

  private let calls = Calls()

  private func model() -> AccountModel {
    AccountModel(AccountPorts(
      account: account, facts: facts, link: link, sync: sync, signedIn: SignedInUser(name: "Anna", email: "a@x", isAdmin: true),
      appVersion: "0.1", speaks: ServerVersion(5, 11, 1), approveNetwork: { [calls] network in calls.approved.withLock { $0.append(network) } },
      signOut: { [calls] in
        calls.signOuts.withLock { $0 += 1 }
        return calls.works.withLock { $0 }
      }
    ))
  }

  private func until(_ done: () -> Bool) async { for _ in 0..<2_000 where !done() { try? await Task.sleep(for: .milliseconds(1)) } }

  private func png(_ width: Int = 2_000, _ height: Int = 1_000) throws -> Data {
    let context = try #require(CGContext(
      data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
    ))
    let image = try #require(context.makeImage()), out = NSMutableData()
    let target = try #require(CGImageDestinationCreateWithData(out, "public.png" as CFString, 1, nil))
    CGImageDestinationAddImage(target, image, nil)
    CGImageDestinationFinalize(target)
    return out as Data
  }

  @Test func whoIsSignedInIsKnownFromTheSignInUntilTheServerSaysMore() async {
    let m = model(), running = Task { await m.run() }
    defer { running.cancel() }
    #expect(m.name == "Anna" && m.email == "a@x" && m.isAdmin)
    var user = AccountUser()
    user.name = "Anna B"
    user.email = "b@x"
    user.avatarColor = "pink"
    account.facts.set(AccountFacts(user: user))
    await until { m.name == "Anna B" }
    #expect(m.email == "b@x" && !m.isAdmin && m.person.color == "pink")
  }

  @Test func offlineIsWhateverKeepsTheServerAway() async {
    let m = model(), running = Task { await m.run() }
    defer { running.cancel() }
    #expect(!m.isOffline, "nothing is known yet")
    for (now, isOffline) in [
      (ServerLink(address: "x", state: .unreachable), true), (ServerLink(address: "x", state: .reachable), false),
      (ServerLink(address: "x", state: .reachable, notThisServer: true), true), (ServerLink(address: "x", state: .unknown), false),
      (ServerLink(address: "x", state: .reachable, unverifiedNetwork: UnverifiedNetwork("n")), true),
    ] {
      link.set(now)
      await until { m.link == now }
      #expect(m.isOffline == isOffline, "\(now)")
    }
  }

  @Test func theServersNewReleaseIsToldToItsAdministrator() async {
    let m = model(), running = Task { await m.run() }
    defer { running.cancel() }
    facts.set(ServerFacts(version: ServerVersion(5, 11, 1), features: ServerFeatures()))
    sync.release.set(ServerRelease(running: "5.11.1", newest: "5.12.0"))
    await until { m.notice != nil }
    #expect(m.notice == .serverOutOfDate && m.newest == ServerVersion(5, 12, 0))
    account.facts.set(AccountFacts(user: AccountUser()))
    await until { m.notice == nil }
    #expect(m.notice == nil)
  }

  @Test func aPictureIsSentSmallAndWithoutTransparency() async throws {
    let m = model()
    await m.setPicture(try png())
    #expect(!m.pictureFailed && !m.isSettingPicture)
    let sent = try #require(account.sent.withLock { $0.first })
    let source = try #require(CGImageSourceCreateWithData(sent as CFData, nil))
    let image = try #require(CGImageSourceCreateImageAtIndex(source, 0, nil))
    #expect(CGImageSourceGetType(source) as String? == "public.jpeg" && image.width == 1_024 && image.height == 512)
  }

  @Test func whatIsNoPictureOrIsRefusedSaysSoAndIsForgottenWithTheNext() async throws {
    let m = model()
    await m.setPicture(Data("no".utf8))
    #expect(m.pictureFailed && account.sent.withLock { $0.isEmpty })
    await m.setPicture(nil)
    #expect(m.pictureFailed)
    account.refuses.withLock { $0 = true }
    await m.setPicture(try png(10, 10))
    #expect(m.pictureFailed)
    account.refuses.withLock { $0 = false }
    await m.setPicture(try png(10, 10))
    #expect(!m.pictureFailed && account.sent.withLock { $0.count } == 1)
  }

  @Test func thePictureFollowsItsVersionAndGoesWithTheAccount() async throws {
    let m = model(), running = Task { await m.run() }
    defer { running.cancel() }
    account.picture.set(AccountPicture(version: "1", data: try png(50, 50)))
    await until { m.picture != nil }
    #expect(m.person.image != nil)
    account.picture.set(AccountPicture(version: "2", data: Data("no".utf8)))
    await until { m.picture == nil }
    #expect(m.picture == nil, "what cannot be shown is the letter, not the old picture")
    account.picture.set(nil)
    #expect(m.person.name == "Anna")
  }

  @Test func aSignOutThatCannotRemoveTheTokenSaysSo() async {
    let m = model()
    calls.works.withLock { $0 = false }
    await m.signOut()
    #expect(m.signOutFailed && !m.isSigningOut)
    calls.works.withLock { $0 = true }
    await m.signOut()
    #expect(!m.signOutFailed && calls.signOuts.withLock { $0 } == 2)
  }

  @Test func theNetworkTheUserWasAskedAboutIsApprovedAndNoOther() async {
    let m = model(), running = Task { await m.run() }
    defer { running.cancel() }
    await m.approveNetwork()
    #expect(calls.approved.withLock { $0.isEmpty })
    link.set(ServerLink(address: "x", state: .reachable, unverifiedNetwork: UnverifiedNetwork("home")))
    await until { m.link != nil }
    await m.approveNetwork()
    #expect(calls.approved.withLock { $0 } == [UnverifiedNetwork("home")] && !m.isApproving)
  }

  @Test func theBackupsMarkIsACheckOnlyWhenNothingIsWaiting() {
    #expect(BackupMark.unknown.symbol == nil && BackupMark.done.symbol == "checkmark")
    for mark in [BackupMark.off, .waiting, .working, .attention] { #expect(mark.symbol != "checkmark" && mark.symbol != nil) }
    #expect(ShellContext().backup == .unknown)
  }
}
