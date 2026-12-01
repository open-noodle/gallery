import CoreAPI
import CoreGraphics
import CoreREST
import Foundation
import GalleryImages
import Observation
import UIDesign

/// What the account sheet and the header know of who is signed in, and where.
public struct AccountPorts: Sendable {
  public let account: any Account
  public let facts: LiveValue<ServerFacts>
  public let link: LiveValue<ServerLink?>
  public let sync: any SyncStatusPort
  /// As the sign-in had it, until the server has said more.
  public let signedIn: SignedInUser?
  public let appVersion: String
  /// The Gallery version this app speaks.
  public let speaks: ServerVersion
  public let approveNetwork: @Sendable (UnverifiedNetwork) async -> Void
  /// False when the token could not be removed.
  public let signOut: @Sendable () async -> Bool

  public init(
    account: any Account, facts: LiveValue<ServerFacts>, link: LiveValue<ServerLink?>, sync: any SyncStatusPort, signedIn: SignedInUser?,
    appVersion: String, speaks: ServerVersion, approveNetwork: @escaping @Sendable (UnverifiedNetwork) async -> Void,
    signOut: @escaping @Sendable () async -> Bool
  ) {
    self.account = account
    self.facts = facts
    self.link = link
    self.sync = sync
    self.signedIn = signedIn
    self.appVersion = appVersion
    self.speaks = speaks
    self.approveNetwork = approveNetwork
    self.signOut = signOut
  }
}

@MainActor @Observable
public final class AccountModel {
  public private(set) var account: AccountFacts
  public private(set) var server: ServerFacts
  public private(set) var link: ServerLink?
  public private(set) var release: ServerRelease?
  public private(set) var isSyncing = false
  public private(set) var picture: CGImage?
  public private(set) var isSettingPicture = false
  public private(set) var pictureFailed = false
  public private(set) var isApproving = false
  public private(set) var isSigningOut = false
  /// The token could not be removed from this device.
  public private(set) var signOutFailed = false
  public let appVersion: String

  @ObservationIgnored private let ports: AccountPorts
  @ObservationIgnored private var pictureVersion: String?

  public init(_ ports: AccountPorts) {
    self.ports = ports
    account = ports.account.facts.value
    server = ports.facts.value
    link = ports.link.value
    release = ports.sync.release.value
    isSyncing = ports.sync.status.value.isRunning
    appVersion = ports.appVersion
  }

  /// Until it is cancelled.
  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.account.facts.values() { await self.set { $0.account = now } } }
      group.addTask { for await now in self.ports.facts.values() { await self.set { $0.server = now } } }
      group.addTask { for await now in self.ports.link.values() { await self.set { $0.link = now } } }
      group.addTask { for await now in self.ports.sync.release.values() { await self.set { $0.release = now } } }
      group.addTask { for await now in self.ports.sync.status.values() { await self.set(syncing: now.isRunning) } }
      group.addTask { for await now in self.ports.account.picture.values() { await self.show(now) } }
    }
  }

  private func set(_ change: @MainActor (AccountModel) -> Void) { change(self) }

  // Its running count of lines is many changes a second.
  private func set(syncing: Bool) { if isSyncing != syncing { isSyncing = syncing } }

  private func show(_ now: AccountPicture?) async {
    guard let now else {
      pictureVersion = nil
      return picture = nil
    }
    if now.version == pictureVersion { return }
    pictureVersion = now.version
    let image = await Task.detached { ProfilePhoto.image(now.data).map { Kept(image: $0) } }.value
    if pictureVersion == now.version { picture = image?.image }
  }

  private struct Kept: @unchecked Sendable { let image: CGImage }  // CGImage never changes.

  // MARK: What is shown

  public var name: String {
    let name = account.user?.name ?? ""
    return name.isEmpty ? ports.signedIn?.name ?? "" : name
  }

  public var email: String {
    let email = account.user?.email ?? ""
    return email.isEmpty ? ports.signedIn?.email ?? "" : email
  }

  public var isAdmin: Bool { account.user?.isAdmin ?? ports.signedIn?.isAdmin ?? false }

  public var person: ShellPerson { ShellPerson(name: name, color: account.user?.avatarColor ?? "primary", image: picture) }

  public var newest: ServerVersion? { release.flatMap { ServerVersion($0.newest) } }

  public var notice: VersionNotice? { VersionNotice(server, newest: newest, app: ports.speaks, isAdmin: isAdmin) }

  /// The server cannot be reached, whatever the reason: what needs it is not offered.
  public var isOffline: Bool { link.map { $0.state == .unreachable || $0.notThisServer || $0.unverifiedNetwork != nil } ?? false }

  // MARK: What the user does

  public func refresh() async { await ports.account.refresh() }

  /// `data` is nil when the photo could not be read.
  public func setPicture(_ data: Data?) async {
    guard !isSettingPicture else { return }
    isSettingPicture = true
    pictureFailed = false
    defer { isSettingPicture = false }
    guard let data, let jpeg = await Task.detached(operation: { ProfilePhoto.jpeg(data) }).value else { return pictureFailed = true }
    do {
      try await ports.account.setPicture(jpeg: jpeg)
    } catch {
      pictureFailed = true
    }
  }

  public func approveNetwork() async {
    guard let network = link?.unverifiedNetwork, !isApproving else { return }
    isApproving = true
    await ports.approveNetwork(network)
    isApproving = false
  }

  public func signOut() async {
    guard !isSigningOut else { return }
    isSigningOut = true
    signOutFailed = !(await ports.signOut())
    isSigningOut = false
  }
}
