import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryImages
import Observation

/// Flutter's rules for a person's moments (`video_moments.dart`).
public enum MomentRules {
  /// The moments of several faces of one person, in time order.
  public static func merged(_ perFace: [[VideoMoment]]) -> [VideoMoment] {
    perFace.flatMap { $0 }.sorted { ($0.time, $0.face.description) < ($1.time, $1.face.description) }
  }

  /// The one moment a row stars: each face has a best view, and the row stars the one the detector was surest of.
  public static func starred(_ moments: [VideoMoment]) -> String? {
    var top: VideoMoment?
    for m in moments where m.isBest && m.score > (top?.score ?? -.infinity) { top = m }
    return top?.id
  }

  /// `0:42`, or `1:02:05` past an hour: as the player shows a time.
  public static func time(_ seconds: Double) -> String {
    let s = Int(max(0, seconds.isFinite ? seconds : 0).rounded(.down))
    func two(_ n: Int) -> String { n < 10 ? "0\(n)" : "\(n)" }
    return s >= 3600 ? "\(s / 3600):\(two(s / 60 % 60)):\(two(s % 60))" : "\(s / 60):\(two(s % 60))"
  }
}

/// What the app gives video moments.
public struct MomentsHooks {
  public var isOffline: @MainActor () -> Bool = { false }
  /// Pause the open video at the moment, with the face marked.
  public var seek: @MainActor (_ video: RemoteId, _ moment: VideoMoment) -> Void = { _, _ in }
  /// Take the mark away again: the row closed.
  public var clear: @MainActor (_ video: RemoteId) -> Void = { _ in }
  /// The picture of a person, as the people strip shows it.
  public var face: @Sendable (_ person: RemoteId) async -> CGImage? = { _ in nil }

  public init() {}
}

/// The moments a person appears in a video (38.2), under the details' people: who has a face in it, and for the one chosen,
/// each moment the server recorded. Tapping one pauses the video there. Nothing of it is synced or kept: it is asked when the
/// details of a video open.
@MainActor @Observable public final class VideoMoments {
  public struct Someone: Identifiable, Hashable, Sendable {
    public let id: RemoteId
    public let name: String
    public let faces: [RemoteId]
  }

  public enum Row: Equatable, Sendable {
    case loading
    case moments([VideoMoment], starred: String?)
    /// Nothing recorded: it says so.
    case none
  }

  /// The video it is about.
  public private(set) var video: RemoteId?
  /// With a face in it, in the server's order; empty on a server without moments, which shows nothing.
  public private(set) var people: [Someone] = []
  /// Whose moments are open.
  public private(set) var open: RemoteId?
  public private(set) var row = Row.loading

  @ObservationIgnored public var hooks = MomentsHooks()
  @ObservationIgnored private let server: any VideoMomentsServer
  @ObservationIgnored private var task: Task<Void, Never>?
  @ObservationIgnored private var rowTask: Task<Void, Never>?

  public init(_ server: any VideoMomentsServer) { self.server = server }

  /// The details show this photo. A video of the server, read again each time its details open.
  public func show(_ shown: ViewerRow?) {
    let id = shown.flatMap { $0.isVideo ? $0.ref.remote : nil }
    close()
    task?.cancel()
    video = id
    people = []
    guard let id, !hooks.isOffline() else { return }
    let server = server
    task = Task { [weak self] in
      guard let faces = try? await server.faces(in: id) else { return }
      var people: [Someone] = []
      var at: [RemoteId: Int] = [:]
      for face in faces {
        guard let person = face.person else { continue }
        if let i = at[person] {
          people[i] = Someone(id: person, name: people[i].name, faces: people[i].faces + [face.id])
        } else {
          at[person] = people.count
          people.append(Someone(id: person, name: face.personName, faces: [face.id]))
        }
      }
      // A face the server just listed answers nothing on a server without the route: then there are no moments to show.
      guard let first = people.first?.faces.first, (try? await server.moments(of: first)) != nil else { return }
      guard let self, !Task.isCancelled, video == id else { return }
      self.people = people
    }
  }

  /// Opens a person's moments, or closes them.
  public func toggle(_ person: RemoteId) {
    guard open != person else { return close() }
    close()
    guard let someone = people.first(where: { $0.id == person }), let video else { return }
    open = person
    row = .loading
    let server = server
    rowTask = Task { [weak self] in
      let perFace = await withTaskGroup(of: (Int, [VideoMoment]).self) { group in
        for (i, face) in someone.faces.enumerated() {
          // A face whose moments cannot be read contributes none.
          group.addTask { (i, (try? await server.moments(of: face)) ?? []) }
        }
        var all = [[VideoMoment]](repeating: [], count: someone.faces.count)
        for await (i, m) in group { all[i] = m }
        return all
      }
      guard let self, !Task.isCancelled, open == person, self.video == video else { return }
      let moments = MomentRules.merged(perFace)
      row = moments.isEmpty ? .none : .moments(moments, starred: MomentRules.starred(moments))
    }
  }

  public func close() {
    rowTask?.cancel()
    rowTask = nil
    guard open != nil else { return }
    open = nil
    row = .loading
    if let video { hooks.clear(video) }
  }

  public func tap(_ moment: VideoMoment) {
    guard let video else { return }
    hooks.seek(video, moment)
  }

  /// A moment's crop, at most twice its tile.
  public func crop(_ moment: VideoMoment, side: Int) async -> CGImage? {
    guard let data = await server.crop(of: moment.face, at: moment.time) else { return nil }
    return await Task.detached { PictureFile(data).decode(long: side) }.value
  }
}
