import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation
import SwiftUI
import UIDesign
import UIMotion

/// What the details ask of the rest. The app makes one.
@MainActor public struct DetailsServices {
  public let server: any PhotoFactsServer
  /// The text of photos as synced; nil before that is wired.
  public let texts: (any RecognizedTexts)?
  public let troubleshoot: (any TroubleshootSource)?
  public let strings: Strings
  public let toasts: Toasts
  public var user: () -> RemoteId? = { nil }
  public var preferences: () -> UserPreferences = { UserPreferences() }
  public var capabilities: () -> Capabilities = { .unknown }
  public var isOffline: () -> Bool = { false }
  public var isReadOnly: () -> Bool = { false }
  /// The viewer's spaces that have the photo, as synced (owner's B12); none where spaces are not wired.
  public var spaces: (RemoteId) async throws -> [SpaceMention] = { _ in [] }
  /// The advanced setting that shows the troubleshooting page.
  public var troubleshooting: () -> Bool = { false }
  public var feel: (Haptic) -> Void = { _ in }
  public var here: () -> TimeZone = { .current }

  public init(
    server: any PhotoFactsServer, texts: (any RecognizedTexts)?, troubleshoot: (any TroubleshootSource)?, strings: Strings,
    toasts: Toasts
  ) {
    self.server = server
    self.texts = texts
    self.troubleshoot = troubleshoot
    self.strings = strings
    self.toasts = toasts
  }
}

/// What other slices do from the details. Without one, its control is not shown.
@MainActor public struct DetailsHooks {
  /// The tag's page.
  public var openTag: ((PhotoTag) -> Void)?
  /// Tags were put on photos or taken off.
  public var tagged: (() -> Void)?
  public var openAlbum: ((AlbumMention) -> Void)?
  public var openSpace: ((SpaceMention) -> Void)?
  /// Shows a sheet above whatever is on screen; the host knows its window. `dismiss` is called by the sheet when it is done.
  public var present: ((AnyView) -> Void)?
  public var dismiss: (() -> Void)?
  public init() {}
}

/// What stays of a text when Return ends its edit, or nil where the change is not a Return. A field of several lines takes Return
/// for a new line and never submits, so its Done key is known by the line it adds (#1471). `new` may hold a word the keyboard
/// corrected with the same key. Lines that were there, or are pasted among others, stay.
func endedByReturn(_ old: String, _ new: String) -> String? {
  let before = Array(old), after = Array(new)
  func isLine(_ c: Character) -> Bool { c == "\n" }
  guard after.count(where: isLine) == before.count(where: isLine) + 1 else { return nil }
  var start = 0
  while start < before.count, start < after.count, before[start] == after[start] { start += 1 }
  var end = 0
  while end < before.count - start, end < after.count - start, before[before.count - 1 - end] == after[after.count - 1 - end] { end += 1 }
  let typed = after[start..<(after.count - end)]
  guard typed.last == "\n" else { return nil }
  // Return over a selection keeps what was selected, as a Done key does.
  if typed.count == 1 { return old }
  return String(after[..<(after.count - end - 1)] + after[(after.count - end)...])
}

/// Changes of a photo's facts. Each waits for the server: until it answers the control shows the change as asked and busy,
/// after a refusal it is put back and says why, and offline it is disabled and says so. What the server confirmed is
/// shown until the synced facts say it themselves.
@MainActor @Observable public final class PhotoEdits {
  @ObservationIgnored public let services: DetailsServices
  @ObservationIgnored public var hooks = DetailsHooks()
  /// What the server said of a photo when its details were opened.
  private(set) var server: [RemoteId: ServerPhotoDetails] = [:]
  private(set) var confirmed: [RemoteId: Confirmed] = [:]
  /// Changes that are with the server.
  private(set) var busy: Set<Busy> = []
  private(set) var allTags: [PhotoTag]?
  /// Text recognition shown on the photo; off until asked for (`ocr_toggle_button.widget.dart`).
  public var showsText = false
  @ObservationIgnored private var reading: Set<RemoteId> = []
  /// The text in a photo and the albums and spaces it is in, by name.
  struct Shown: Hashable {
    var text: [RecognizedText] = []
    var albums: [AlbumMention] = []
    var spaces: [SpaceMention] = []
  }

  /// Of the last photos whose details were shown: those of the one in front and of the ones beside it are there at once.
  private(set) var shown: [RemoteId: Shown] = [:]
  @ObservationIgnored private var order: [RemoteId] = []

  struct Confirmed: Hashable {
    var description: String?
    /// `.some(nil)` is a cleared rating.
    var rating: Int??
    var tags: [PhotoTag]?
  }

  enum Busy: Hashable { case description(RemoteId), rating(RemoteId), tags(RemoteId), date }

  public init(_ services: DetailsServices) { self.services = services }

  var strings: Strings { services.strings }

  /// The details opened for a photo: reads what only the server knows of it, which their sections draw once it is there.
  public func shown(_ row: ViewerRow) { Task { await readShown(row) } }

