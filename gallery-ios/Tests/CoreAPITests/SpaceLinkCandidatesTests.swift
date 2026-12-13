import CoreModel
import Testing
@testable import CoreAPI

/// `space_link_album_candidates_test.dart`: the albums the link picker offers.
struct SpaceLinkCandidatesTests {
  private func album(_ n: UInt64, _ name: String, _ role: AlbumRole?) -> Album {
    var album = Album(id: RemoteId(high: 9, low: n), name: name)
    album.role = role
    return album
  }

  private func ids(_ albums: [Album]) -> Set<UInt64> { Set(albums.map(\.id.low)) }

  @Test func theViewersOwnAndThoseTheyEditButNotThoseTheyOnlySee() {
    let all = [album(1, "Mine", .owner), album(2, "Edited", .editor), album(3, "Seen", .viewer), album(4, "Unknown", nil)]
    #expect(ids(linkableAlbums(all, linked: [])) == [1, 2])
  }

  @Test func whatIsLinkedAlreadyIsLeftOut() {
    #expect(linkableAlbums([album(1, "Mine", .owner)], linked: [RemoteId(high: 9, low: 1)]).isEmpty)
  }

  @Test func theQueryIsANameThatContainsItWhateverTheCase() {
    let all = [album(5, "Hawaii 2025", .owner), album(6, "Sunsets", .owner), album(7, "Beach hawaii", .owner)]
    #expect(ids(linkableAlbums(all, linked: [], query: "HAWAII")) == [5, 7])
    #expect(ids(linkableAlbums(all, linked: [], query: "")) == [5, 6, 7])
  }

  @Test func allRulesAtOnce() {
    let all = [album(1, "Paris Trip", .owner), album(2, "Paris 2", .owner), album(3, "Paris View", .viewer), album(4, "Paris Edit", .editor)]
    #expect(ids(linkableAlbums(all, linked: [RemoteId(high: 9, low: 2)], query: "paris")) == [1, 4])
  }
}
