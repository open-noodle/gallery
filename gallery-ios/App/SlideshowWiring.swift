import CoreAPI
import CoreModel
import FeatureActions
import FeatureAlbums
import FeatureSlideshow
import FeatureViewer
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
import UIMotion
import UITimeline

/// Slideshow and cast (37): from the viewer's menu, an album's menu and the selection's More; the viewer's photo on a
/// receiver while it is cast to; the bars' mark. Both objects belong to the account's `Features`.
extension Features {
  func connectSlideshow() {
    let cast = cast, toasts = toasts
    cast.say = { toasts.say($0) }
    main.shell.openCast = { [weak self] in self?.showCast() }
    viewer.items += [
      ViewerItem(.action(.slideshow), S.slideshow, symbol: "play.rectangle", needsServer: false) { [weak self] subject, _ in
        guard let self, let surface = openSurface else { return }
        // The list the viewer pages through, from the photo on screen (Flutter: the viewer's timeline at its asset).
        let index = surface.index
        slideshow(SlideshowList(index), start: index.find(subject.key) ?? 0)
      },
      ViewerItem(
        .action(.cast), S.cast, symbol: CastModel.symbol(isCasting: false), needsServer: false, isOn: { _ in cast.isCasting }
      ) { [weak self] _, _ in self?.showCast() },
    ]
    viewer.shown = { cast.show($0) }
    viewer.playsElsewhere = { cast.isCasting }
    albums.hooks.slideshow = { [weak self] scene in self?.slideshow(SlideshowList(scene.grid.index), start: 0) }
    actions.hooks.more.append(
      SelectionMore(id: "slideshow", title: S.slideshow, symbol: "play.rectangle", needsServer: false) { [weak self] rows, done in
        self?.slideshow(SlideshowList(rows.map(\.ref.row)), start: 0)
        done()
      })
    // The account ends (sign-out, a 401, another account): nothing of it stays on a television or on the screen. Not on a
    // view's disappearing: a page in front of the shell makes it disappear too.
    let state = core.sessions.state, session = session
    Task { [weak self] in
      for await now in state.values() {
        if case let .active(current) = now, current == session { continue }
        self?.end()
        return
      }
    }
  }

  /// Over whatever is on top, the viewer included; the viewer pauses its video under it.
  func slideshow(_ list: SlideshowList, start: Int) {
    guard list.count > 0, let window = main.photos.grid.view?.window ?? Sheets.keyWindow() else { return }
    let cast = cast
    slides.shown = { cast.show($0) }
    let controller = SlideshowController(slides, list: list, start: start)
    slideshowOpen = controller
    // After the menu that asked for it has gone: a page presented while a menu leaves is not shown.
    DispatchQueue.main.asyncAfter(deadline: .now() + Motion.slow) { SlideshowController.present(controller, in: window) }
  }

  func showCast() {
    let sheets = sheets, cast = cast
    sheets.present(AnyView(NavigationStack { CastSheet(cast) { sheets.dismiss() } }))
  }

  /// The account ended.
  func end() {
    slideshowOpen?.close()
    cast.disconnect()
    cast.search(false)
  }
}

/// The scene of a television or a display on a cable (`project.yml`): it shows only what a running slideshow hands it.
final class ExternalSceneDelegate: NSObject, UIWindowSceneDelegate {
  var window: UIWindow?

  func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options: UIScene.ConnectionOptions) {
    guard let scene = scene as? UIWindowScene else { return }
    MainActor.assumeIsolated { ExternalScreen.shared.attach(scene) }
  }

  func sceneDidDisconnect(_ scene: UIScene) {
    MainActor.assumeIsolated { ExternalScreen.shared.detach() }
  }
}
