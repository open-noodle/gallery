import CoreAPI
import CoreModel
import Foundation
import GalleryStrings

/// The words of sharing pages, in one language.
struct SharingText {
  let strings: Strings

  func expiry(_ e: Expiry) -> String {
    switch e {
    case .never: strings(S.shared_link_expires_never)
    case .expired: strings(S.expired)
    case let .days(n): strings(n == 1 ? S.shared_link_expires_day : S.shared_link_expires_days, ["count": .number(n)])
    case let .hours(n): strings(n == 1 ? S.shared_link_expires_hour : S.shared_link_expires_hours, ["count": .number(n)])
    case let .minutes(n): strings(n == 1 ? S.shared_link_expires_minute : S.shared_link_expires_minutes, ["count": .number(n)])
    case let .seconds(n): strings(n == 1 ? S.shared_link_expires_second : S.shared_link_expires_seconds, ["count": .number(n)])
    }
  }

  func preset(_ p: ExpiryPreset) -> String {
    switch p {
    case .never: strings(S.never)
    case .halfHour: strings(S.shared_link_edit_expire_after_option_minutes, ["count": 30])
    case .hour: strings(S.shared_link_edit_expire_after_option_hour)
    case .sixHours: strings(S.shared_link_edit_expire_after_option_hours, ["count": 6])
    case .day: strings(S.shared_link_edit_expire_after_option_day)
    case .week: strings(S.shared_link_edit_expire_after_option_days, ["count": 7])
    case .month: strings(S.shared_link_edit_expire_after_option_days, ["count": 30])
    case .quarter: strings(S.shared_link_edit_expire_after_option_months, ["count": 3])
    case .year: strings(S.shared_link_edit_expire_after_option_year, ["count": 1])
    }
  }

  /// An album's link by its album, else by its description, else as Flutter names it.
  func title(_ link: SharedLink) -> String {
    if link.isOfAlbum, let name = link.albumName, !name.isEmpty { return name }
    let description = serverLine(link.options.description)
    return description.isEmpty ? strings(S.shared_link_individual_shared) : description
  }

  /// The links' search: by the title a row shows and by the description, in the list's order.
  func matching(_ links: [SharedLink], _ typed: String) -> [SharedLink] {
    ListMatch.kept(links, typed) { [title($0), serverLine($0.options.description)] }
  }

  /// The partners' search: by name or address.
  static func matching(_ partners: [Partner], _ typed: String) -> [Partner] {
    ListMatch.kept(partners, typed) { [$0.user.name, $0.user.email] }
  }

  func ago(_ at: Int64, now: Int64) -> String {
    let style = Date.RelativeFormatStyle(presentation: .named, unitsStyle: .wide, locale: strings.locale.locale)
    switch Ago.of(at, now: now) {
    case .now, .minutes, .hours, .days: return date(at).formatted(style)
    case .date: return date(at).formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, locale: strings.locale.locale))
    }
  }

  func dayAndTime(_ at: Int64) -> String {
    date(at).formatted(Date.FormatStyle(date: .abbreviated, time: .shortened, locale: strings.locale.locale))
  }

  private func date(_ millis: Int64) -> Date { Date(timeIntervalSince1970: Double(millis) / 1000) }

  /// What a like or a comment is said aloud as.
  func aloud(_ one: Activity, now: Int64) -> String {
    let who = one.user?.name ?? ""
    let when = ago(one.createdAt, now: now)
    if one.kind == .like {
      return "\(strings(S.user_liked, ["user": .text(who), "type": .text(one.asset != nil ? "image" : "other")])), \(when)"
    }
    return "\(who): \(one.text), \(when)"
  }

  /// Why a change cannot be made now.
  func needs(_ error: AppError?) -> String? {
    switch error {
    case .offline?, .unreachable?, .localNetworkNotAllowed?, .unverifiedNetwork?: strings(S.sharing_needs_server)
    default: nil
    }
  }

  func lastKnown(_ readAt: Int64?, now: Int64) -> String? {
    readAt.map { strings(S.sharing_last_known, ["when": .text(ago($0, now: now))]) }
  }
}

extension AppError {
  /// The server cannot be asked, as opposed to having said no.
  var isAway: Bool {
    switch self {
    case .offline, .unreachable, .localNetworkNotAllowed, .unverifiedNetwork: true
    default: false
    }
  }
}
