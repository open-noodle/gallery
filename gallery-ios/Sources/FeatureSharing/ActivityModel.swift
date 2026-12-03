import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// How many comments and likes there are (28.5).
public struct ActivityCounts: Hashable, Sendable {
  public var comments: Int
  public var likes: Int

  public init(_ list: [Activity]) {
    comments = list.filter { $0.kind == .comment }.count
    likes = list.filter { $0.kind == .like }.count
  }
}

/// What was said and liked of an album, or of one photo in it (28.1, 28.2). Shown as the server confirmed it; what is typed
/// stays when the server refuses.
@MainActor @Observable public final class ActivityModel {
  @ObservationIgnored public let book: SharingBook
  public let place: ActivityPlace
  public var draft = ""
  private(set) var isSending = false
  private(set) var isLiking = false
  private(set) var failure: String?

  public init(_ book: SharingBook, _ place: ActivityPlace) {
    self.book = book
    self.place = place
  }

  var said: Said<[Activity]> { book.said(place) }
  var counts: ActivityCounts? { said.value.map(ActivityCounts.init) }
  /// Saying something: disabled while its owner does not want it, and what was said stays to read.
  var access: SharingAccess { book.access(.comment, place) }
  var viewer: RemoteId? { book.viewer }
  /// Before it is known what is liked, nothing is.
  var liked: Activity? { said.value?.like(by: viewer, of: place.asset) }
  var canSend: Bool { access == .allowed && !isSending && !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
  var canLike: Bool { access == .allowed && !isLiking && said.value != nil }

  public func appear() { book.refreshActivity(place) }

  /// One's own; in one's own album everybody's.
  func mayRemove(_ one: Activity) -> Bool {
    let own = one.user?.id != nil && one.user?.id == viewer
    return book.access(own ? .removeOwnActivity : .removeOthersActivity, place) == .allowed
  }

  /// Sent once; what is typed meanwhile stays.
  public func send() async {
    guard canSend else { return }
    let text = draft
    isSending = true
    failure = nil
    let error = await book.comment(place, text)
    isSending = false
    if let error {
      failure = book.text.needs(error) ?? book.strings(S.errors_unable_to_add_comment)
    } else if draft == text {
      draft = ""
    }
  }

  /// A tap too many is one like.
  public func toggleLike() async {
    guard canLike else { return }
    isLiking = true
    failure = nil
    let before = liked
    let error: AppError?
    if let before { error = await book.remove(before) } else { error = await book.like(place) }
    isLiking = false
    if let error {
      failure = book.text.needs(error) ?? book.strings(before == nil ? S.activity_like_failed : S.errors_unable_to_remove_reaction)
    }
  }

  public func remove(_ one: Activity) async {
    guard mayRemove(one) else { return }
    failure = nil
    if let error = await book.remove(one) {
      failure = book.text.needs(error) ?? book.strings(S.errors_unable_to_remove_reaction)
    }
  }

  func dismissFailure() { failure = nil }
}