  func readShown(_ row: ViewerRow) async {
    guard let id = row.ref.remote else { return }
    order.removeAll { $0 == id }
    order.append(id)
    if order.count > 5 { shown[order.removeFirst()] = nil }
    async let text: Void = readText(id)
    async let albums: Void = readAlbums(id)
    async let spaces: Void = readSpaces(id)
    _ = await (text, albums, spaces)
  }

  private func readText(_ id: RemoteId) async {
    guard let texts = services.texts, let lines = try? await texts.text(in: id), order.contains(id) else { return }
    shown[id, default: Shown()].text = lines
  }

  private func readAlbums(_ id: RemoteId) async {
    guard !services.isOffline(), let read = try? await services.server.albums(with: id), order.contains(id) else { return }
    shown[id, default: Shown()].albums = read.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
  }

  /// From what was synced, so offline too.
  private func readSpaces(_ id: RemoteId) async {
    guard services.capabilities().contains(.sharedSpaces), let read = try? await services.spaces(id), order.contains(id) else { return }
    shown[id, default: Shown()].spaces = read.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
  }

  // MARK: what may be done

  public func facts(_ row: ViewerRow) -> EditFacts {
    let prefs = services.preferences()
    return EditFacts(
      ownsPhoto: row.ref.remote != nil && row.owner != nil && row.owner == services.user(), isOnline: !services.isOffline(),
      isReadOnly: services.isReadOnly(), tagsEnabled: prefs.tags, ratingsEnabled: prefs.ratings,
      hasSpaces: services.capabilities().contains(.sharedSpaces))
  }

  public func access(_ edit: FactEdit, _ row: ViewerRow) -> EditAccess { editAccess(edit, facts(row)) }

  // MARK: what it says

  /// Reads what only the server knows, once per opening; offline what was synced stands.
  public func load(_ row: ViewerRow) {
    guard let id = row.ref.remote, server[id] == nil, !reading.contains(id), !services.isOffline() else { return }
    reading.insert(id)
    let server = services.server
    Task { [weak self] in
      let read = try? await server.details(id)
      guard let self else { return }
      reading.remove(id)
      if let read { self.server[id] = read }
    }
  }

  /// The locked folder closed: what the server said of its photos is not kept past it.
  public func forget(_ ids: Set<RemoteId>) {
    for id in ids {
      server[id] = nil
      confirmed[id] = nil
      shown[id] = nil
      order.removeAll { $0 == id }
    }
  }

  public func description(_ row: ViewerRow, _ facts: PhotoDetails?) -> String {
    guard let id = row.ref.remote else { return facts?.description ?? "" }
    return confirmed[id]?.description ?? facts?.description ?? server[id]?.description ?? ""
  }

  public func rating(_ row: ViewerRow, _ facts: PhotoDetails?) -> Int? {
    guard let id = row.ref.remote else { return nil }
    if let said = confirmed[id]?.rating { return said }
    return facts?.rating ?? server[id]?.rating
  }

  /// Nil while nobody said.
  public func tags(_ row: ViewerRow) -> [PhotoTag]? {
    guard let id = row.ref.remote else { return nil }
    return (confirmed[id]?.tags ?? server[id]?.tags).map { sortedTags($0) }
  }

  func isBusy(_ b: Busy) -> Bool { busy.contains(b) }

  // MARK: changes

  /// A description that is being written.
  private struct Draft {
    let id = UUID()
    var row: ViewerRow
    var text: String
    var was: String
    var putBack: @MainActor (String) -> Void
  }

  /// Not sent yet, and with the server.
  @ObservationIgnored private var draft: Draft?
  @ObservationIgnored private var sent: Draft?
  @ObservationIgnored private(set) var sending: Task<Void, Never>?

  /// What is written of a photo so far. It is sent by `endWriting`; `putBack` is told what stood there before if the server refuses.
  func write(_ row: ViewerRow, _ text: String, was: String, putBack: @escaping @MainActor (String) -> Void) {
    // The field and the viewer both say that the edit is over, in either order.
    let isSent = sent.map { $0.row.ref == row.ref && $0.text == text } == true
    draft = isSent ? nil : Draft(row: row, text: text, was: was, putBack: putBack)
  }

  /// The edit is over, or the details are about to go: they may be gone before their field hears that it lost the focus.
  public func endWriting() {
    guard let d = draft else { return }
    draft = nil
    sent = d
    let before = sending
    sending = Task {
      // A word the keyboard corrected at the very end comes after what was there without it.
      await before?.value
      // What stands there by now: the one before it may have been taken.
      let was = d.row.ref.remote.flatMap { confirmed[$0]?.description } ?? d.was
      let isTaken = await setDescription(d.row, d.text, was: was)
      // Only the last one is put back, and not over what is being written meanwhile.
      if !isTaken, sent?.id == d.id, draft?.row.ref != d.row.ref { d.putBack(was) }
      if sent?.id == d.id { sent = nil }
    }
  }

