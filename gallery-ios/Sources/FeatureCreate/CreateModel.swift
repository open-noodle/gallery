import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// Create's first page: a sentence, today's memories, or photos picked by hand.
@MainActor @Observable
public final class CreateModel {
  public struct Moment: Hashable, Sendable, Identifiable {
    public let id: RemoteId
    public let title: String
    public let photos: [CreatePhoto]
    /// With its videos.
    public let items: [CreatePhoto]
  }

  public var text = ""
  public private(set) var found: Described?
  public private(set) var isFinding = false
  public private(set) var problem: StringKey?
  public private(set) var moments: [Moment] = []
  @ObservationIgnored let ports: CreatePorts
  @ObservationIgnored private var latest = 0

  public init(_ ports: CreatePorts) { self.ports = ports }

  public var canFind: Bool { !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

  /// Names that could be more than one person.
  public var unclear: [Described.Part] { found?.parts.filter { !$0.options.isEmpty } ?? [] }

  public var collage: CollageStart? {
    guard let found, found.photos.count >= Collage.minPhotos else { return nil }
    return CollageStart(found.photos, title: found.title, count: CollageMaker.startCount)
  }

  /// Where films can be made.
  public var films: FilmShelf? { ports.films.flatMap { $0.isSupported ? $0 : nil } }

  public var film: FilmStart? {
    guard films != nil, let found, found.photos.count >= Film.minPhotos else { return nil }
    return FilmStart(found.photos, title: found.title)
  }

  public func film(of moment: Moment) -> FilmStart? {
    guard let films else { return nil }
    let items = films.takesVideos ? moment.items : moment.photos
    return items.count < Film.minPhotos ? nil : FilmStart(items, title: moment.title)
  }

  /// The answer to the last sentence counts, whichever comes last.
  public func find() async {
    guard canFind else { return }
    latest += 1
    let request = latest
    isFinding = true
    let answer: Result<Described, any Error>
    do { answer = .success(try await describe(text)) } catch { answer = .failure(error) }
    guard request == latest else { return }
    isFinding = false
    switch answer {
    case let .success(described): (found, problem) = (described, nil)
    case let .failure(error): (found, problem) = (nil, Self.words(error))
    }
  }

  /// The server works out people, places and dates. Of the words it is left with, the device's model may pick those that can be
  /// seen; then the server looks again. Whatever goes wrong with that, its first answer stands.
  private func describe(_ text: String) async throws -> Described {
    let language = ports.strings.locale.tag
    let first = try await ports.describe.describe(text, language: language, look: nil)
    guard let pick = ports.pick, let left = VisibleWords.toPick(first), let answer = await pick(left, language),
      let look = VisibleWords.picked(answer, from: left),
      let second = try? await ports.describe.describe(text, language: language, look: look), second.photos.count >= Collage.minPhotos
    else { return first }
    return second
  }

  /// The full name takes the place of the one that was typed.
  public func choose(_ name: String, for part: Described.Part) async {
    if let range = text.range(of: part.text) { text.replaceSubrange(range, with: name) }
    await find()
  }

  static func words(_ error: any Error, or other: StringKey = S.failed_to_load_assets) -> StringKey {
    switch error as? AppError {
    case .unsupported: S.actions_reason_unsupported
    case .offline, .unreachable, .localNetworkNotAllowed, .unverifiedNetwork: S.backup_say_away
    default: other
    }
  }

  /// Until it is cancelled: today's memories that have enough photos.
  public func run() async {
    for await lane in ports.memories.lane.values() {
      moments = (lane ?? []).compactMap { memory in
        let photos = memory.photos.compactMap { CreatePhoto($0.facts) }, items = memory.photos.compactMap { CreatePhoto($0.facts, orVideo: true) }
        return photos.count < Collage.minPhotos ? nil : Moment(id: memory.id, title: ports.title(memory), photos: photos, items: items)
      }
    }
  }
}
