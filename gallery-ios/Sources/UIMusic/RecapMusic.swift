import AVFoundation
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// One of the loops under a recap, a memory or a film. The files and their list are the web's own.
public struct RecapTrack: Decodable, Identifiable, Equatable, Sendable {
  public let id: String
  let bpm: Double
  /// A page turns after so many of them.
  let beats: Int
  /// How long the loop is, at 44.1 kHz.
  public let samples: Int
  /// Those of a set are folded away in the list.
  public let set: Set?

  public enum Set: String, Decodable, CaseIterable, Sendable { case holidays, seasons }

  private static let rate = 44_100.0
  /// Every file holds its loop and half a second more of the same, so it is cut where a decoder's silence at the start has ended.
  private static let cut = 11_025

  public static let all: [RecapTrack] = {
    guard let url = file("tracks", "json"), let data = try? Data(contentsOf: url) else { return [] }
    return (try? JSONDecoder().decode([RecapTrack].self, from: data)) ?? []
  }()

  static func file(_ name: String, _ type: String) -> URL? { Bundle.module.url(forResource: name, withExtension: type, subdirectory: "Music") }

  public var beat: Film.Beat { .init(bpm: bpm, beats: beats, samples: samples) }

  /// Seconds into the loop for a player of `loop()` that is at `time`.
  func position(at time: Double) -> Double { time + Double(Self.cut) / Self.rate }

  /// The loop alone, as a WAV file: it follows itself without a gap.
  func loop() throws -> Data {
    guard let url = Self.file(id, "mp3") else { throw CocoaError(.fileNoSuchFile) }
    let file = try AVAudioFile(forReading: url)
    let needed = Self.cut + samples
    guard let part = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 65_536) else { throw CocoaError(.fileReadCorruptFile) }
    var sound: [Int16] = []
    sound.reserveCapacity(needed + 65_536)
    while sound.count < needed {
      try file.read(into: part)
      guard part.frameLength > 0, let channel = part.floatChannelData?[0] else { throw CocoaError(.fileReadCorruptFile) }
      for k in 0..<Int(part.frameLength) { sound.append(Int16(max(-1, min(1, channel[k])) * 32_767)) }
    }
    return Self.wav(sound[Self.cut..<needed])
  }

  private static func wav(_ sound: ArraySlice<Int16>) -> Data {
    let bytes = UInt32(sound.count * 2)
    var data = Data(capacity: 44 + Int(bytes))
    func add(_ text: String) { data.append(contentsOf: text.utf8) }
    func add<N: FixedWidthInteger>(_ number: N) { withUnsafeBytes(of: number.littleEndian) { data.append(contentsOf: $0) } }
    add("RIFF")
    add(36 + bytes)
    add("WAVEfmt ")
    add(UInt32(16))
    add(UInt16(1))
    add(UInt16(1))
    add(UInt32(rate))
    add(UInt32(rate) * 2)
    add(UInt16(2))
    add(UInt16(16))
    add("data")
    add(bytes)
    sound.withUnsafeBytes { data.append(contentsOf: $0) }
    return data
  }
}

/// A music file of the user's: a copy, so it plays when the first is moved or in a cloud.
public struct OwnSong: Equatable, Sendable {
  public let name: String
  /// In the folder of `RecapMusic`. New for every song, so another one of the same name is another.
  let file: String

  /// Throws when it cannot be read or played.
  static func copy(_ url: URL, to folder: URL) throws -> OwnSong {
    let isScoped = url.startAccessingSecurityScopedResource()
    defer { if isScoped { url.stopAccessingSecurityScopedResource() } }
    let song = OwnSong(name: url.deletingPathExtension().lastPathComponent, file: "\(UUID().uuidString).\(url.pathExtension)")
    let files = FileManager.default
    try files.createDirectory(at: folder, withIntermediateDirectories: true)
    var copy = folder.appendingPathComponent(song.file)
    do {
      try files.copyItem(at: url, to: copy)
      _ = try AVAudioPlayer(contentsOf: copy)
      // It can be chosen again, so it takes no room in a backup.
      var values = URLResourceValues()
      values.isExcludedFromBackup = true
      try copy.setResourceValues(values)
    } catch {
      try? files.removeItem(at: copy)
      throw error
    }
    return song
  }
}

public enum RecapSong: Equatable, Sendable {
  case loop(RecapTrack)
  case own(OwnSong)

