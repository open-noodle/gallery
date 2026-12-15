import CoreModel
import FeatureAlbums
import FeatureLibrary
import FeatureMemories
import FeaturePeople
import FeatureShell
import FeatureSpaces
import SwiftUI

/// The Collections page's sections, a view for each size the catalogue offers (`CollectionsCatalogue`): today's shelves are
/// the default (★) sizes. A size not built yet draws the section's default view. A new section registers here, once per
/// size it offers; `CollectionsViewsTests` reads this file and fails for a section or size left out.
extension Registry {
  static func collectionsViews(_ main: MainModel) -> CollectionsViews {
    let f = main.features!, nav = main.nav, library = f.libraryModel, thumbs = main.pictures.thumbs
    var v = CollectionsViews()

    let pinned: CollectionsViews.Draw = { AnyView(PinnedRow(library, thumbs: thumbs) { nav.open($0) }) }
    v.register(.pinned, .row, pinned)
    v.register(.pinned, .medium, pinned)

    let albums: CollectionsViews.Draw = { AnyView(AlbumsShelf(f.albums, all: { nav.open(.albums) }) { nav.open(.album($0)) }) }
    v.register(.albums, .medium, albums)
    v.register(.albums, .small, albums)
    v.register(.albums, .large, albums)

    let spaces: CollectionsViews.Draw = { AnyView(SpacesShelf(f.spaces, all: { nav.open(.spaces) }) { nav.open(.space($0)) }) }
    v.register(.spaces, .medium, spaces)
    v.register(.spaces, .small, spaces)
    v.register(.spaces, .large, spaces)

    v.register(.quick, .row) { AnyView(QuickTiles(library, thumbs: thumbs) { nav.open($0) }) }

    let people: CollectionsViews.Draw = { AnyView(PeopleShelf(f.peopleShelf) { nav.open(.people()) }) }
    v.register(.people, .medium, people)
    v.register(.people, .small, people)
    v.register(.people, .large, people)

    let places: CollectionsViews.Draw = { AnyView(PlacesOnShelf(places: f.places, nav: nav, strings: main.strings)) }
    v.register(.places, .medium, places)
    v.register(.places, .small, places)

    let memories: CollectionsViews.Draw = { AnyView(MemoriesShelf(f.memories) { nav.open(.memories) }) }
    v.register(.memories, .medium, memories)
    v.register(.memories, .small, memories)
    v.register(.memories, .large, memories)

    assert(v.missing().isEmpty, "a section without a view for a size it offers: \(v.missing())")
    return v
  }
}
