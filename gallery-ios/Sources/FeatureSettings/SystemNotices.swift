#if os(iOS)
import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import UserNotifications

/// Gallery's notifications as iOS shows them: one category per kind, with its actions and what a locked screen shows instead of
/// the text, and the rows behind each in its `userInfo`, so that an answer can come back after the app was ended. A space's
/// notifications are one thread under one identifier.
public final class SystemNotices: NoticeSystem {
  private let strings: Strings

  public init(strings: Strings) { self.strings = strings }

  private var center: UNUserNotificationCenter { .current() }

  /// Before the app has finished launching: an answer to one of them may be what launched it.
  public func register() { center.setNotificationCategories(Self.categories(strings)) }

  static func category(_ kind: NoticeKind?) -> String { "gallery." + (kind?.rawValue ?? "summary") }

  static func categories(_ strings: Strings) -> Set<UNNotificationCategory> {
    let off = UNNotificationAction(identifier: NoticeCodec.turnOff, title: strings(S.notify_action_turn_off))
    let mute = UNNotificationAction(identifier: NoticeCodec.mute, title: strings(S.notify_action_mute_week))
    let kinds: [NoticeKind?] = NoticeKind.allCases + [nil]
    return Set(kinds.map { kind in
      let actions: [UNNotificationAction] = switch kind {
      case .spaceNewAssets: [mute, off]
      case nil: []
      default: [off]
      }
      return UNNotificationCategory(
        identifier: category(kind), actions: actions, intentIdentifiers: [],
        hiddenPreviewsBodyPlaceholder: NoticeWords.hidden(kind, strings), options: [.customDismissAction]
      )
    })
  }

  public func permission() async -> NoticePermission {
    switch await center.notificationSettings().authorizationStatus {
    case .authorized, .ephemeral: .allowed
    case .provisional: .provisional
    case .notDetermined: .notAsked
    default: .denied
    }
  }

  public func askQuietly() async { _ = try? await center.requestAuthorization(options: [.alert, .badge, .sound, .provisional]) }

  public func post(_ notices: [PlannedNotice]) async {
    for notice in notices {
      let (title, body) = NoticeWords.text(notice, strings)
      let content = UNMutableNotificationContent()
      content.title = title
      content.body = body
      content.threadIdentifier = notice.thread
      content.categoryIdentifier = Self.category(notice.kind)
      content.userInfo = [NoticeCodec.key: NoticeCodec.info(notice)]
      // A later batch of a space's photos takes the place of what was shown, quietly.
      content.sound = notice.isUpdate ? nil : .default
      content.interruptionLevel = notice.isUpdate ? .passive : .active
      let trigger = notice.at.map { at -> UNNotificationTrigger in
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .autoupdatingCurrent
        let parts = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: Date(timeIntervalSince1970: Double(at) / 1000))
        return UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
      }
      try? await center.add(UNNotificationRequest(identifier: notice.id, content: content, trigger: trigger))
    }
  }

  public func withdraw(_ identifiers: [String]) async {
    guard !identifiers.isEmpty else { return }
    center.removePendingNotificationRequests(withIdentifiers: identifiers)
    center.removeDeliveredNotifications(withIdentifiers: identifiers)
  }

  public func withdrawAll() async {
    let delivered = await center.deliveredNotifications().map(\.request.identifier)
    let pending = await center.pendingNotificationRequests().map(\.identifier)
    await withdraw((delivered + pending).filter(NoticePlanner.isOurs))
  }
}
#endif
