import CoreAPI
import CoreModel
import CoreREST
import FeatureSettings
import Foundation
import Synchronization
import UIKit
import UserNotifications

/// The system's notifications and the app: what the user does with one of Gallery's, also when it launched the app, and whether
/// one is shown while the app is in front. Set as the center's delegate before launching ends.
final class NoticeDelegate: NSObject, UNUserNotificationCenterDelegate, Sendable {
  static let shared = NoticeDelegate()

  private struct State {
    var notices: LiveNotices?
    var waiting: [CheckedContinuation<LiveNotices, Never>] = []
    /// What was opened before anyone listened (a launch by a tap).
    var openings: [NoticeOpening] = []
    var listener: AsyncStream<NoticeOpening>.Continuation?
  }

  private let state = Mutex(State())
  /// Builds the core when an answer comes before any screen did.
  private let start = Mutex<(@Sendable () -> Void)?>(nil)

  func whenNeeded(_ call: @escaping @Sendable () -> Void) { start.withLock { $0 = call } }

  /// Once the core is up: answers that came before are taken up now.
  func connect(_ notices: LiveNotices) {
    let waiting = state.withLock { state in
      state.notices = notices
      defer { state.waiting = [] }
      return state.waiting
    }
    for one in waiting { one.resume(returning: notices) }
  }

  private func notices() async -> LiveNotices {
    if let notices = state.withLock({ $0.notices }) { return notices }
    start.withLock { $0 }?()
    return await withCheckedContinuation { continuation in
      let ready = state.withLock { state -> LiveNotices? in
        if let notices = state.notices { return notices }
        state.waiting.append(continuation)
        return nil
      }
      if let ready { continuation.resume(returning: ready) }
    }
  }

  /// Where opening one leads, for the one screen that follows them.
  func openings() -> AsyncStream<NoticeOpening> {
    let (stream, continuation) = AsyncStream.makeStream(of: NoticeOpening.self)
    let kept = state.withLock { state in
      state.listener = continuation
      defer { state.openings = [] }
      return state.openings
    }
    for opening in kept { continuation.yield(opening) }
    continuation.onTermination = { [weak self] _ in self?.state.withLock { $0.listener = nil } }
    return stream
  }

  private func opened(_ opening: NoticeOpening) {
    let listener = state.withLock { state in
      if state.listener == nil { state.openings.append(opening) }
      return state.listener
    }
    listener?.yield(opening)
  }

  // UNUserNotificationCenterDelegate

  func userNotificationCenter(
    _: UNUserNotificationCenter, didReceive response: UNNotificationResponse, withCompletionHandler completionHandler: @escaping () -> Void
  ) {
    let request = response.notification.request
    guard let answer = NoticeCodec.response(id: request.identifier, info: request.content.userInfo, action: response.actionIdentifier) else {
      return completionHandler()
    }
    nonisolated(unsafe) let done = completionHandler
    Task {
      let opening = await notices().respond(answer)
      if opening != .none { opened(opening) }
      await MainActor.run { done() }
    }
  }

  func userNotificationCenter(
    _: UNUserNotificationCenter, willPresent notification: UNNotification,
    withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
  ) {
    let request = notification.request
    // Backup's and the downloads' notices are for when the app is not in front, as before.
    guard NoticePlanner.isOurs(request.identifier) else { return completionHandler([]) }
    let looking = state.withLock { $0.notices }?.lookingAt
    completionHandler(NoticeCodec.shows(info: request.content.userInfo, lookingAt: looking) ? [.banner, .list, .sound] : [])
  }
}

/// The system's full question, at a moment the notifications are worth it: once everything chosen is backed up, or once there is
/// a memory. Until then iOS's provisional authorization delivers quietly. Asked once, and only with the app in front.
enum NoticeAsking {
  static func run(_ core: AppCore) {
    let settings = core.appSettings, status = core.backup.status, lane = core.memories.lane, foreground = core.foreground
    guard !settings.value.noticesAsked else { return }
    Task {
      await withTaskGroup(of: Void.self) { group in
        // The first backup of the chosen albums is complete.
        group.addTask { _ = await status.first { $0?.totals.map { $0.total > 0 && $0.backedUp > 0 && $0.waiting == 0 } ?? false } }
        group.addTask { _ = await lane.first { !($0 ?? []).isEmpty } }
        await group.next()
        group.cancelAll()
      }
      _ = await foreground.first { $0 }
      let center = UNUserNotificationCenter.current()
      let status = await center.notificationSettings().authorizationStatus
      guard !settings.value.noticesAsked, status == .notDetermined || status == .provisional else { return }
      settings.change {
        $0.noticesAsked = true
        // The question says it all: the card would say it again.
        $0.noticeCardSeen = true
      }
      _ = try? await center.requestAuthorization(options: [.alert, .badge, .sound])
      await core.notices.run()
    }
  }
}

/// Once, for an install that had allowed notifications before Gallery's own came: what it will now be told about, and "Manage".
/// An install that is asked at a moment of value is not shown it: the question said it.
enum NoticeCard {
  static func due(_ core: AppCore) async -> Bool {
    guard !core.appSettings.value.noticeCardSeen else { return false }
    _ = await core.facts.state.first { $0.capabilities.contains(.galleryNotifications) }
    guard !Task.isCancelled, !core.appSettings.value.noticeCardSeen,
          await UNUserNotificationCenter.current().notificationSettings().authorizationStatus == .authorized else { return false }
    core.appSettings.change { $0.noticeCardSeen = true }
    return true
  }
}
