import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIDesign
import UIMotion

/// What actions ask of the rest. The app makes one.
@MainActor public struct ActionPorts {
  public let library: any SelectionLibrary
  public let mutations: any AssetMutations
  public let share: any ShareFiles
  public let downloads: any Downloads
  /// The signed-in user; nil while nobody is.
  public var user: () -> RemoteId? = { nil }
  public var capabilities: () -> Capabilities = { .unknown }
  /// Tags are on for this user (23).
  public var tagsEnabled: () -> Bool = { false }
  public var troubleshooting: () -> Bool = { false }
  /// Without the server what needs it is disabled (4.12).
  public var isOffline: () -> Bool = { false }
  public var isReadOnly: () -> Bool = { false }
  public var quality: () -> ShareQuality = { .original }
  /// The server's web page, without `/api`. Nil while there is none.
  public var webAddress: () -> String? = { nil }

  public init(
    library: any SelectionLibrary, mutations: any AssetMutations, share: any ShareFiles, downloads: any Downloads
  ) {
    self.library = library
    self.mutations = mutations
    self.share = share
    self.downloads = downloads
  }
}

/// What other slices do with photos. Without one, its action is not shown.
@MainActor public struct ActionHooks {
  /// The picker of albums and spaces (17, 18). `done` clears the selection.
  public var addTo: (([ViewerRow], AddToPicker, ActionPlace, _ done: @escaping @MainActor () -> Void) -> Void)?
  /// Uploads now, whatever the backup's rules (8).
  public var upload: (([AssetRef]) async throws -> Void)?
  /// The signed-in user's picture.
  public var setProfilePicture: ((Data) async throws -> Void)?
  /// A whole picture of a photo, to be cropped.
  public var picture: ((ViewerRow) async -> CGImage?)?
  public var openDownloads: (() -> Void)?
  public var openURL: ((URL) -> Void)?
  /// Link (26), tags, date and troubleshooting (23), place (24), album (17) and space (18).
  public var others: [PhotoAction: ([ViewerRow], ActionPlace, _ done: @escaping @MainActor () -> Void) -> Void] = [:]
  /// What other slices add at the end of a selection's More, such as the editor's rotations (34).
  public var more: [SelectionMore] = []

  public init() {}
}

/// Something a slice adds to a selection's More. It gets the selected photos as they are now and does its own telling.
public struct SelectionMore: Identifiable {
  public let id: String
  public let title: StringKey
  public let symbol: String
  /// Disabled with "Offline" without a server (4.12).
  public var needsServer = true
  public var shows: @MainActor () -> Bool = { true }
  public let perform: @MainActor ([ViewerRow], _ done: @escaping @MainActor () -> Void) -> Void

  public init(
    id: String, title: StringKey, symbol: String, needsServer: Bool = true, shows: @escaping @MainActor () -> Bool = { true },
    perform: @escaping @MainActor ([ViewerRow], _ done: @escaping @MainActor () -> Void) -> Void
  ) {
    self.id = id
    self.title = title
    self.symbol = symbol
    self.needsServer = needsServer
    self.shows = shows
    self.perform = perform
  }
}

/// Where photos are that something is done to, and how they go.
@MainActor public protocol ActionStage: AnyObject {
  /// It was asked for and is begun: photos that leave go out of sight and fly. Returns when they have landed.
  func begin(_ plan: PlannedAction, _ item: SelectionItem) async
  /// `back` did not change and are shown again; `gone` as soon as they have left the list, or stay after all.
  func end(_ plan: PlannedAction, gone: Set<RowKey>, back: Set<RowKey>) async
  /// Of the first of them.
  func cover(_ rows: Set<RowKey>) -> CGImage?
  /// The server took it as a favorite.
  func celebrate()
}

/// Asks and shows, above whatever is on screen.
@MainActor public protocol ActionScreen: AnyObject {
  func ask(_ question: ActionQuestion, _ texts: [String]) async -> Bool
  func choose(_ qualities: [ShareQuality]) async -> ShareQuality?
  /// Shown until it is cancelled or `done`. `progress` is told from 0 to 1.
  func share(_ prepare: @escaping @Sendable (@escaping @Sendable (Double) -> Void) async throws -> [SharedFile]) async -> ShareOutcome
  func crop(_ row: ViewerRow)
}

