import CoreAPI
import CoreModel
import FeatureActions
import FeatureAlbums
import FeatureSearch
import FeatureShell
import FeatureSlideshow
import FeatureSpaces
import FeatureViewer
import GalleryStrings
import SwiftUI
import UIMotion
import UITimeline

extension Features {
  /// Acting from the search field: the selection's actions are its bar's, run as its bar runs them;
  /// the results actions and Go to are App's; adding to a named album or space and creating an album by a name are the three
  /// new hooks (C8), through the same ports the pickers use. A selection's bar has a search button, and stands above the
  /// field while searching.
  func connectSearchActions() {
    let typing = searchSession.typing, nav = main.nav, strings = main.strings, toasts = toasts
    typing.actions = TypingAction.standard
    typing.selectionActions = { [weak self] in TypingAction.selection(self?.searchSelection()?.typingEntries ?? []) }
    typing.adds = { [weak self] in self?.searchSelection()?.facts.offer.picker ?? .none }
    typing.runSelection = { [weak self] id in
      self?.searchSelection()?.perform(typed: id)
      self?.searchSession.isTyping = false
    }
    // Select all keeps typing: the panel then offers what to do with them.
    typing.runs["selectAll"] = { [weak self] in self?.searchSession.grid?.view?.selectAll() }
    typing.runs["slideshowResults"] = { [weak self] in
      guard let self, let grid = searchSession.grid else { return }
      searchSession.isTyping = false
      slideshow(SlideshowList(grid.index), start: 0)
    }
    // Going to a page ends the search, there and then (6.7.1).
    typing.open = { [weak self] route in
      guard let self else { return }
      searchSession.isTyping = false
      nav.endSearch()
      switch route {
      case .settings: main.openSettings([])
      case .backup: showBackup()
      default: nav.open(route)
      }
    }
    var acts = SearchActs()
    acts.photos = { [weak self] target in
      guard let self else { return [] }
      switch target {
      case .selection:
        guard let model = searchSelection(), let chosen = model.grid.view?.chosen, !chosen.isEmpty else { return [] }
        // Search results this device has no row of are read from the answer that named them, never skipped.
        return await model.facts.all(chosen).map(\.ref)
      case .results:
        return await searchSession.allResults().compactMap { AssetRef(row: RowKey(server: $0), remote: $0) }
      }
    }
    let albums = albums, spaces = spaces
    acts.addToAlbum = { photos, id in
      let done = await albums.add(photos, toAlbum: id)
      return SearchActOutcome(done.text, isDone: done.isDone)
    }
    acts.addToSpace = { photos, id in
      let done = await spaces.add(photos, toSpace: id)
      return SearchActOutcome(done.text, isDone: done.isDone)
    }
    acts.createAlbum = { photos, name in
      let done = await albums.create(name, with: photos)
      return SearchActOutcome(done.text, isDone: done.isDone)
    }
    acts.ask = { [weak self] n in
      await self?.screen.confirm(strings(S.search_add_all_ask, ["count": .number(n)]), button: strings(S.add)) ?? false
    }
    acts.say = { text in
      Haptics.shared.play(.confirm)
      toasts.say(text)
    }
    acts.done = { [weak self] in self?.searchSession.grid?.view?.clearSelection() }
    acts.missing = { n in strings(S.action_photos_gone, ["count": .number(n)]) }
    typing.acts = acts
    // While searching, the selection's bar stands where the quick filter bar was; the field stays.
    searchSession.selectionBar = { [weak self] grid in
      guard let self, let model = searchSelection(for: grid) else { return AnyView(EmptyView()) }
      return AnyView(SelectionBar(model, inline: true))
    }
    searchSession.ended = { [weak self] in self?.selection.place = ActionPlace(.photos) }
    searchSession.picture = { [connection = core.connection, session] id in
      await Self.picture(connection, session, ["assets", id.description, "thumbnail"], side: 96)
    }
  }

  /// Search from elsewhere: a photo's Similar photos and a tag chip search the Library with it. Read-only
  /// mode has no search, and the shell says so.
  func connectSearchEntries() {
    let nav = main.nav
    viewer.items.append(
      ViewerItem(.action(.similarPhotos), S.view_similar_photos, symbol: "photo.stack") { [weak self] subject, stage in
        guard let id = (subject.shown ?? subject.row)?.ref.remote else { return }
        stage.close()
        self?.main.nav.searchLibrary(.similar(to: id))
      })
    edits.hooks.openTag = { [weak self] tag in
      self?.closeViewer()
      nav.searchLibrary(.tag(tag))
    }
    // There is no tag page: an album's tag leads to the albums that have it, as a photo's leads to the photos.
    albums.hooks.openTag = { [albums] tag in
      albums.list.show(tag.id)
      nav.openAlbums()
    }
    albums.hooks.pickTags = { [edits] in edits.pickTags($0, take: $1) }
    map.hooks.searchEverywhere = { typed in nav.searchLibrary(.words(typed)) }
  }

  /// Search with the selection: the typing panel opens on the page selected in, its actions first; closing it keeps the
  /// selection.
  func searchWithSelection() {
    main.nav.startSearch()
    searchSession.isTyping = true
  }

  /// The selection's model for the grid searched, with the surface its actions are offered for: `.search` on the Library.
  func searchSelection(for grid: TimelineModel? = nil) -> SelectionModel? {
    guard let grid = grid ?? searchSession.grid, let scope = main.nav.search?.scope else { return nil }
    let place = searchPlace(scope)
    if grid === main.photos.grid {
      if selection.place != place { selection.place = place }
      return selection
    }
    return bars.model(grid, actions, flights, place: place)
  }

  /// Where a search's selection was made, for what its actions offer: the Library's is search's own surface.
  private func searchPlace(_ scope: SearchScope) -> ActionPlace {
    switch scope {
    case .photos: ActionPlace(.search)
    case let .album(id): ActionPlace(albums.list.all.first { $0.id == id }?.role == .owner ? .ownAlbum : .otherAlbum)
    case let .space(id): ActionPlace(.space, role: spaces.list.all.first { $0.id == id }?.role)
    case .spaceAlbum: ActionPlace(.spaceAlbum)
    case .person, .spacePerson: ActionPlace(.person)
    case .place: ActionPlace(.place)
    case .favorites: ActionPlace(.favorites)
    case .archive: ActionPlace(.archive)
    case .videos: ActionPlace(.videos)
    case .recentlyAdded: ActionPlace(.recentlyAdded)
    case .recentlyTaken: ActionPlace(.recentlyTaken)
    }
  }
}
