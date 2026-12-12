import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// Who the viewer shares with, who shares with them, and adding and removing (27.1). The list is the synced rows: there
/// without the server; changes wait for it.
@MainActor @Observable public final class PartnersModel {
  @ObservationIgnored public let book: SharingBook
  private(set) var candidates: Result<[SharingUser], AppError>?
  private(set) var isLoadingCandidates = false
  private(set) var busy: Set<RemoteId> = []
  private(set) var failure: String?

  public init(_ book: SharingBook) { self.book = book }

  var partners: Said<Partners> { book.partners }
  var access: SharingAccess { book.access(.addPartner) }

  public func appear() { book.refreshPartners() }

  func loadCandidates() async {
    isLoadingCandidates = true
    candidates = nil
    candidates = await book.candidates()
    isLoadingCandidates = false
  }

  func add(_ user: SharingUser) async {
    guard access == .allowed, !busy.contains(user.id) else { return }
    busy.insert(user.id)
    let error = await book.addPartner(user)
    busy.remove(user.id)
    failure = error.map { book.text.needs($0) ?? book.strings(S.errors_unable_to_add_partners) }
  }

  func remove(_ user: RemoteId) async {
    guard access == .allowed, !busy.contains(user) else { return }
    busy.insert(user)
    let error = await book.removePartner(user)
    busy.remove(user)
    failure = error.map { book.text.needs($0) ?? book.strings(S.errors_unable_to_remove_partner) }
  }

  func dismissFailure() { failure = nil }
}

/// The switch above a partner's photos (27.2): changed when the server has taken it, and not before.
@MainActor @Observable public final class PartnerModel {
  @ObservationIgnored public let book: SharingBook
  public let user: RemoteId
  private(set) var isBusy = false
  private(set) var failure: String?

  public init(_ book: SharingBook, user: RemoteId) {
    self.book = book
    self.user = user
  }

  /// Nil while partners are read, or when they do not share any more.
  public var partner: Partner? { book.partners.value?.sharedBy.first { $0.id == user } }
  var isGone: Bool { book.partners.value != nil && partner == nil }
  var access: SharingAccess { book.access(.partnerInTimeline) }

  public func appear() { if book.partners.value == nil { book.refreshPartners() } }

  public func show(_ on: Bool) async {
    guard access == .allowed, !isBusy, partner != nil else { return }
    isBusy = true
    failure = nil
    let error = await book.show(user, inTimeline: on)
    isBusy = false
    failure = error.map { book.text.needs($0) ?? book.strings(S.partner_timeline_failed) }
  }
}

extension SharingBook {
  var text: SharingText { SharingText(strings: strings) }
}
