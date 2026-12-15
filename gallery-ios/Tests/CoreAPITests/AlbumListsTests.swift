import CoreModel
import Testing
@testable import CoreAPI

/// `remote_album_service_test.dart` (sorting, searching), `collection_sort_button_test.dart` (choosing).
struct AlbumListsTests {
  private func album(
    _ name: String, _ n: UInt64 = 1, description: String = "", photos: Int = 0, created: Int64 = 0, updated: Int64 = 0, first: Int64? = nil,
    last: Int64? = nil, role: AlbumRole? = .owner, pinned: Bool = false
  ) -> Album {
    var album = Album(id: RemoteId(high: 0, low: n), name: name, createdAt: created, updatedAt: updated)
    album.description = description
    album.photos = photos
    album.firstAt = first
    album.lastAt = last
    album.role = role
    album.isPinned = pinned
    return album
  }

  private func order(_ albums: [Album], _ mode: AlbumSortMode, reverse: Bool = false) -> [String] {
    sortAlbums(albums, AlbumSort(mode, reverse: reverse)).map(\.name)
  }

  /// Every mode orders these in its own way, so one that reads another's field is found.
  private var each: [Album] {
    [
      album("a", 1, photos: 2, created: 3, updated: 1, first: 20, last: 70), album("b", 2, photos: 3, created: 1, updated: 2, first: 30, last: 50),
      album("c", 3, photos: 1, created: 2, updated: 3, first: 10, last: 60),
    ]
  }