  /// True when the server took it.
  @discardableResult
  public func setDescription(_ row: ViewerRow, _ text: String, was: String) async -> Bool {
    let wanted = text.trimmingCharacters(in: .whitespacesAndNewlines)
    guard let id = row.ref.remote, wanted != was else { return true }
    let server = services.server
    return await change(.description, row, .description(id), S.exif_bottom_sheet_description_error) {
      try await server.setDescription(id, wanted)
    } done: {
      self.confirmed[id, default: Confirmed()].description = wanted
    }
  }

  @discardableResult
  public func setRating(_ row: ViewerRow, _ stars: Int?) async -> Bool {
    guard let id = row.ref.remote else { return false }
    let server = services.server
    return await change(.rating, row, .rating(id), S.details_rating_error) {
      try await server.setRating(id, stars)
    } done: {
      self.confirmed[id, default: Confirmed()].rating = .some(stars)
    }
  }

  @discardableResult
  public func removeTag(_ row: ViewerRow, _ tag: PhotoTag) async -> Bool {
    guard let id = row.ref.remote, let now = tags(row) else { return false }
    let server = services.server
    return await change(.removeTag, row, .tags(id), S.details_tags_error) {
      _ = try await server.untag([id], tag.id)
    } done: {
      self.confirmed[id, default: Confirmed()].tags = now.filter { $0.id != tag.id }
      self.hooks.tagged?()
      self.services.toasts.say(self.strings(S.removed_tagged_assets, ["count": .number(1)]))
    }
  }

  /// The tags the user has, for the picker; read when it opens.
  func readTags() async {
    guard !services.isOffline(), let read = try? await services.server.tags() else { return }
    allTags = read
  }

  /// Chosen and new ones, on these photos. Those not the viewer's are left out, as Flutter's `ownedAssetsActionProvider` does.
  @discardableResult
  public func tag(_ rows: [ViewerRow], chosen: [PhotoTag], new: [String]) async -> Bool {
    let mine = rows.filter { access(.addTag, $0) != .hidden }
    let ids = mine.compactMap(\.ref.remote)
    guard !ids.isEmpty, !chosen.isEmpty || !new.isEmpty else { return false }
    if services.isOffline() { return refused(AppError.offline, S.details_tags_error) }
    let server = services.server
    for id in ids { busy.insert(.tags(id)) }
    defer { for id in ids { busy.remove(.tags(id)) } }
    do {
      let made = new.isEmpty ? [] : try await server.createTags(new)
      let all = chosen + made
      let count = try await server.tag(ids, with: all.map(\.id))
      for (row, id) in zip(mine, ids) {
        let had = tags(row) ?? []
        confirmed[id, default: Confirmed()].tags = had + all.filter { t in !had.contains { $0.id == t.id } }
      }
      allTags = allTags.map { tags in tags + made.filter { m in !tags.contains { $0.id == m.id } } }
      hooks.tagged?()
      services.feel(.confirm)
      services.toasts.say(strings(S.tagged_assets, ["count": .number(count)]))
      return true
    } catch {
      return refused(error, S.details_tags_error)
    }
  }

  /// Of one photo or a selection; only the viewer's own. `done` is told when the server took it.
  @discardableResult
  public func setTakenAt(_ rows: [ViewerRow], _ at: TakenAt) async -> Bool {
    let ids = rows.filter { access(.dateTime, $0) != .hidden }.compactMap(\.ref.remote)
    guard !ids.isEmpty else { return false }
    if services.isOffline() { return refused(AppError.offline, S.details_date_error) }
    busy.insert(.date)
    defer { busy.remove(.date) }
    do {
      try await services.server.setTakenAt(ids, at)
      services.feel(.confirm)
      services.toasts.say(strings(S.edit_date_and_time_action_prompt, ["count": .number(ids.count)]))
      return true
    } catch {
      return refused(error, S.details_date_error)
    }
  }

  private func change(
    _ edit: FactEdit, _ row: ViewerRow, _ marker: Busy, _ failure: StringKey, _ send: () async throws -> Void,
    done: () -> Void
  ) async -> Bool {
    switch access(edit, row) {
    case .hidden: return false
    case .disabled: return refused(AppError.offline, failure)
    case .allowed: break
    }
    busy.insert(marker)
    defer { busy.remove(marker) }
    do {
      try await send()
      done()
      services.feel(.confirm)
      return true
    } catch {
      return refused(error, failure)
    }
  }

  /// The server says no more than that it refused: its words are the same for everything. Without it, that is said.
  private func refused(_ error: any Error, _ failure: StringKey) -> Bool {
    services.feel(.reject)
    let away = if case AppError.offline = error { true } else { false }
    services.toasts.say(strings(failure) + (away ? " · " + strings(S.offline) : ""))
    return false
  }
}

/// By path, as the picker lists them.
func sortedTags(_ tags: [PhotoTag]) -> [PhotoTag] { tagChoices(tags, query: "").tags }
