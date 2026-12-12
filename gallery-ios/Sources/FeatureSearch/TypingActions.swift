import CoreModel

extension TypingAction {
  /// What typing offers with nothing selected (search spec 6.7.1): the results actions, and the pages to go to. Each is
  /// listed only where App runs it. "Add all" and "New album from these" are the album picker and the new album's name on
  /// the results, run by the same hooks as the selection's (C8). Select all and Go to need no server.
  public static let standard: [TypingAction] = [
    TypingAction(
      "selectAll", title: { .counted("search_select_all", $0.total ?? 0) }, icon: "checkmark.circle", target: .results,
      needsServer: false),
    TypingAction(
      "addAllToAlbum", title: { .counted("search_add_all_to_album", $0.total ?? 0) }, icon: "rectangle.stack", target: .results,
      effect: .subpanel(TypingSubpanel.pickAlbum)),
    TypingAction(
      "newAlbumFromResults", title: { .counted("search_new_album_from", $0.total ?? 0) }, icon: "plus", target: .results,
      effect: .subpanel(TypingSubpanel.createAlbum)),
    TypingAction("slideshowResults", title: { _ in .plain(.key("search_slideshow_of_these")) }, icon: "play.rectangle", target: .results),
    goTo("settings", "gear", .settings), goTo("trash", "trash", .photoList(.trash)), goTo("backup", "icloud", .backup),
    goTo("map", "map", .map), goTo("people", "person.crop.circle", .people()), goTo("places", "mappin.and.ellipse", .places),
    goTo("favorites", "heart", .photoList(.favorites)), goTo("archive", "archivebox", .photoList(.archive)),
  ]

  private static func goTo(_ key: String, _ icon: String, _ route: Route) -> TypingAction {
    TypingAction("go:\(key)", title: { _ in .plain(.key(key)) }, icon: icon, target: .none, needsServer: false, effect: .open(route))
  }
}
