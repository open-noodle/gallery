import CoreAPI
import CoreModel
import CoreREST
import FeatureActions
import FeatureCreate
import FeatureMemories
import Foundation
import GalleryImages
import GalleryPhotos
import GalleryStrings
import Observation
import ShareHandOver
import SwiftUI
import UITimeline

/// Create: from the Library, and "Create collage" in the selection's More. A collage is saved the way a file shared into the
/// app is: kept on the device first, then uploaded, also after the app ended or the line dropped.
extension Features {
  func connectCreate() {
    actions.hooks.more.append(
      SelectionMore(id: "create-collage", title: S.create_collage, symbol: "square.grid.2x2") { [weak self] rows, done in
        self?.collage(of: rows, done)
      })
    let films = films
    actions.hooks.more.append(
      SelectionMore(id: "create-film", title: S.create_film, symbol: "movieclapper", shows: { films.isSupported }) { [weak self] rows, done in
        self?.film(of: rows, done)
      })
    let link = core.connection.link
    // Whether the server makes any decides what a selection offers, long before Create is opened. The app may have started without a line.
    Task { [weak films] in
      for await now in link.values() where now?.isAvailable == true {
        await films?.load()
        if films?.isSupported != false { return }
      }
    }
  }

  func showCreate() {
    let sheets = sheets
    var ports = createPorts()
    ports.openPhotos = { [weak self] in
      sheets.dismiss()
      self?.main.nav.select(.photos)
    }
    ports.creations = creations
    sheets.present(AnyView(CreateFlow(ports) { sheets.dismiss() }))
  }

  // MARK: Creations

  /// One for the row and for its page: what is answered in one has gone from the other.
  func makeCreations() -> CreationsModel {
    let core = core, session = session, sheets = sheets, toasts = toasts, faces = people.faces
    let caller = ApiCaller(core.connection.transport(session)), calls = CreationCalls(caller), loader = core.library.loader
    var ports = CreationPorts(
      server: calls,
      picture: { photo, size in
        guard let request = Self.request(CreatePhoto(id: photo.id, width: 0, height: 0, thumbHash: photo.thumbHash), size) else { throw AppError.gone }
        return try await loader.load(request).image
      },
      save: { data, name in try await Self.save(data, name, core, session) },
      stack: { original, copy in
        try await calls.stack(original, copy)
        core.sync.request()
      },
      saved: SavedCreations(AppBase.savedCreations), strings: main.strings
    )
    // A rule is about the user's own people: a space's are its members', and the server refuses them.
    ports.people = { try await PeopleCalls(caller).everybody(.all).filter { $0.ref.space == nil && !$0.isOthers } }
    ports.face = { person, side in AnyView(FaceView(faces, person: person, side: side)) }
    ports.open = { [weak main] id in
      sheets.dismiss()
      Task { await main?.openPhoto(id) }
    }
    ports.say = { toasts.say($0) }
    ports.hasMemories = { core.memories.isOn.value }
    ports.create = { [weak self] in self?.createPorts() }
    return CreationsModel(ports)
  }

  /// Until it is cancelled. A user who wants no memories gets no suggestions either.
  func runCreations() async {
    memories.openExtra = { [weak self] id in
      guard let self else { return }
      let sheets = sheets
      sheets.present(AnyView(CreationsFlow(creations, start: id) { sheets.dismiss() }))
    }
    followCreations()
    // Not a task group: Xcode 27.3 does not compile one with these closures in Release.
    async let switched: Void = followMemories()
    async let handedOver: Void = followReadOnly()
    _ = await (switched, handedOver)
  }

  private func followMemories() async {
    for await _ in core.memories.isOn.values() { await loadCreations() }
  }

  private func followReadOnly() async {
    var wasReadOnly = core.appSettings.value.readOnly
    for await now in core.appSettings.state.values() where now.readOnly != wasReadOnly {
      wasReadOnly = now.readOnly
      await loadCreations()
    }
  }

  /// Not in the hands of somebody else, who can answer nothing.
  private var showsCreations: Bool { core.memories.isOn.value && !core.appSettings.value.readOnly }

  func refreshMemories() {
    memories.refresh()
    Task { await loadCreations() }
  }

  private func loadCreations() async {
    guard showsCreations else { return memories.show([]) }
    await creations.load()
    await creations.drawAll()
    showCreations()
  }

  private func followCreations() {
    withObservationTracking {
      showCreations()
    } onChange: { [weak self] in
      Task { @MainActor in self?.followCreations() }
    }
  }

  private func showCreations() {
    let all = creations.suggestions
    memories.show(showsCreations ? all.map {
      MemoryExtra(id: $0.id, title: $0.title, label: "\($0.title), \($0.reason)", image: $0.image)
    } : [])
  }

  /// The selection stays when nothing comes of it.
  private func collage(of rows: [ViewerRow], _ done: @escaping @MainActor () -> Void) {
    let photos = rows.compactMap { CreatePhoto($0) }
    guard photos.count >= Collage.minPhotos else {
      toasts.say(main.strings(S.collage_too_few))
      return
    }
    let sheets = sheets, ports = createPorts()
    sheets.present(AnyView(NavigationStack { CollageScreen(ports, CollageStart(photos)) { sheets.dismiss() } }))
    done()
  }