public enum ShareOutcome: Sendable { case shared([SharedFile]), cancelled, failed }

/// Does what is asked for with photos, whoever asks: a selection or the viewer. Nothing claims success before the server.
@MainActor @Observable public final class PhotoActions {
  @ObservationIgnored public let ports: ActionPorts
  @ObservationIgnored public var hooks: ActionHooks
  @ObservationIgnored public let toasts: Toasts
  @ObservationIgnored public let strings: Strings
  @ObservationIgnored public weak var screen: (any ActionScreen)?
  @ObservationIgnored public var feel: (Haptic) -> Void = { _ in }
  /// Hearts that were tapped and are not answered yet.
  public internal(set) var hearts: [RowKey: Bool] = [:]
  /// Rows that go or went by what was done here: nobody is told that they vanished.
  @ObservationIgnored private var own: Set<RowKey> = []

  public init(_ ports: ActionPorts, hooks: ActionHooks = ActionHooks(), toasts: Toasts, strings: Strings) {
    self.ports = ports
    self.hooks = hooks
    self.toasts = toasts
    self.strings = strings
  }

  // MARK: What there is

  public func policy(_ place: ActionPlace) -> ActionPolicy {
    ActionPolicy(
      Policy(place.role, readOnly: ports.isReadOnly()), tagsEnabled: ports.tagsEnabled(),
      trashEnabled: ports.capabilities().contains(.trash), troubleshooting: ports.troubleshooting(),
      removableSpaces: place.removableSpaces
    )
  }

  /// Whether somebody does it.
  public func can(_ item: SelectionItem) -> Bool {
    switch item {
    case .addTo: hooks.addTo != nil
    case let .action(action):
      switch action {
      case .share, .download, .delete, .favorite, .archive, .stack, .restore: true
      // A server without the folder has no PIN to open it with (30).
      case .lock: ports.capabilities().contains(.lockedFolder)
      case .removeDeviceCopy: DeviceDeletionSwitch.isOn
      case .upload: hooks.upload != nil
      case .troubleshoot, .shareLink, .removeFromSpaces, .tag, .editDateTime, .editLocation, .removeFromAlbum, .setAlbumCover,
           .removeFromSpace: hooks.others[action] != nil
      }
    }
  }

  public func isDisabled(_ item: SelectionItem) -> Bool { item.needsServer && ports.isOffline() }

  public func photos(_ rows: [ViewerRow], in place: ActionPlace) -> [ActionPhoto] {
    let user = ports.user()
    return rows.map { ActionPhoto($0, viewer: user, isDeviceRow: place.surface == .deviceAlbum && $0.ref.device != nil) }
  }

  public func plan(_ action: PhotoAction, _ rows: [ViewerRow], in place: ActionPlace) -> PlannedAction? {
    PlannedAction(action, photos(rows, in: place), in: place, trashEnabled: policy(place).trashEnabled)
  }

  /// Selected photos that went are told, except those that went by what was done here.
  public func vanished(_ rows: Set<RowKey>) {
    let others = rows.subtracting(own)
    if others.isEmpty { return }
    toasts.say(strings(S.action_photos_gone, ["count": .number(others.count)]))
  }

  // MARK: Changes

  /// True when all of it worked.
  @discardableResult
  public func perform(_ plan: PlannedAction, _ item: SelectionItem, on stage: (any ActionStage)?) async -> Bool {
    if let question = plan.question {
      let texts = question.text.map { strings($0, ["count": .number(max(plan.copiesStay, 1))]) }
      guard await screen?.ask(question, texts) == true else { return false }
    }
    own.formUnion(plan.rows)
    let isHeart = plan.verb == .favorite || plan.verb == .unfavorite
    if isHeart { feel(.toggle) }
    let task = ports.mutations.start(plan.mutation)
    await stage?.begin(plan, item)
    let result = await task.value
    let failed = Set(result.failed.keys.compactMap { plan.keys[$0] })
    let back = result.declined ? plan.rows : plan.mutation.assets.isEmpty ? [] : failed
    let cover = stage?.cover(plan.rows.subtracting(back))
    // Told before they leave the list, which may take a moment.
    tell(plan, result, cover: cover, isHeart: isHeart, stage)
    await stage?.end(plan, gone: plan.rows.subtracting(back), back: back)
    own.subtract(plan.rows)
    return result.isSuccess
  }

