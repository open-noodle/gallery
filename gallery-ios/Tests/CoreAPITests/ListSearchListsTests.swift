import CoreModel
import Testing
@testable import CoreAPI

/// List search on the Albums and Spaces lists (search spec 6.9): fuzzy matching in the list's order, owner and member tokens from
/// "@", and the Spaces filter row (All · Mine · Shared with me).
struct ListSearchListsTests {
  private static let anna = AlbumUser(id: RemoteId(high: 9, low: 1), name: "Anna"), ben = AlbumUser(id: RemoteId(high: 9, low: 2), name: "Ben")
  private static let me = AlbumUser(id: RemoteId(high: 9, low: 3), name: "Maria")

  private func album(_ name: String, _ n: UInt64, description: String = "", owner: AlbumUser? = me) -> Album {
    var album = Album(id: RemoteId(high: 0, low: n), name: name)
    album.description = description
    album.owner = owner
    album.role = owner == Self.me ? .owner : .editor
    return album
  }

  private func space(_ name: String, _ n: UInt64, role: SpaceRole? = .owner, members: [AlbumUser] = []) -> Space {
    var space = Space(id: RemoteId(high: 1, low: n), name: name, createdBy: Self.me.id)
    space.role = role
    space.members = ([Self.me] + members).map { SpaceMember($0, $0 == Self.me ? role : .viewer) }
    return space
  }

  private func token(_ user: AlbumUser) -> ListToken { ListToken(id: "\(user.id)", name: user.name) }

  // MARK: Albums

  /// Given albums in their sort, when a name is typed with a typo, a year's ending or in another word order, then those that
  /// match stay in the sort's order; the description matches too.
  @Test func albumsMatchFuzzilyInTheirOrder() {
    let albums = [album("Summer 2024", 1), album("Lisbon", 2, description: "Surf and sardines"), album("Summer in Portugal", 3)]
    #expect(searchAlbums(albums, ListQuery(text: "sumer")).map(\.name) == ["Summer 2024", "Summer in Portugal"])
    #expect(searchAlbums(albums, ListQuery(text: "24")).map(\.name) == ["Summer 2024"])
    #expect(searchAlbums(albums, ListQuery(text: "portugal summer")).map(\.name) == ["Summer in Portugal"])
    #expect(searchAlbums(albums, ListQuery(text: "sardines")).map(\.name) == ["Lisbon"])
    #expect(searchAlbums(albums, ListQuery()).count == 3)
  }

  /// Given owner tokens, then only their albums stay; two owners keep the albums of either. An album whose owner has not been
  /// synced is nobody's.
  @Test func ownerTokensKeepTheirAlbums() {
    let albums = [album("A", 1), album("B", 2, owner: Self.anna), album("C", 3, owner: Self.ben), album("D", 4, owner: nil)]
    #expect(searchAlbums(albums, ListQuery(tokens: [token(Self.anna)])).map(\.name) == ["B"])
    #expect(searchAlbums(albums, ListQuery(tokens: [token(Self.anna), token(Self.ben)])).map(\.name) == ["B", "C"])
    #expect(searchAlbums(albums, ListQuery(text: "c", tokens: [token(Self.anna), token(Self.ben)])).map(\.name) == ["C"])
    #expect(searchAlbums(albums, ListQuery(text: "@an")).count == 4, "what follows @ names people, not albums")
  }

  /// Given albums, then "@" offers their owners, each once, counted.
  @Test func albumOwnersAreOffered() {
    let albums = [album("A", 1), album("B", 2, owner: Self.anna), album("C", 3, owner: Self.anna), album("D", 4, owner: nil)]
    #expect(albumOwners(albums) == [
      ListPerson(id: "\(Self.anna.id)", name: "Anna", count: 2), ListPerson(id: "\(Self.me.id)", name: "Maria", count: 1),
    ])
  }

  // MARK: Spaces

  /// Given spaces in their sort, when a name is typed, then those that match stay in that order.
  @Test func spacesMatchFuzzilyInTheirOrder() {
    let spaces = [space("Grandma's garden", 1), space("Climbing club", 2), space("Gardening", 3)]
    #expect(searchSpaces(spaces, ListQuery(text: "garden"), .all).map(\.name) == ["Grandma's garden", "Gardening"])
    #expect(searchSpaces(spaces, ListQuery(text: "clmbing")).map(\.name) == ["Climbing club"])
  }

  /// Given the filter row, then Mine keeps the spaces the viewer owns, Shared with me the others; a role that has not arrived
  /// is not the viewer's own.
  @Test func theFilterRowSplitsMineFromShared() {
    let spaces = [space("Mine", 1, role: .owner), space("Theirs", 2, role: .editor), space("Viewed", 3, role: .viewer), space("Odd", 4, role: nil)]
    #expect(searchSpaces(spaces, ListQuery(), .mine).map(\.name) == ["Mine"])
    #expect(searchSpaces(spaces, ListQuery(), .sharedWithMe).map(\.name) == ["Theirs", "Viewed", "Odd"])
    #expect(searchSpaces(spaces, ListQuery(), .all).count == 4)
  }

  /// Given member tokens ("with Anna"), then the spaces with every one of them stay.
  @Test func memberTokensKeepSpacesWithAllOfThem() {
    let spaces = [space("A", 1, members: [Self.anna]), space("B", 2, members: [Self.anna, Self.ben]), space("C", 3, members: [Self.ben])]
    #expect(searchSpaces(spaces, ListQuery(tokens: [token(Self.anna)])).map(\.name) == ["A", "B"])
    #expect(searchSpaces(spaces, ListQuery(tokens: [token(Self.anna), token(Self.ben)])).map(\.name) == ["B"])
  }

  /// Given spaces, then "@" offers their members other than the viewer, each once, counted.
  @Test func spaceMembersAreOffered() {
    let spaces = [space("A", 1, members: [Self.anna]), space("B", 2, members: [Self.anna, Self.ben])]
    #expect(spaceMembers(spaces, except: Self.me.id) == [
      ListPerson(id: "\(Self.anna.id)", name: "Anna", count: 2), ListPerson(id: "\(Self.ben.id)", name: "Ben", count: 1),
    ])
  }
}
