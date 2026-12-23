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

    // Favorites, Videos and Recently added: today's quick tile at tile size, the list's pin widget at the others.
    let quick = { (list: LibraryList, size: WidgetSize) in
      AnyView(QuickListWidget(library, list: list, size: size, thumbs: thumbs) { nav.open($0) })
    }
    v.register(.favorites, .tile) { quick(.favorites, .tile) }
    v.register(.favorites, .strip) { quick(.favorites, .strip) }
    v.register(.favorites, .small) { quick(.favorites, .small) }
    v.register(.favorites, .medium) { quick(.favorites, .medium) }

    v.register(.videos, .tile) { quick(.videos, .tile) }
    v.register(.videos, .strip) { quick(.videos, .strip) }
    v.register(.videos, .small) { quick(.videos, .small) }
    v.register(.videos, .medium) { quick(.videos, .medium) }

    v.register(.recentlyAdded, .tile) { quick(.recentlyAdded, .tile) }
    v.register(.recentlyAdded, .strip) { quick(.recentlyAdded, .strip) }
    v.register(.recentlyAdded, .small) { quick(.recentlyAdded, .small) }
    v.register(.recentlyAdded, .medium) { quick(.recentlyAdded, .medium) }

    v.register(.people, .medium) { AnyView(PeopleShelf(f.peopleShelf) { nav.open(.people()) }) }
    v.register(.people, .small) { AnyView(PeopleWidget(f.peopleShelf, size: .small) { nav.open(.people()) }) }
    v.register(.people, .large) { AnyView(PeopleWidget(f.peopleShelf, size: .large) { nav.open(.people()) }) }
    v.register(.people, .xlarge) { AnyView(PeopleWidget(f.peopleShelf, size: .xlarge) { nav.open(.people()) }) }

    v.register(.places, .medium) { AnyView(PlacesOnShelf(places: f.places, nav: nav, strings: main.strings)) }
    // Small is the map; large and extra large the places as cards, the newest first, each opening its photos.
    v.register(.places, .small) { AnyView(PlacesMapWidget(f.places, openMap: { nav.open(.map) }) { nav.open(.places) }) }
    let cards = { (size: WidgetSize) in
      AnyView(PlacesCardsWidget(f.places, size: size, openMap: { nav.open(.map) }, openPlaces: { nav.open(.places) }) { nav.open(.place($0)) })
    }
    v.register(.places, .large) { cards(.large) }
    v.register(.places, .xlarge) { cards(.xlarge) }

    v.register(.memories, .medium) { AnyView(MemoriesShelf(f.memories) { nav.open(.memories) }) }
    v.register(.memories, .small) { AnyView(MemoriesWidget(f.memories, size: .small) { nav.open(.memories) }) }
    v.register(.memories, .large) { AnyView(MemoriesWidget(f.memories, size: .large) { nav.open(.memories) }) }
    v.register(.memories, .xlarge) { AnyView(MemoriesWidget(f.memories, size: .xlarge) { nav.open(.memories) }) }

    assert(v.missing().isEmpty, "a section without a view for a size it offers: \(v.missing())")
    return v
  }
}
