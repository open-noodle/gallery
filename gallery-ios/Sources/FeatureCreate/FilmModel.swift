import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import UIMusic

/// What a film starts from.
public struct FilmStart: Hashable, Sendable, Identifiable {
  public let id = UUID()
  public let photos: [CreatePhoto]
  public let title: String
  /// The creation it was opened from.
  public let suggestion: RemoteId?

  public init(_ photos: [CreatePhoto], title: String = "", suggestion: RemoteId? = nil) {
    (self.photos, self.title, self.suggestion) = (Array(photos.prefix(Film.maxPhotos)), title, suggestion)
  }
}

/// One film on screen: its photos and how it looks, the preview, and sending it to the server.
@MainActor @Observable
public final class FilmModel {
  public enum Sending: Hashable, Sendable { case none, busy, failed, sent }

  static let longestTitle = 80
  /// Where the preview stands before it is played: with the title, which is not there at the very start.
  static let poster = 1.2

  let photos: [CreatePhoto]
  /// In the order of `photos`.
  private(set) var chosen: [RemoteId]
  private(set) var shape: Film.Shape
  private(set) var pace = Film.Pace.easy
  private(set) var title: String
  private(set) var sending = Sending.none
  /// The films made on this page.
  private(set) var made: [RemoteId] = []
  /// In `shape`, for the preview.
  private(set) var frames: [RemoteId: CGImage] = [:]
  private(set) var titlePicture: CGImage?
  /// For the strip.
  private(set) var small: [RemoteId: CGImage] = [:]
  private(set) var time = 0.0
  private(set) var isPlaying = false
  let music: RecapMusic
  /// What was chosen for the videos.
  private(set) var choices: [RemoteId: Film.ClipChoice] = [:]
  /// Whether the videos are heard.
  private(set) var isHeard = true
  /// Another moment to show while the preview stands still: the one that is being chosen.
  private(set) var glimpse: Double?
  let playing: FilmClips
  @ObservationIgnored let ports: CreatePorts
  @ObservationIgnored let shelf: FilmShelf
  @ObservationIgnored private let suggestion: RemoteId?
  @ObservationIgnored private let draftKey: FilmShelf.DraftKey
  @ObservationIgnored private var last: Date?

  /// Nil with fewer photos than a film has, and without a server that makes films.
  init?(_ ports: CreatePorts, _ start: FilmStart, music: RecapMusic, player: (@MainActor (CreatePhoto) async -> (any FilmPlayer)?)? = nil) {
    guard let shelf = ports.films, start.photos.count >= Film.minPhotos else { return nil }
    self.ports = ports
    self.shelf = shelf
    self.music = music
    let video = ports.video
    playing = FilmClips(player ?? { photo in await video(photo).map { SystemFilmPlayer($0) } })
    photos = start.photos
    suggestion = start.suggestion
    chosen = start.photos.map(\.id)
    shape = .suggested(for: start.photos.map(\.size))
    title = String(start.title.prefix(Self.longestTitle))
    draftKey = .init(photos: start.photos.map(\.id), suggestion: start.suggestion)
    // Who left without making the film finds it as it was.
    if let draft = shelf.draft(draftKey) {
      (chosen, shape, pace, title) = (draft.chosen, draft.shape, draft.pace, draft.title)
      (choices, isHeard) = (draft.choices, draft.isHeard)
    }
    drawTitle()
    playing.changed = { [weak self] in self?.follow() }
  }

  private var loop: RecapTrack? { if case let .loop(track) = music.chosen { track } else { nil } }
  private var hold: Double { pace.hold(to: loop?.beat) }
  /// For how long each is in the film.
  var film: Film {
    let hold = hold
    return Film(holds: inFilm.map { photo in part(photo, hold)?.holds ?? 1 }, hold: hold)
  }
  private var inFilm: [CreatePhoto] { photos.filter { chosen.contains($0.id) } }
  private func part(_ photo: CreatePhoto, _ hold: Double) -> Film.Clip? {
    photo.seconds.map { Film.Clip(choices[photo.id] ?? .init(), seconds: $0, hold: hold) }
  }

  /// The videos in it.
  var clips: [FilmClip] {
    let film = film
    return inFilm.enumerated().compactMap { index, photo in
      part(photo, film.hold).map { FilmClip(photo: photo, index: index, part: $0, due: film.start(of: index)) }
    }
  }
  var isTooLong: Bool { film.length > Film.longest }
  var canMake: Bool { chosen.count >= Film.minPhotos && !isTooLong && sending != .busy && sending != .sent }
  /// What the preview shows.
  var shown: Double { glimpse ?? (!isPlaying && time == 0 ? Self.poster : time) }

  // MARK: How it looks. A film that is changed after it was sent is another film.

  func toggle(_ id: RemoteId) {
    let kept = chosen.contains(id) ? chosen.filter { $0 != id } : photos.map(\.id).filter { $0 == id || chosen.contains($0) }
    guard !kept.isEmpty else { return }
    chosen = kept
    changed()
  }

  func setShape(_ next: Film.Shape) {
    guard next != shape else { return }
    shape = next
    // Those of the other shape are of no use, and thirty of them are large.
    frames = [:]
    drawTitle()
    changed()
  }

