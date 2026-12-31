#if canImport(UIKit)
import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import UIMotion
import UITimeline

/// The viewer's actions of this slice, for its registry.
@MainActor public enum ActionItems {
  /// `place` is what the viewer is over.
  public static func make(_ actions: PhotoActions, in place: @escaping @MainActor () -> ActionPlace) -> [ViewerItem] {
    func rows(_ s: ViewerSubject) -> [ViewerRow] { (s.shown ?? s.row).map { [$0] } ?? [] }
    /// A stack is archived, trashed and the like as its photo that is shown.
    func plan(_ action: PhotoAction, _ s: ViewerSubject) -> PlannedAction? { actions.plan(action, rows(s), in: place()) }
    func change(
      _ id: ViewerItemID, _ title: StringKey, _ symbol: String, _ action: PhotoAction, red: Bool = false, flies: Bool = true,
      titled: (@MainActor (ViewerSubject) -> StringKey)? = nil
    ) -> ViewerItem {
      ViewerItem(
        id, title, symbol: symbol, isDestructive: red, shows: { actions.can(.action(action)) && plan(action, $0) != nil }, titled: titled
      ) { s, stage in
        guard let plan = plan(action, s) else { return }
        Task { await actions.perform(plan, .action(action), on: Over(stage, id, flies: flies)) }
      }
    }
    var items = [
      ViewerItem(
        .action(.share), S.share, symbol: "square.and.arrow.up", needsServer: false,
        held: { s, _ in Task { await actions.share(rows(s), asks: true) } }
      ) { s, _ in Task { await actions.share(rows(s), asks: false) } },
      ViewerItem(
        .favorite, S.to_favorite, symbol: "heart", shows: { $0.row?.ref.remote != nil },
        isOn: { s in rows(s).first.map { actions.hearts[$0.ref.row] ?? $0.isFavorite } ?? false }, onTitle: S.unfavorite
      ) { s, stage in
        guard let row = rows(s).first else { return }
        // While one is under way the heart is what it will be, and so is the next tap.
        var now = row
        now.isFavorite = actions.hearts[row.ref.row] ?? row.isFavorite
        guard let plan = actions.plan(.favorite, [now], in: place()), case let .favorite(_, on) = plan.mutation else { return }
        actions.hearts[row.ref.row] = on
        stage.refresh()
        Task {
          let isSo = await actions.perform(plan, .action(.favorite), on: Over(stage, .favorite, flies: false))
          // The row itself says it in a moment, or that it is not so, now.
          if isSo { try? await Task.sleep(for: .seconds(Motion.slow)) }
          if actions.hearts[row.ref.row] == on { actions.hearts[row.ref.row] = nil }
          stage.refresh()
        }
      },
      change(.action(.archive), S.archive, "archivebox", .archive),
      change(.action(.unarchive), S.unarchive, "tray.and.arrow.up", .archive),
      change(.action(.moveToLockFolder), S.move_to_locked_folder, "lock", .lock),
      change(.action(.removeFromLockFolder), S.remove_from_locked_folder, "lock.open", .lock),
      change(
        .action(.delete), S.delete, "trash", .delete, red: true,
        titled: { plan(.delete, $0)?.verb == .trash ? S.trash : S.delete }),
      change(.action(.restoreTrash), S.restore, "arrow.uturn.backward", .restore),
      ViewerItem(.action(.download), S.download, symbol: "arrow.down.circle") { s, _ in Task { await actions.download(rows(s)) } },
      ViewerItem(
        .action(.openInBrowser), S.open_in_browser, symbol: "safari", needsServer: false,
        shows: { rows($0).first.flatMap { actions.webPage($0, in: place()) } != nil }
      ) { s, _ in
        if let row = rows(s).first, let url = actions.webPage(row, in: place()) { actions.hooks.openURL?(url) }
      },
      ViewerItem(
        .action(.setProfilePicture), S.set_as_profile_picture, symbol: "person.crop.circle",
        shows: { !($0.row?.isVideo ?? true) && actions.hooks.setProfilePicture != nil && actions.hooks.picture != nil }
      ) { s, _ in if let row = rows(s).first { actions.screen?.crop(row) } },
      ViewerItem(
        .putOnTop, S.set_stack_primary_asset, symbol: "square.3.layers.3d.top.filled",
        shows: { s in s.context.shows(.unstack) && rows(s).first.flatMap(PlannedAction.putOnTop) != nil }
      ) { s, stage in
        guard let plan = rows(s).first.flatMap(PlannedAction.putOnTop) else { return }
        Task {
          await actions.perform(plan, .action(.stack), on: Over(stage, .putOnTop, flies: false))
          // Also where the list stays as it is, the stack has another photo on top.
          stage.refresh()
        }
      },
      ViewerItem(.action(.unstack), S.unstack, symbol: "square.stack.3d.up.slash") { s, stage in
        // All of it, whichever photo of it is shown.
        guard let row = s.row, let plan = actions.plan(.stack, [row], in: place()), plan.verb == .unstack else { return }
        Task { await actions.perform(plan, .action(.stack), on: Over(stage, .action(.unstack), flies: false)) }
      },
    ]
    if actions.hooks.upload != nil {
      items.append(ViewerItem(.action(.upload), S.upload, symbol: "icloud.and.arrow.up") { s, _ in Task { await actions.upload(rows(s)) } })
    }
    if let add = actions.hooks.addTo {
      items.append(ViewerItem(.addTo, S.add_to, symbol: "rectangle.stack.badge.plus") { s, _ in add(rows(s), .albumsAndSpaces, place()) {} })
    }
    if DeviceDeletionSwitch.isOn {
      items.append(change(
        .action(.deleteLocal), S.control_bottom_app_bar_delete_from_local, "iphone.slash", .removeDeviceCopy, red: true, flies: false))
    }
    return items
  }

  /// The viewer over the list: the copy flies into its button, and the viewer follows the list by itself.
  private final class Over: ActionStage {
    private weak var stage: (any ViewerStage)?
    private let id: ViewerItemID
    private let flies: Bool

    init(_ stage: any ViewerStage, _ id: ViewerItemID, flies: Bool) {
      self.stage = stage
      self.id = id
      self.flies = flies
    }

    func begin(_ plan: PlannedAction, _: SelectionItem) async { if flies, plan.leaves { stage?.send(to: id) } }
    func end(_: PlannedAction, gone _: Set<RowKey>, back _: Set<RowKey>) async {}
    func cover(_: Set<RowKey>) -> CGImage? { nil }
    func celebrate() { stage?.celebrate() }
  }
}
#endif
