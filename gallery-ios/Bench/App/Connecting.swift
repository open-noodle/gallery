import CoreAPI
import CoreModel
import CoreREST
import FeatureConnect
import Foundation
import GalleryStrings
import SwiftUI

/// The sign-in form with `-connect YES`, over a stand-in that finds every address at once as a plain-http server: its fields
/// as VoiceOver reads them, and the warning before a password goes without encryption. Nothing signs in.
struct ConnectStandIn: View {
  @State private var model = ConnectModel(
    BenchSignIn(), speaks: SpokenVersions(gallery: ServerVersion(5, 11, 0), immich: ServerVersion(3, 4, 2)))

  var body: some View {
    ConnectScreen(ConnectFrame(appName: "Gallery", version: "5.11.0"), model, openSettings: {})
  }
}

/// Finds whatever is typed, at once, and lets nobody in.
final class BenchSignIn: SignIn {
  private struct NoSession: SessionPort {
    let state = LiveValue.fixed(SessionState.signedOut)
    func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { throw CancellationError() }
    func signOut() async throws {}
    func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
    func run<T: Sendable>(
      _: Session, work _: @escaping @Sendable () async throws -> T, commit _: @escaping @Sendable (T) async throws -> Void
    ) async throws -> Outcome { .dropped }
  }

  var session: any SessionPort { NoSession() }
  var lastServer: String? { nil }
  func isAddress(_ text: String) -> Bool { !text.isEmpty }
  func exposesSecrets(_: String) -> Bool { false }

  func find(_ text: String) async throws -> FindResult {
    let address = text.contains("://") ? text : "http://" + text
    return .found(FoundServer(endpoint: address + "/api", address: address, isPlainHTTP: !address.hasPrefix("https"), facts: ServerFacts()))
  }

  func refresh(_ server: FoundServer) async throws -> FoundServer { server }
  func findDemo() async throws -> FindResult { .failed(.unreachable) }
  func withPassword(_: FoundServer, _: String, _: String) async throws -> SignInResult { .failed(.unauthorized) }
  func withDemo(_: FoundServer) async throws -> SignInResult { .failed(.unauthorized) }
  func startOAuth(_: FoundServer) async throws -> OAuthStart { .disabled }
  func finishOAuth(_: String) async throws -> SignInResult { .notOurs }
  func cancelOAuth() {}
  func answerSameServer(_: PendingAccount, _: Bool) async throws -> SignInResult { .cancelled }
  func forget(_: PendingAccount) async {}
  func changePassword(_: PendingPassword, current _: String, new _: String) async throws -> AppError? { nil }
  func forget(_: PendingPassword) async {}
  func signOut() async -> Bool { true }
}
