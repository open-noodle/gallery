import CoreModel
import Foundation
import Testing
import GalleryStrings
import SwiftUI
import UIDesign
@testable import FeatureShell

struct LibraryRowTests {
  @Test func theLibraryHoldsWhatOfAlbumsAndSpacesTheBarHasNoPlaceFor() {
    let rows = [
      LibraryRow("albums", "", S.albums, .albums, place: .albums), LibraryRow("spaces", "", S.albums, .spaces, place: .spaces),
      LibraryRow("people", "", S.albums, .people()),
    ]
    // As it came, a phone's bar has both, as a tablet's does.
    #expect(LibraryRow.shown(rows, bar: ShellBar(registered: everything).places).map(\.id) == ["people"])
    #expect(LibraryRow.shown(rows, bar: ShellBar(registered: everything, isWide: true).places).map(\.id) == ["people"])
    // Arranged with only one of them, the other is in the Library.
    let spacesOnly = ShellBar(registered: everything, chosen: [.photos, .spaces, .library, .search])
    #expect(LibraryRow.shown(rows, bar: spacesOnly.places).map(\.id) == ["albums", "people"])
    let albumsOnly = ShellBar(registered: everything, chosen: [.photos, .albums, .library, .search])
    #expect(LibraryRow.shown(rows, bar: albumsOnly.places).map(\.id) == ["spaces", "people"])
    // A server without spaces: the bar has Albums, and no row leads to spaces that are not there either (the app leaves it out).
    #expect(LibraryRow.shown(rows, bar: ShellBar(registered: everything, hasSpaces: false).places).map(\.id) == ["spaces", "people"])
  }
}

/// `library_collection_order_test.dart`: the shelf of Albums leads where the bar has Spaces, that of Spaces where it has Albums,
/// neither where the bar has both: as it came, a phone's bar has both, as a tablet's does. The app adds no Spaces shelf
/// for a server without spaces.
@MainActor struct LibraryShelfTests {
  private let shelves = [
    LibraryShelf(place: .albums) { AnyView(EmptyView()) }, LibraryShelf(place: .spaces) { AnyView(EmptyView()) },
    LibraryShelf { AnyView(EmptyView()) },
  ]

  private func shown(_ bar: ShellBar) -> [ShellPlace?] { LibraryShelf.shown(shelves, bar: bar.places).map(\.place) }

  @Test func theLeadShelfIsTheOneTheBarDoesNotShow() {
    #expect(shown(ShellBar(registered: everything)) == [nil])
    #expect(shown(ShellBar(registered: everything, isWide: true)) == [nil])
    #expect(shown(ShellBar(registered: everything, chosen: [.photos, .spaces, .library, .search])) == [.albums, nil])
    #expect(shown(ShellBar(registered: everything, chosen: [.photos, .albums, .library, .search])) == [.spaces, nil])
    #expect(LibraryShelf.shown(Array(shelves.prefix(1) + shelves.suffix(1)), bar: ShellBar(registered: everything, hasSpaces: false).places)
      .map(\.place) == [nil])
  }
}

@MainActor
struct ShellToastTests {
  /// The shell's own toast and the actions' would stand on each other: once the actions' are there, the shell speaks there.
  @Test func theShellSpeaksThroughTheActionsToastsOnceThereAreAny() {
    let shell = ShellContext()
    shell.say("one")
    #expect(shell.toast?.text == "one")
    let toasts = Toasts()
    shell.toasts = toasts
    var undone = false
    shell.say("two") { undone = true }
    #expect(toasts.current?.text == "two" && shell.toast?.text == "one")
    toasts.current?.undo?()
    #expect(undone)
  }
}

private let everything = Set(ShellPlace.allCases)
private let album = Route.album(RemoteId(high: 1, low: 2)), space = Route.space(RemoteId(high: 1, low: 3))

struct ShellBarTests {
  @Test func aPhoneAndATabletBothHaveAlbumsAndSpaces() {
    for wide in [true, false] {
      #expect(ShellBar(registered: everything, isWide: wide).places == [.photos, .albums, .spaces, .library, .search])
    }
  }

  @Test func withoutSpacesOnTheServerThereAreNone() {
    for wide in [true, false] {
      #expect(ShellBar(registered: everything, isWide: wide, hasSpaces: false).places == [.photos, .albums, .library, .search])
    }
  }