  /// What is kept of the choice.
  public var id: String {
    switch self {
    case .loop(let track): track.id
    case .own: "own"
    }
  }
}

/// The music under a recap, a memory or a film: what was chosen last on this device, for each its own. Until then a loop, unless another app plays.
@MainActor @Observable
public final class RecapMusic {
  public private(set) var chosen: RecapSong?
  public private(set) var own: OwnSong?
  /// The loop that suits what is shown, where one is picked, and whether that is what is chosen.
  public private(set) var suited: RecapTrack?
  public private(set) var isPicked = false
  /// The user's file could not be read or played.
  public private(set) var hasFailed = false
  @ObservationIgnored private var player: AVAudioPlayer?
  @ObservationIgnored private var playing: RecapSong?
  @ObservationIgnored private var isPaused = true
  @ObservationIgnored private var loudness = 1.0
  @ObservationIgnored private let defaults: UserDefaults
  @ObservationIgnored private let folder: URL
  /// Nothing is a choice too, and is kept.
  private static let none = "", first = "finish", picked = "picked"
  @ObservationIgnored private let key: String
  private static let nameKey = "recap.song.name", fileKey = "recap.song.file"

  /// `picks`: until something is chosen, a loop is picked for each thing that is shown (`suggest`).
  public init(
    _ defaults: UserDefaults = .standard, key: String = "recap.music", picks: Bool = false,
    folder: URL = .applicationSupportDirectory.appendingPathComponent("RecapSong"), othersPlay: Bool = RecapMusic.othersPlay
  ) {
    self.defaults = defaults
    self.key = key
    self.folder = folder
    if let name = defaults.string(forKey: Self.nameKey), let file = defaults.string(forKey: Self.fileKey),
       FileManager.default.fileExists(atPath: folder.appendingPathComponent(file).path) {
      own = OwnSong(name: name, file: file)
    }
    let id = defaults.string(forKey: key) ?? (othersPlay ? Self.none : picks ? Self.picked : Self.first)
    let songs = RecapTrack.all.map(RecapSong.loop) + (own.map { [.own($0)] } ?? [])
    chosen = songs.first { $0.id == id }
    isPicked = picks && id == Self.picked
  }

  public func choose(_ song: RecapSong?) {
    isPicked = false
    chosen = song
    defaults.set(song?.id ?? Self.none, forKey: key)
  }

  /// What suits what is shown from now on.
  public func suggest(_ track: String) {
    suited = RecapTrack.all.first { $0.id == track }
    if isPicked { chosen = suited.map(RecapSong.loop) }
  }

  public func choosePicked() {
    isPicked = true
    chosen = suited.map(RecapSong.loop)
    defaults.set(Self.picked, forKey: key)
  }

  /// Takes a file of the user's in place of the one before, and chooses it.
  public func add(_ url: URL) async {
    let folder = folder
    let song = await Task.detached(priority: .userInitiated) { try? OwnSong.copy(url, to: folder) }.value
    hasFailed = song == nil
    guard let song else { return }
    if let own { try? FileManager.default.removeItem(at: folder.appendingPathComponent(own.file)) }
    own = song
    defaults.set(song.name, forKey: Self.nameKey)
    defaults.set(song.file, forKey: Self.fileKey)
    choose(.own(song))
  }

  /// Plays what is chosen, once it is read. For a task that begins again with every choice.
  public func play() async {
    guard chosen != playing else { return }
    stop()
    guard let song = chosen else { return release() }
    let made: AVAudioPlayer
    switch song {
    case .loop(let track):
      let loop = await Task.detached(priority: .userInitiated) { try? track.loop() }.value
      guard !Task.isCancelled, chosen == song, let loop, let player = try? AVAudioPlayer(data: loop) else { return }
      made = player
    case .own(let own):
      guard let player = try? AVAudioPlayer(contentsOf: folder.appendingPathComponent(own.file)) else { return hasFailed = true }
      made = player
    }
    made.numberOfLoops = -1
    made.volume = 0
    player = made
    playing = song
    follow()
  }

  public func pause(_ paused: Bool) {
    isPaused = paused
    follow()
  }

  /// From 0 to 1: quieter while something else is heard.
  public func soften(_ loudness: Double) {
    guard loudness != self.loudness else { return }
    self.loudness = loudness
    if !isPaused { player?.volume = Self.volume(loudness) }
  }

