import CoreAPI
import CoreModel
import FeatureActions
import FeatureAlbums
import FeaturePeople
import FeatureSearch
import FeatureShell
import FeatureSpaces
import FeatureViewer
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// Acting from the search field in the bench's shell (search spec 21i), wired as `App/SearchActionsWiring.swift` wires the app:
/// the selection's actions and bar over the bundled library, the results actions, Go to, adding to a named album or space and
/// creating an album through the bench's own albums and spaces, the viewer with Similar photos, a photo's tag chips and a
/// person's page with Search.
@MainActor final class BenchSearchActing {
  let viewing: Viewing
  let acting: Acting
  let peopling: Peopling
  /// Places and their page, with `-placesList YES` (search spec 21j): the Places tab is the app's list of places.
  let placing: Placing?
  private let shell: ShellModel
  private let search: SearchSessionModel
  private let library: Timeline
  private var others: [(grid: () -> TimelineModel?, model: SelectionModel)] = []

  init(_ t: Timeline, shell: ShellModel, search: SearchSessionModel, albums: AlbumsFeature, spaces: SpacesFeature, say: ShellContext) {
    library = t
    self.shell = shell
    self.search = search
    let o = Options()
    viewing = Viewing(t, o)
    acting = Acting(viewing, o)
    peopling = Peopling(viewing, acting, o)
    placing = UserDefaults.standard.bool(forKey: "placesList") ? Placing(viewing, acting, peopling.edits, o) : nil
    say.toasts = acting.toasts
    t.model.onOpen = { [weak viewing] key, rect in viewing?.show(key, rect) }
    wire(albums, spaces)
  }

  private func wire(_ albums: AlbumsFeature, _ spaces: SpacesFeature) {
    let typing = search.typing, shell = shell, search = search
    typing.actions = TypingAction.standard
    typing.selectionActions = { [weak self] in TypingAction.selection(self?.selection()?.typingEntries ?? []) }
    typing.adds = { [weak self] in self?.selection()?.facts.offer.picker ?? .none }
    typing.runSelection = { [weak self] id in
      self?.selection()?.perform(typed: id)
      search.isTyping = false
    }
    typing.runs["selectAll"] = { search.grid?.view?.selectAll() }
    typing.open = { route in
      search.isTyping = false
      shell.endSearch()
      shell.open(route)
    }
    var acts = SearchActs()
    acts.photos = { [weak self] target in
      guard let self else { return [] }
      switch target {
      case .selection:
        guard let model = selection(), let chosen = model.grid.view?.chosen, !chosen.isEmpty else { return [] }
        return await model.facts.all(chosen).map(\.ref)
      case .results:
        return await search.allResults().compactMap { AssetRef(row: RowKey(server: $0), remote: $0) }
      }
    }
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
    let strings = library.model.strings
    acts.ask = { [weak self] n in
      await self?.acting.screen.confirm(strings(S.search_add_all_ask, ["count": .number(n)]), button: strings(S.add)) ?? false
    }
    acts.say = { [toasts = acting.toasts] text in
      Haptics.shared.play(.confirm)
      toasts.say(text)
    }
    acts.done = { search.grid?.view?.clearSelection() }
    acts.missing = { n in strings(S.action_photos_gone, ["count": .number(n)]) }
    typing.acts = acts
    search.selectionBar = { [weak self] grid in
      guard let model = self?.selection(for: grid) else { return AnyView(EmptyView()) }
      return AnyView(SelectionBar(model, inline: true))
    }
    let thumbs = library.model.thumbs
    search.picture = { id in thumbs.best(RowKey(low: Int64(bitPattern: id.low))) }
    // Search from elsewhere (6.11), as the app wires it.
    viewing.services.items.append(
      ViewerItem(.action(.similarPhotos), S.view_similar_photos, symbol: "photo.stack") { subject, stage in
        guard let id = (subject.shown ?? subject.row)?.ref.remote else { return }
        stage.close()
        shell.searchLibrary(.similar(to: id))
      })
    peopling.edits.hooks.openTag = { [weak viewing] tag in
      viewing?.open?.close()
      shell.searchLibrary(.tag(tag))
    }
    peopling.book.hooks.search = { person in shell.searchLibrary(.person(person)) }
  }

  /// The selection bar's search button: search opens with the selection, its actions first (6.10).
  func searchWithSelection() {
    shell.startSearch()
    search.isTyping = true
  }

  /// The selection's model of the grid searched: the Library's is search's own surface.
  func selection(for grid: TimelineModel? = nil) -> SelectionModel? {
    guard let grid = grid ?? search.grid else { return nil }
    if grid === library.model {
      if acting.selection.place.surface != .search { acting.selection.place = ActionPlace(.search) }
      return acting.selection
    }
    others.removeAll { $0.grid() == nil }
    if let found = others.first(where: { $0.grid() === grid }) { return found.model }
    let made = SelectionModel(grid, acting.actions, acting.flights, place: ActionPlace(.otherAlbum))
    others.append(({ [weak grid] in grid }, made))
    return made
  }

  func ended() { acting.selection.place = ActionPlace(.photos) }
}