  @Test func aPlaceAppearsWhenItsSliceDoes() {
    #expect(ShellBar(registered: [.photos]).places == [.photos])
    #expect(ShellBar(registered: [.photos, .albums]).places == [.photos, .albums], "Spaces not there yet")
    #expect(ShellBar(registered: [.photos, .spaces]).places == [.photos, .spaces], "Albums not there yet")
    #expect(ShellBar(registered: [.photos, .library], isWide: true).places == [.photos, .library])
  }
}

@MainActor
struct ShellModelTests {
  private func model(_ bar: ShellBar = ShellBar(registered: everything), _ saved: ShellModel.Saved = .init()) -> ShellModel {
    ShellModel(bar, saved: saved)
  }

  @Test func whenATabletsWindowBecomesNarrowTheLibraryHoldsWhatLeftTheBar() {
    // Never arranged, the narrow bar has both too: nobody moves.
    let same = model(ShellBar(registered: everything, isWide: true))
    same.select(.albums)
    same.set(ShellBar(registered: everything))
    #expect(same.place == .albums)
    // A phone's bar arranged with Spaces only.
    let phone: [ShellPlace] = [.photos, .spaces, .library, .search]
    let m = model(ShellBar(registered: everything, isWide: true, chosen: phone))
    m.select(.albums)
    m.set(ShellBar(registered: everything, chosen: phone))
    #expect(m.place == .library)
    let other = model(ShellBar(registered: everything, isWide: true, chosen: phone))
    other.select(.spaces)
    other.set(ShellBar(registered: everything, chosen: phone))
    #expect(other.place == .spaces, "still in the bar")
    let bare = model(ShellBar(registered: [.photos, .albums, .spaces], isWide: true, chosen: phone))
    bare.select(.albums)
    bare.set(ShellBar(registered: [.photos, .albums, .spaces], chosen: phone))
    #expect(bare.place == .spaces, "there is no Library yet")
  }

  @Test func aServerThatTurnsOutToHaveNoSpacesSendsNobodyIntoNothing() {
    for wide in [false, true] {
      let m = model(ShellBar(registered: everything, isWide: wide))
      m.select(.spaces)
      m.set(ShellBar(registered: everything, isWide: wide, hasSpaces: false))
      #expect(m.place == .albums, "not the Library, which has no spaces either")
    }
    let lone = model(ShellBar(registered: [.photos, .spaces]))
    lone.select(.spaces)
    lone.set(ShellBar(registered: [.photos, .spaces], hasSpaces: false))
    #expect(lone.place == .photos)
  }

  @Test func tappedAgainAPlaceClosesWhatWasOpenedAndThenGoesToItsTop() {
    let m = model()
    var again = 0, taps: [ShellPlace] = []
    for place in ShellPlace.allCases { m.onTap[place] = { taps.append(place) } }
    m.onAgain[.library] = { again += 1 }
    m.select(.library)
    #expect(again == 0)
    m.open(album)
    m.open(space)
    m.select(.library)
    #expect(m.paths[.library] == [] && again == 0)
    m.select(.library)
    #expect(again == 1 && m.place == .library)
    #expect(taps == [.library, .library, .library], "what comes from the server is read again with each tap")
  }

  @Test func leavingAPlaceClosesWhatWasOpenedInIt() {
    let m = model()
    m.open(album, in: .library)
    m.select(.spaces)
    #expect((m.paths[.library] ?? []).isEmpty, "back in the Library it is the list of albums, not the album")
    m.open(space)
    m.select(.photos)
    #expect((m.paths[.spaces] ?? []).isEmpty)
    m.select(.spaces)
    #expect(m.place == .spaces && (m.paths[.spaces] ?? []).isEmpty)
    // Opened from elsewhere, in another place: that place shows it, and the one left is closed.
    m.open(album)
    m.open(space, in: .library)
    #expect(m.place == .library && m.paths[.library] == [space] && (m.paths[.spaces] ?? []).isEmpty)
  }

