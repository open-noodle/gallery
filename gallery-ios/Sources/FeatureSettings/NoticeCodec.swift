import CoreAPI
import CoreModel
import Foundation
import UserNotifications

/// What a posted notification carries for its answer: the rows behind it, its kind and where it leads. It may come back after the
/// app was ended, so all of it is in the notification.
public enum NoticeCodec {
  public static let turnOff = "gallery.turnOff", mute = "gallery.mute"
  static let key = "gallery"

  public static func info(_ notice: PlannedNotice) -> [String: Any] {
    var info: [String: Any] = ["rows": notice.rows, "target": target(notice.target)]
    if let kind = notice.kind { info["kind"] = kind.rawValue }
    return info
  }

  static func target(_ target: NoticeTarget) -> String {
    switch target {
    case let .space(space): "space:\(space)"
    case let .memory(memory): "memory:\(memory)"
    case .cleanup: "cleanup"
    case .summary: "summary"
    }
  }

  static func target(_ text: String) -> NoticeTarget? {
    let parts = text.split(separator: ":", maxSplits: 1).map(String.init)
    switch parts.first {
    case "space": return parts.count == 2 ? RemoteId(parts[1]).map { .space($0) } : nil
    case "memory": return parts.count == 2 ? RemoteId(parts[1]).map { .memory($0) } : nil
    case "cleanup": return .cleanup
    case "summary": return .summary
    default: return nil
    }
  }

  /// One of ours, as the user answered it; nil for any other notification.
  public static func response(id: String, info: [AnyHashable: Any], action: String) -> NoticeResponse? {
    guard NoticePlanner.isOurs(id), let ours = info[key] as? [String: Any], let target = (ours["target"] as? String).flatMap(target) else {
      return nil
    }
    let rows = (ours["rows"] as? [Any] ?? []).compactMap { $0 as? String }
    let kind = (ours["kind"] as? String).flatMap(NoticeKind.init(rawValue:))
    let answer: NoticeAction = switch action {
    case turnOff: .turnOff
    case mute: .muteWeek
    case UNNotificationDismissActionIdentifier: .dismiss
    default: .open
    }
    return NoticeResponse(id: id, kind: kind, target: target, rows: rows, action: answer)
  }

  /// What `willPresent` lets through while the app is in front: nothing for the space whose page is on screen.
  public static func shows(info: [AnyHashable: Any], lookingAt space: RemoteId?) -> Bool {
    guard let space, let ours = info[key] as? [String: Any], ours["kind"] as? String == NoticeKind.spaceNewAssets.rawValue else { return true }
    return (ours["target"] as? String).flatMap(target) != .space(space)
  }
}
