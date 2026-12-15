import CoreModel
import FeatureAlbums
import FeatureLibrary
import FeatureMemories
import FeaturePeople
import FeaturePlaces
import FeatureShell
import FeatureSpaces
import SwiftUI

/// The Collections page's sections, a view for each size the catalogue offers (`CollectionsCatalogue`): today's shelves are
/// the default (★) sizes, full-width bands; the other sizes are cells of the grid (#1425). A new section registers here, once
/// per size it offers; `CollectionsViewsTests` reads this file and fails for a section or size left out, or a size drawn by
/// its default's view.
extension Registry {
  static func collectionsViews(_ main: MainModel) -> CollectionsViews {
    let f = main.features!, nav = main.nav, library = f.libraryModel, thumbs = main.pictures.thumbs
    var v = CollectionsViews()

    v.register(.pinned, .row) { AnyView(PinnedRow(library, thumbs: thumbs) { nav.open($0) }) }
    v.register(.pinned, .medium) { AnyView(PinnedRow(library, thumbs: thumbs, isLarge: true) { nav.open($0) }) }

    let albums = { (size: WidgetSize) in
      AnyView(AlbumsWidget(f.albums, size: size, all: { nav.open(.albums) }) { nav.open(.album($0)) })
    }
    v.register(.albums, .medium) { AnyView(AlbumsShelf(f.albums, all: { nav.open(.albums) }) { nav.open(.album($0)) }) }
    v.register(.albums, .small) { albums(.small) }
    v.register(.albums, .large) { albums(.large) }
    v.register(.albums, .xlarge) { albums(.xlarge) }

    let spaces = { (size: WidgetSize) in
      AnyView(SpacesWidget(f.spaces, size: size, all: { nav.open(.spaces) }) { nav.open(.space($0)) })
    }
    v.register(.spaces, .medium) { AnyView(SpacesShelf(f.spaces, all: { nav.open(.spaces) }) { nav.open(.space($0)) }) }
    v.register(.spaces, .small) { spaces(.small) }
    v.register(.spaces, .large) { spaces(.large) }
    v.register(.spaces, .xlarge) { spaces(.xlarge) }

    v.register(.quick, .row) { AnyView(QuickTiles(library, thumbs: thumbs) { nav.open($0) }) }

    v.register(.people, .medium) { AnyView(PeopleShelf(f.peopleShelf) { nav.open(.people()) }) }
    v.register(.people, .small) { AnyView(PeopleWidget(f.peopleShelf, size: .small) { nav.open(.people()) }) }
    v.register(.people, .large) { AnyView(PeopleWidget(f.peopleShelf, size: .large) { nav.open(.people()) }) }
    v.register(.people, .xlarge) { AnyView(PeopleWidget(f.peopleShelf, size: .xlarge) { nav.open(.people()) }) }

    v.register(.places, .medium) { AnyView(PlacesOnShelf(places: f.places, nav: nav, strings: main.strings)) }
    let map = { AnyView(PlacesMapWidget(f.places, openMap: { nav.open(.map) }, openPlaces: { nav.open(.places) })) }
    v.register(.places, .small) { map() }
    v.register(.places, .large) { map() }
    v.register(.places, .xlarge) { map() }

    v.register(.memories, .medium) { AnyView(MemoriesShelf(f.memories) { nav.open(.memories) }) }
    v.register(.memories, .small) { AnyView(MemoriesWidget(f.memories, size: .small) { nav.open(.memories) }) }
    v.register(.memories, .large) { AnyView(MemoriesWidget(f.memories, size: .large) { nav.open(.memories) }) }
    v.register(.memories, .xlarge) { AnyView(MemoriesWidget(f.memories, size: .xlarge) { nav.open(.memories) }) }

    assert(v.missing().isEmpty, "a section without a view for a size it offers: \(v.missing())")
    return v
  }
}