  @Test func inViewOnlyThereAreThePhotosAndNothingElse() {
    let m = model()
    var refused = 0
    m.onRefused = { refused += 1 }
    m.select(.library)
    var bar = m.bar
    bar.readOnly = true
    m.set(bar)
    #expect(m.place == .photos)
    for place in ShellPlace.allCases where place != .photos { m.select(place) }
    #expect(m.place == .photos && refused == ShellPlace.allCases.count - 1)
    m.open(album, in: .library)
    #expect(m.place == .photos)
    var again = 0
    m.onAgain[.photos] = { again += 1 }
    m.paths = [:]
    m.select(.photos)
    #expect(again == 1, "the top is for everyone")
    bar.readOnly = false
    m.set(bar)
    m.select(.library)
    #expect(m.place == .library)
    #expect(model(ShellBar(registered: everything, readOnly: true), .init(place: "library")).place == .photos)
  }

  @Test func whereSomeoneWasIsFoundAgain() throws {
    let m = model()
    m.select(.spaces)
    m.open(album)
    m.open(space)
    let kept = try JSONEncoder().encode(m.saved)
    let back = model(ShellBar(registered: everything), try JSONDecoder().decode(ShellModel.Saved.self, from: kept))
    #expect(back.place == .spaces && back.paths[.spaces] == [album, space] && back.saved == m.saved)
  }

  @Test func whatALaterVersionKeptIsNoError() throws {
    func read(_ text: String) throws -> ShellModel { model(ShellBar(registered: everything), try JSONDecoder().decode(ShellModel.Saved.self, from: Data(text.utf8))) }
    #expect(try read(#"{"place":"cleanup","paths":{"cleanup":[]}}"#).place == .photos)
    let m = try read(#"{"place":"library","paths":{"library":[{"unknown":{}}],"spaces":[{"settings":{}}],"x":7}}"#)
    #expect(m.place == .library && m.paths[.library] == nil && m.paths[.spaces] == [.settings])
    #expect(try read("{}").place == .photos)
    #expect(try read(#"{"place":7,"paths":[]}"#).place == .photos)
  }

  @Test func aPlaceThatIsNotThereAnyMoreIsNotGoneBackTo() {
    #expect(model(ShellBar(registered: [.photos]), .init(place: "library")).place == .photos)
    #expect(model(ShellBar(registered: everything, chosen: [.photos, .albums, .library, .search]), .init(place: "spaces")).place == .albums)
    #expect(model(ShellBar(registered: everything), .init(place: "spaces")).place == .spaces, "as it came, Spaces is in the bar")
    #expect(model(ShellBar(registered: everything, hasSpaces: false), .init(place: "spaces")).place == .albums)
  }
}

@MainActor
struct PendingLinkTests {
  private let link = "noodle-gallery-preview://album?id=00000000-0000-0001-0000-000000000002"

  @Test func aLinkWaitsForTheSignInAndIsFollowedOnce() {
    let pending = PendingLink()
    #expect(pending.receive(link, signedIn: false) == nil && pending.waiting == album)
    #expect(pending.signedIn() == album && pending.signedIn() == nil && pending.waiting == nil)
  }

  @Test func whoIsSignedInGoesThereAtOnce() {
    let pending = PendingLink()
    #expect(pending.receive(link, signedIn: true) == album && pending.waiting == nil)
  }

  @Test func theLastOneCountsAndWhatIsNoLinkChangesNothing() {
    let pending = PendingLink()
    _ = pending.receive(link, signedIn: false)
    _ = pending.receive("noodle-gallery-preview://space?id=00000000-0000-0001-0000-000000000003", signedIn: false)
    #expect(pending.receive("noodle-gallery-preview://nowhere", signedIn: false) == nil)
    #expect(pending.receive("https://example.com", signedIn: false) == nil)
    #expect(pending.signedIn() == space)
  }

  /// The server's own address is followed, another server's neither now nor after a sign-in.
  @Test func onlyTheSignedInServersAddressIsFollowed() {
    let pending = PendingLink(), server = "https://photos.example/api"
    #expect(pending.receive("https://photos.example/albums/00000000-0000-0001-0000-000000000002", signedIn: true, server: server) == album)
    #expect(pending.receive("https://other.example/albums/00000000-0000-0001-0000-000000000002", signedIn: true, server: server) == nil)
    #expect(pending.receive("https://photos.example/albums/00000000-0000-0001-0000-000000000002", signedIn: false, server: server) == nil)
    #expect(pending.waiting == nil)
  }
}