  @Test func eachModeOrdersByItsOwnAndAsItComes() {
    #expect(order(each, .title) == ["a", "b", "c"])
    #expect(order(each, .photoCount) == ["b", "a", "c"])
    #expect(order(each, .lastModified) == ["c", "b", "a"])
    #expect(order(each, .created) == ["a", "c", "b"])
    #expect(order(each, .mostRecent) == ["a", "c", "b"])
    #expect(order(each, .oldest) == ["c", "a", "b"])
    for mode in AlbumSortMode.allCases { #expect(order(each, mode, reverse: true) == order(each, mode).reversed(), "\(mode)") }
  }

  @Test func withoutPhotosAnAlbumIsLastWhicheverWay() {
    let albums = [album("none", 1), album("old", 2, first: 1, last: 1), album("new", 3, first: 2, last: 2)]
    for mode in [AlbumSortMode.mostRecent, .oldest] {
      for reverse in [false, true] { #expect(order(albums, mode, reverse: reverse).last == "none", "\(mode) \(reverse)") }
    }
  }

  @Test func tiesAreByNameAndThenByIdWhicheverWay() {
    let albums = [album("B", 3, photos: 1), album("a", 2, photos: 1), album("a", 1, photos: 1)]
    for reverse in [false, true] {
      let sorted = sortAlbums(albums, AlbumSort(.photoCount, reverse: reverse))
      #expect(sorted.map(\.name) == ["a", "a", "B"] && sorted.map(\.id.low) == [1, 2, 3])
    }
  }

  /// `remote_album_service_test.dart`'s pinned cases: pinned ones first, each part in the mode's order, turned around or not.
  @Test func pinnedOnesComeFirstInEveryModeAndEitherWay() {
    let albums = [
      album("Unpinned Old", 1, created: 2019), album("Pinned Old", 2, created: 2020, pinned: true), album("Unpinned New", 3, created: 2023),
      album("Pinned New", 4, created: 2024, pinned: true),
    ]
    #expect(order(albums, .created) == ["Pinned New", "Pinned Old", "Unpinned New", "Unpinned Old"])
    #expect(order(albums, .created, reverse: true) == ["Pinned Old", "Pinned New", "Unpinned Old", "Unpinned New"])
    var mixed = each
    mixed[2].isPinned = true
    for mode in AlbumSortMode.allCases {
      for reverse in [false, true] {
        let plain = order(each, mode, reverse: reverse)
        #expect(order(mixed, mode, reverse: reverse) == ["c"] + plain.filter { $0 != "c" }, "\(mode) \(reverse)")
      }
    }
  }

  @Test func theOneThatIsChosenTurnsAroundAndAnotherBeginsAsItComes() {
    let sort = AlbumSort(.title)
    #expect(sort.order == .asc && AlbumSort().order == .desc)
    let turned = sort.choosing(.title)
    #expect(turned == AlbumSort(.title, reverse: true) && turned.order == .desc)
    #expect(turned.choosing(.title) == sort)
    #expect(turned.choosing(.created) == AlbumSort(.created))
  }

  @Test func aQueryIsLookedForInNamesAndDescriptionsInAnyCase() {
    let albums = [album("Alps", 1), album("Sea", 2, description: "Not the ALPS"), album("City", 3)]
    #expect(filterAlbums(albums, query: " alps ").map(\.name) == ["Alps", "Sea"])
    #expect(filterAlbums(albums, query: " ").count == 3)
    #expect(filterAlbums(albums, query: "x").isEmpty)
  }

  @Test func mineAreThoseIOwnAndTheOthersAreSharedWithMe() {
    let albums = [album("mine", 1), album("edit", 2, role: .editor), album("view", 3, role: .viewer), album("unknown", 4, role: nil)]
    #expect(filterAlbums(albums, query: "", .mine).map(\.name) == ["mine"])
    #expect(filterAlbums(albums, query: "", .sharedWithMe).map(\.name) == ["edit", "view", "unknown"])
    #expect(filterAlbums(albums, query: "e", .sharedWithMe).map(\.name) == ["edit", "view"])
  }
}

/// `album_permissions_test.dart`, `album_option_widget_test.dart` and who sees what on the pages.
struct AlbumPolicyTests {
  private let all = AlbumContext(Capabilities([.albumEditors, .spaceAlbums, .albumPinning], loaded: true))

  private func offered(_ role: AlbumRole?, _ context: AlbumContext) -> Set<AlbumOperation> {
    Set(AlbumOperation.allCases.filter { albumAccess($0, role, context) == .allowed })
  }

  @Test func whoMayWhat() {
    #expect(offered(.owner, all) == Set(AlbumOperation.allCases).subtracting([.leave]))
    #expect(offered(.editor, all) == [.edit, .addPhotos, .leave])
    #expect(offered(.viewer, all) == [.leave])
    #expect(offered(nil, all).isEmpty, "a role that is not known grants nothing")
  }

  @Test func whatTheServerLacksIsNotOffered() {
    let old = AlbumContext(Capabilities([], loaded: true))
    #expect(offered(.editor, old) == [.addPhotos, .leave])
    #expect(offered(.owner, old).isDisjoint(with: [.linkToSpace, .unlinkFromSpace, .pin]) && offered(.owner, old).contains(.edit))
  }

  @Test func withoutTheServerAllOfItIsThereAndDisabled() {
    var offline = all
    offline.isOnline = false
    for operation in AlbumOperation.allCases {
      for role in [AlbumRole.owner, .editor, .viewer] {
        let online = albumAccess(operation, role, all)
        #expect(albumAccess(operation, role, offline) == (online == .allowed ? .offline : online))
      }
    }
  }

  @Test func toLookAtNothingIsOffered() {
    var looking = all
    looking.readOnly = true
    for role in [AlbumRole.owner, .editor, .viewer] { #expect(offered(role, looking).isEmpty) }
  }

  @Test func aPickerLeavesOutOnlyWhatIsKnownToBeAViewersAlbum() {
    #expect(!mayReceivePhotos(.viewer))
    #expect(mayReceivePhotos(.editor) && mayReceivePhotos(.owner))
    #expect(mayReceivePhotos(nil), "a role that has not arrived does not hide an album")
    let roles: [AlbumRole?] = [.owner, .viewer, nil, .editor]
    #expect(roles.filter(mayReceivePhotos) == [.owner, nil, .editor], "in their order")
    #expect([AlbumRole.viewer, .viewer].filter { mayReceivePhotos($0) }.isEmpty)
  }

  @Test func aRoleThisVersionDoesNotKnowIsNone() {
    #expect(AlbumRole(wire: "curator") == nil && AlbumRole(wire: nil) == nil && AlbumRole(wire: "editor") == .editor)
  }
}