  private func film(of rows: [ViewerRow], _ done: @escaping @MainActor () -> Void) {
    let takesVideos = films.takesVideos, photos = rows.compactMap { CreatePhoto($0, orVideo: takesVideos) }
    guard photos.count >= Film.minPhotos else {
      toasts.say(main.strings(takesVideos ? S.film_items_too_few : S.film_too_few))
      return
    }
    let sheets = sheets, ports = createPorts()
    sheets.present(AnyView(NavigationStack { FilmScreen(ports, FilmStart(photos)) { sheets.dismiss() } }))
    done()
  }

  private func createPorts() -> CreatePorts {
    let core = core, session = session, strings = main.strings, words = MemoryWords(strings), loader = core.library.loader
    var ports = CreatePorts(
      describe: DescribeCalls(ApiCaller(core.connection.transport(session))), memories: core.memories,
      picture: { photo, size in
        guard let request = Self.request(photo, size) else { throw AppError.gone }
        return try await loader.load(request).image
      },
      save: { data, name in try await Self.save(data, name, core, session) }, strings: strings, title: { words.title($0) }
    )
    let sheets = sheets, videos = viewer.videos
    ports.video = { photo in
      guard let ref = AssetRef(row: RowKey(server: photo.id), remote: photo.id) else { return nil }
      var row = ViewerRow(ref: ref, createdAt: 0)
      row.isVideo = true
      return await videos.video(row).map { CreateVideo($0.asset, keeping: $0) }
    }
    ports.films = films
    ports.filmed = { [weak self] id in Task { await self?.creations.filmed(id) } }
    ports.openPhoto = { [weak main] id in
      sheets.dismiss()
      Task { await main?.openPhoto(id) }
    }
    return ports
  }

  nonisolated private static func request(_ photo: CreatePhoto, _ size: CreatePictureSize) -> ImageRequest? {
    guard let ref = AssetRef(row: RowKey(server: photo.id), remote: photo.id) else { return nil }
    let facts = PhotoFacts(ref: ref, thumbHash: photo.thumbHash)
    return switch size {
    case .small: ImageRequest(facts, .card, side: 240)
    case .page: ImageRequest(facts, .preview, side: 1080)
    case let .saved(side): ImageRequest(facts, .original, side: side)
    }
  }

  /// Once this returns, the file is on the server, or safe on this device until it is. Throws when it is neither.
  nonisolated private static func save(_ data: Data, _ name: String, _ core: AppCore, _ session: Session) async throws -> CollageOutcome {
    guard case .active(session) = core.sessions.state.value else { throw AppError.unauthorized }
    let parts = core.sharingParts
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = folder.appendingPathComponent(name)
    try data.write(to: file, options: .completeFileProtectionUnlessOpen)
    let draft = try parts.inbox.draft(session.account) { freeSpace() }
    // The page says how it went, so the page for shared files does not.
    parts.watched.insert(draft.id)
    do {
      _ = try draft.add(
        file, name: name, kind: .image,
        fields: ShareForm.fields(deviceId: parts.grants.grant()?.deviceId ?? "", date: Date(), isPairedVideo: false)
      )
      try draft.commit(isSent: false)
    } catch {
      draft.discard()
      parts.watched.remove(draft.id)
      throw error
    }
    let outcome = await sent(draft.id, core)
    // What fails later has no page of its own any more.
    if outcome == .waiting { parts.watched.remove(draft.id) }
    guard let outcome else { throw AppError.offline }
    if outcome == .uploaded { core.sync.request() }
    return outcome
  }

  /// Nil when the server refused it.
  nonisolated private static func sent(_ share: String, _ core: AppCore) async -> CollageOutcome? {
    let shared = core.shared
    // A pass under way takes it up when it ends, and returns at once here.
    await shared.run()
    var idle = 0
    while !Task.isCancelled {
      switch shared.uploads.value.first(where: { $0.share == share })?.state {
      case .uploaded: return .uploaded
      case .failed: return nil
      case .sending, .withTheSystem: idle = 0
      case .waiting, nil:
        idle += 1
        if shared.reason.value != nil || idle > 10 { return .waiting }
      }
      try? await Task.sleep(for: .milliseconds(200))
    }
    return .waiting
  }
}

private extension CreatePhoto {
  /// Nil for videos, unless they are wanted too, for what is not on the server and for what must not be seen outside its folder.
  init?(_ row: ViewerRow, orVideo: Bool = false) {
    guard !row.isVideo || orVideo, !row.isTrashed, row.visibility != .locked, let id = row.ref.remote else { return nil }
    self.init(
      id: id, width: row.width, height: row.height, thumbHash: row.thumbHash.map { [UInt8]($0) },
      seconds: row.isVideo ? Double(row.durationMs ?? 0) / 1_000 : nil)
  }
}