  func setPace(_ next: Film.Pace) {
    guard next != pace else { return }
    pace = next
    changed()
  }

  func setTitle(_ next: String) {
    let next = String(next.prefix(Self.longestTitle))
    guard next != title else { return }
    title = next
    drawTitle()
    changed()
  }

  /// The preview shows where it begins. How long it can be shown depends on the pace.
  func setClip(_ id: RemoteId, _ choice: Film.ClipChoice) {
    guard let index = chosen.firstIndex(of: id), photos.contains(where: { $0.id == id && $0.seconds != nil }) else { return }
    if isPlaying { stop() }
    choices[id] = choice
    changed()
    glimpse = film.clear(index)
    follow()
  }

  func setHeard(_ next: Bool) {
    guard next != isHeard else { return }
    isHeard = next
    changed()
  }

  /// Another song, which begins at its beginning.
  func songChanged() {
    time = 0
    changed()
  }

  private func changed() {
    if sending != .busy { sending = .none }
    shelf.keep(draft, draftKey)
    glimpse = nil
    follow()
  }

  private var draft: FilmDraft { FilmDraft(chosen: chosen, shape: shape, pace: pace, title: title, choices: choices, isHeard: isHeard) }

  private var name: String { title.trimmingCharacters(in: .whitespacesAndNewlines) }

  private func drawTitle() { titlePicture = name.isEmpty ? nil : try? FilmDrawing.title(name, shape, scale: FilmDrawing.preview) }

  // MARK: Pictures

  /// The photos in the film that are not here yet, two at a time. One that cannot be had stays black until it is asked for again.
  func load() async {
    let picture = ports.picture, shape = shape
    var wanted = photos.filter { chosen.contains($0.id) && frames[$0.id] == nil }[...]
    await withTaskGroup(of: (RemoteId, CGImage?).self) { group in
      func next() {
        guard let photo = wanted.popFirst() else { return }
        group.addTask {
          guard let image = try? await picture(photo, .page), !Task.isCancelled else { return (photo.id, nil) }
          return (photo.id, try? await FilmDrawing.frame(image, shape))
        }
      }
      next()
      next()
      for await (id, frame) in group {
        guard !Task.isCancelled, shape == self.shape else { return group.cancelAll() }
        if let frame { frames[id] = frame }
        next()
      }
    }
  }

  func loadSmall(_ photo: CreatePhoto) async {
    if small[photo.id] == nil, let image = try? await ports.picture(photo, .small) { small[photo.id] = image }
  }

  // MARK: The preview

  /// The videos show what the film shows.
  func follow() {
    let clips = clips
    playing.follow(clips, film.shots(at: shown), at: shown, isPlaying: isPlaying, isHeard: isHeard)
  }

  func play() {
    glimpse = nil
    if time == 0 { music.restart() }
    music.pause(false)
    last = nil
    isPlaying = true
    follow()
  }

  func stop() {
    isPlaying = false
    music.pause(true)
    music.soften(1)
    playing.pause()
  }

  func close() {
    stop()
    music.close()
    playing.close()
  }

  /// The music leads: that is what the photos change to.
  func tick(_ now: Date) {
    guard isPlaying else { return }
    let passed = last.map { max(0, now.timeIntervalSince($0)) } ?? 0
    last = now
    time = music.position(after: time) ?? time + passed
    let film = film, clips = clips
    guard time >= film.length else {
      if !clips.isEmpty {
        music.soften(film.music(at: time, heard: isHeard ? clips.map(\.index) : []))
        playing.follow(clips, film.shots(at: time), at: time, isPlaying: true, isHeard: isHeard)
      }
      return
    }
    stop()
    time = 0
    follow()
  }

  /// The song is heard while one is chosen.
  func chooseMusic(_ isOpen: Bool) {
    stop()
    glimpse = nil
    time = 0
    if isOpen { music.pause(false) } else { follow() }
  }

  // MARK: The film

  func make() async {
    guard canMake else { return }
    stop()
    sending = .busy
    let name = name, sent = design
    do {
      var order = FilmOrder(photos: chosen, shape: shape, hold: film.hold)
      order.clips = clips.map { FilmOrder.Clip($0.id, start: $0.part.start, holds: $0.part.holds) }
      order.clipSound = isHeard
      order.music = try music.file()
      order.loopSamples = loop?.samples
      guard (order.music?.count ?? 0) <= FilmOrder.largestFile else { throw TooLarge() }
      if !name.isEmpty { (order.title, order.titlePicture) = (name, try await FilmDrawing.titleFile(name, shape)) }
      made.insert(try await shelf.make(order).id, at: 0)
      if made.count == 1, let suggestion { ports.filmed(suggestion) }
      // What was changed meanwhile is another film.
      sending = design == sent ? .sent : .none
      if shelf.draft(draftKey) == sent.draft { shelf.keep(nil, draftKey) }
    } catch {
      sending = .failed
    }
  }

  private struct TooLarge: Error {}

  private struct Design: Equatable { let draft: FilmDraft, song: RecapSong? }

  private var design: Design { Design(draft: draft, song: music.chosen) }
}
