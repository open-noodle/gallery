import CoreAPI
import CoreModel
import Foundation
import Observation

/// A link that is being made (26.2). What is typed stays when the server refuses; nothing claims success before it answers.
@MainActor @Observable public final class NewLinkModel {
  @ObservationIgnored public let book: SharingBook
  public let draft: LinkDraft
  /// The viewer's role in the space it is made from.
  public let spaceRole: SpaceRole?
  /// How the viewer belongs to the album it is made of.
  public let albumMember: AlbumRelation?
  public var options = LinkOptions()
  private(set) var isBusy = false
  private(set) var error: AppError?
  /// The address once the server made it.
  private(set) var made: String?
  /// Made, but the server's address cannot be had.
  private(set) var madeWithoutAddress = false

  public init(_ book: SharingBook, draft: LinkDraft, spaceRole: SpaceRole? = nil, albumMember: AlbumRelation? = nil) {
    self.book = book
    self.draft = draft
    self.spaceRole = spaceRole
    self.albumMember = albumMember
  }

  var warning: LinkWarning? { LinkWarning.of(draft, knowsSpaceLinks: book.services.knowsSpaceLinks()) }

  var operation: SharingOperation { draft.space != nil ? .linkSpace : draft.album != nil ? .linkAlbum : .linkPhotos }

  /// From a space by one who may, of an album by its owner, of photos by anyone signed in.
  var access: SharingAccess { book.access(operation, album: albumMember, spaceRole: spaceRole) }

  var canCreate: Bool { access == .allowed && !isBusy && warning != .nothingOwned }
  var slugTaken: Bool { isSlugTaken(error) }

  func change(_ next: LinkOptions) {
    options = next
    if error != nil { error = nil }
  }

  /// One link however often it is tapped.
  public func create() async {
    guard canCreate else { return }
    isBusy = true
    error = nil
    var draft = draft
    draft.options = options.trimmed
    switch await book.create(draft) {
    case let .success(link):
      // The domain of links may have changed since the server's settings were read.
      await book.services.refreshFacts()
      if let address = book.address(link) {
        made = address
        book.services.copy(address)
      } else {
        madeWithoutAddress = true
      }
    case let .failure(failure): error = failure
    }
    isBusy = false
  }
}

/// A link of the viewer's that is being changed or deleted (26.3, 26.4).
@MainActor @Observable public final class EditLinkModel {
  @ObservationIgnored public let book: SharingBook
  public let id: RemoteId
  /// What was there when the page was opened, to send what is different from it.
  private(set) var from: LinkOptions?
  public var options = LinkOptions()
  private(set) var isBusy = false
  private(set) var error: AppError?
  private(set) var failedTo: Failure = .edit
  /// Deleted or saved: the page goes.
  private(set) var isDone = false
  private var isDeleting = false

  enum Failure { case edit, delete }

  public init(_ book: SharingBook, id: RemoteId) {
    self.book = book
    self.id = id
    if let link { begin(link) }
  }

  var link: SharedLink? { book.links.value?.first { $0.id == id } }
  /// Read, and not there: deleted elsewhere. Not while it is deleted here.
  var isGone: Bool { book.links.value != nil && link == nil && !isDeleting && !isDone }
  var access: SharingAccess { book.access(.editLink) }
  var slugTaken: Bool { isSlugTaken(error) }

  func appear() {
    if link == nil { book.refreshLinks() }
    if from == nil, let link { begin(link) }
  }

  private func begin(_ link: SharedLink) {
    from = link.options
    options = link.options
  }

  func change(_ next: LinkOptions) {
    options = next
    if error != nil { error = nil }
  }

  public func save() async {
    guard let link, let from, access == .allowed, !isBusy else { return }
    isBusy = true
    error = nil
    // What is changed elsewhere meanwhile is not taken back: only what differs from the page's start is sent.
    let result = await book.edit(link, from: from, to: options.trimmed)
    isBusy = false
    failedTo = .edit
    error = result.error
    if error == nil { isDone = true }
  }

  public func delete() async {
    guard access == .allowed, !isBusy else { return }
    isBusy = true
    isDeleting = true
    error = await book.delete(id)
    failedTo = .delete
    isBusy = false
    isDeleting = false
    if error == nil { isDone = true }
  }
}