  private func tell(
    _ plan: PlannedAction, _ result: MutationResult, cover: CGImage?, isHeart: Bool, _ stage: (any ActionStage)?
  ) {
    if result.declined { return }
    let done = ActionText.done(plan, result, strings), failed = ActionText.failed(result, strings)
    if failed != nil {
      feel(.reject)
    } else if isHeart {
      if plan.verb == .favorite { stage?.celebrate() }
    } else {
      feel(.confirm)
    }
    // The heart on the photos says it.
    let texts = [isHeart && failed != nil ? nil : isHeart ? nil : done, failed].compactMap { $0 }
    guard !texts.isEmpty else { return }
    toasts.say(texts.joined(separator: ". "), cover: failed == nil ? cover : nil, undo: undo(result, plan))
  }

  private func undo(_ result: MutationResult, _ plan: PlannedAction) -> (@MainActor () -> Void)? {
    guard let mutation = result.undo else { return nil }
    return { [weak self] in
      guard let self else { return }
      feel(.tick)
      own.formUnion(plan.rows)
      Task {
        let back = await self.ports.mutations.start(mutation).value
        self.own.subtract(plan.rows)
        if let text = ActionText.failed(back, self.strings) {
          self.feel(.reject)
          self.toasts.say(text)
        }
      }
    }
  }

  // MARK: Files

  /// `asks` for the quality first, as a long press does.
  public func share(_ rows: [ViewerRow], asks: Bool) async {
    guard let screen, !rows.isEmpty else { return }
    var quality = ports.quality()
    if asks {
      // There are no small copies of videos.
      let choices: [ShareQuality] = rows.allSatisfy(\.isVideo) ? [.original] : ShareQuality.allCases
      guard let chosen = await screen.choose(choices) else { return }
      quality = chosen
    }
    let share = ports.share, chosen = quality
    switch await screen.share({ try await share.prepare(rows, chosen, progress: $0) }) {
    case let .shared(files): share.discard(files)
    case .cancelled: break
    case .failed:
      feel(.reject)
      toasts.say(strings(S.action_share_failed))
    }
  }

  @discardableResult
  public func download(_ rows: [ViewerRow]) async -> Bool {
    let count = await ports.downloads.add(rows)
    toasts.say(strings(count > 0 ? S.downloading_media : S.download_nothing))
    if count > 0 { feel(.tick) }
    return count > 0
  }

  @discardableResult
  public func upload(_ rows: [ViewerRow]) async -> Bool {
    let refs = rows.map(\.ref).filter { $0.remote == nil }
    guard let upload = hooks.upload, !refs.isEmpty else { return false }
    do {
      try await upload(refs)
      return true
    } catch {
      feel(.reject)
      toasts.say(strings(S.scaffold_body_error_occurred))
      return false
    }
  }

  // MARK: One photo

  public func webPage(_ row: ViewerRow, in place: ActionPlace) -> URL? {
    guard let id = row.ref.remote, let address = ports.webAddress() else { return nil }
    let base = address.hasSuffix("/") ? String(address.dropLast()) : address
    return URL(string: base + webPath(of: id, on: place.surface))
  }

  /// JPEG. True when the server has it.
  public func setProfilePicture(_ data: Data) async -> Bool {
    guard let set = hooks.setProfilePicture else { return false }
    do {
      try await set(data)
      feel(.confirm)
      toasts.say(strings(S.profile_picture_set))
      return true
    } catch {
      feel(.reject)
      toasts.say(strings(S.errors_unable_to_set_profile_picture))
      return false
    }
  }
}