  static func volume(_ loudness: Double) -> Float { Float(0.8 * loudness) }

  public func close() {
    isPaused = true
    stop()
    release()
  }

  public nonisolated static var othersPlay: Bool {
    #if os(iOS)
    AVAudioSession.sharedInstance().isOtherAudioPlaying
    #else
    false
    #endif
  }

  /// Another app's music goes on.
  private func release() {
    #if os(iOS)
    try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    #endif
  }

  /// How long the page that begins now stays: `wanted`, or a little more or less so that it turns on the beat of a loop.
  public func stay(_ wanted: Double) -> Double {
    guard let player, case .loop(let track) = playing, player.isPlaying else { return wanted }
    return track.beat.fitting(track.position(at: player.currentTime), wanted)
  }

  /// Back to where the song begins.
  public func restart() { player?.currentTime = 0 }

  /// Seconds since the song began, which a film's photos follow. Nil while none plays: a clock has to do then. A loop shorter than
  /// the film begins again, so `last` is where the film was.
  public func position(after last: Double) -> Double? {
    guard let player, player.isPlaying, player.duration > 0 else { return nil }
    return Self.position(player.currentTime, of: player.duration, after: last)
  }

  static func position(_ now: Double, of duration: Double, after last: Double) -> Double {
    now + max(0, ((last - now) / duration).rounded()) * duration
  }

  /// What is chosen, as the file it is, for the server to put under a film. Nil for no music.
  public func file() throws -> Data? {
    switch chosen {
    case nil: return nil
    case .own(let own): return try Data(contentsOf: folder.appendingPathComponent(own.file), options: .mappedIfSafe)
    case .loop(let track):
      guard let url = RecapTrack.file(track.id, "mp3") else { throw CocoaError(.fileNoSuchFile) }
      return try Data(contentsOf: url)
    }
  }

  private func follow() {
    guard let player else { return }
    if isPaused { return player.pause() }
    guard !player.isPlaying else { return }
    #if os(iOS)
    // The silent switch is respected; somebody else's music gives way, because two at once is noise.
    try? AVAudioSession.sharedInstance().setCategory(.soloAmbient)
    #endif
    player.play()
    player.setVolume(Self.volume(loudness), fadeDuration: 0.1)
  }

  private func stop() {
    player?.stop()
    player = nil
    playing = nil
  }
}

extension RecapTrack {
  /// What it is called and what it is like.
  public func words(_ tr: Strings) -> (name: String, mood: String) {
    switch id {
    case "daylight": (tr(S.recap_music_daylight), tr(S.recap_music_daylight_mood))
    case "neon": (tr(S.recap_music_neon), tr(S.recap_music_neon_mood))
    case "sunday": (tr(S.recap_music_sunday), tr(S.recap_music_sunday_mood))
    case "stars": (tr(S.recap_music_stars), tr(S.recap_music_stars_mood))
    case "finish": (tr(S.recap_music_finish), tr(S.recap_music_finish_mood))
    case "sleigh": (tr(S.recap_music_sleigh), tr(S.recap_music_sleigh_mood))
    case "candle": (tr(S.recap_music_candle), tr(S.recap_music_candle_mood))
    case "midnight": (tr(S.recap_music_midnight), tr(S.recap_music_midnight_mood))
    case "moon": (tr(S.recap_music_moon), tr(S.recap_music_moon_mood))
    case "letter": (tr(S.recap_music_letter), tr(S.recap_music_letter_mood))
    case "parade": (tr(S.recap_music_parade), tr(S.recap_music_parade_mood))
    case "waves": (tr(S.recap_music_waves), tr(S.recap_music_waves_mood))
    case "spring": (tr(S.recap_music_spring), tr(S.recap_music_spring_mood))
    case "summer": (tr(S.recap_music_summer), tr(S.recap_music_summer_mood))
    case "fall": (tr(S.recap_music_fall), tr(S.recap_music_fall_mood))
    case "frost": (tr(S.recap_music_frost), tr(S.recap_music_frost_mood))
    default: (id, "")
    }
  }
}

extension RecapTrack.Set {
  func words(_ tr: Strings) -> (name: String, mood: String) {
    switch self {
    case .holidays: (tr(S.recap_music_holidays), tr(S.recap_music_holidays_mood))
    case .seasons: (tr(S.recap_music_seasons), tr(S.recap_music_seasons_mood))
    }
  }
}
