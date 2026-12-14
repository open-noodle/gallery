import CoreAPI
import GalleryStrings

/// What a notification says, in the app's language: what kind it is, and in a sentence what happened. Never a file's name and
/// never a picture; a locked screen shows only the kind (`hidden`).
public enum NoticeWords {
  public static func text(_ notice: PlannedNotice, _ strings: Strings) -> (title: String, body: String) {
    (title(notice.kind, strings), body(notice.wording, strings))
  }

  static func title(_ kind: NoticeKind?, _ strings: Strings) -> String {
    switch kind {
    case .spaceNewAssets: strings(S.notify_kind_space_new_assets)
    case .spaceInvite: strings(S.notify_kind_space_invite)
    case .memory: strings(S.notify_kind_memory)
    case .cleanup: strings(S.notify_kind_cleanup)
    case nil: ""
    }
  }

  static func body(_ wording: NoticeWording, _ strings: Strings) -> String {
    switch wording {
    case let .newPhotos(actors, actorCount, count, space):
      let actor = actors.first ?? ""
      return actorCount > 1
        ? strings(S.notify_space_new_assets_many, ["actor": .text(actor), "others": .number(actorCount - 1), "count": .number(count), "space": .text(space)])
        : strings(S.notify_space_new_assets, ["actor": .text(actor), "count": .number(count), "space": .text(space)])
    case let .invite(inviter, space): return strings(S.notify_space_invite, ["inviter": .text(inviter), "space": .text(space)])
    case let .memory(type, yearsAgo, count):
      // A birthday's memory shows three days early, so it never says "today".
      if type.lowercased().contains("birthday") { return strings(S.notify_memory_birthday, ["count": .number(count)]) }
      if let yearsAgo, yearsAgo > 0, count > 0 { return strings(S.notify_memory_years_ago, ["years": .number(yearsAgo), "count": .number(count)]) }
      return strings(S.notify_memory_generic)
    case let .cleanup(count): return strings(S.notify_cleanup, ["count": .number(count)])
    case let .summary(count): return strings(S.notify_summary, ["count": .number(count)])
    case let .server(title): return title
    }
  }

  /// What a locked screen shows in place of the text, per kind.
  public static func hidden(_ kind: NoticeKind?, _ strings: Strings) -> String {
    switch kind {
    case .spaceNewAssets: strings(S.notify_public_space)
    case .spaceInvite: strings(S.notify_public_invite)
    case .memory: strings(S.notify_public_memory)
    case .cleanup: strings(S.notify_public_cleanup)
    case nil: strings(S.notifications)
    }
  }
}
