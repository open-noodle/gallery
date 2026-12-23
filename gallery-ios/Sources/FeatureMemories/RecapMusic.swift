import AVFoundation
import Foundation
import GalleryStrings
import Observation

/// One of the loops under a recap. The files and their list are the web's own.
struct RecapTrack: Decodable, Identifiable, Equatable, Sendable {
  let id: String
  let bpm: Double
  /// How long the loop is, at 44.1 kHz.
  let samples: Int

  private static let rate = 44_100.0
  /// Every file holds its loop and half a second more of the same, so it is cut where a decoder's silence at the start has ended.
  private static let cut = 11_025

  static let all: [RecapTrack] = {
    guard let url = file("tracks", "json"), let data = try? Data(contentsOf: url) else { return [] }
    return (try? JSONDecoder().decode([RecapTrack].self, from: data)) ?? []
  }()

  static func file(_ name: String, _ type: String) -> URL? { Bundle.module.url(forResource: name, withExtension: type, subdirectory: "Music") }

  /// How long a page stays that begins `position` seconds into the loop, so that it ends on every other beat and near `wanted`.
  func fitting(_ position: Double, _ wanted: Double) -> Double {
    // Not 60 / bpm: a loop is a whole number of samples, so its beats are a hair off.
    let step = Double(samples) / Self.rate / 16
    return ((position + wanted) / step).rounded() * step - position
  }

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

/// The music under a recap: off until someone turns it on, then what they chose last on this device.
@MainActor @Observable
final class RecapMusic {
  private(set) var chosen: RecapTrack?
  @ObservationIgnored private var player: AVAudioPlayer?
  @ObservationIgnored private var playing: RecapTrack?
  @ObservationIgnored private var isPaused = true
  @ObservationIgnored private let defaults: UserDefaults
  private static let key = "recap.music"

  init(_ defaults: UserDefaults = .standard) {
    self.defaults = defaults
    let id = defaults.string(forKey: Self.key)
    chosen = RecapTrack.all.first { $0.id == id }
  }

  func choose(_ track: RecapTrack?) {
    chosen = track
    defaults.set(track?.id, forKey: Self.key)
  }

  /// Plays what is chosen, once it is read. For a task that begins again with every choice.
  func play() async {
    guard chosen != playing else { return }
    stop()
    guard let track = chosen else { return }
    let loop = await Task.detached(priority: .userInitiated) { try? track.loop() }.value
    guard !Task.isCancelled, chosen == track, let loop, let made = try? AVAudioPlayer(data: loop) else { return }
    made.numberOfLoops = -1
    made.volume = 0
    player = made
    playing = track
    follow()
  }

  func pause(_ paused: Bool) {
    isPaused = paused
    follow()
  }

  func close() {
    isPaused = true
    stop()
    #if os(iOS)
    try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    #endif
  }

  /// How long the page that begins now stays: `wanted`, or a little more or less so that it turns on the beat.
  func stay(_ wanted: Double) -> Double {
    guard let player, let playing, player.isPlaying else { return wanted }
    return playing.fitting(playing.position(at: player.currentTime), wanted)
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
    player.setVolume(0.8, fadeDuration: 0.1)
  }

  private func stop() {
    player?.stop()
    player = nil
    playing = nil
  }
}

extension RecapTrack {
  /// What it is called and what it is like.
  func words(_ tr: Strings) -> (name: String, mood: String) {
    switch id {
    case "daylight": (tr(S.recap_music_daylight), tr(S.recap_music_daylight_mood))
    case "neon": (tr(S.recap_music_neon), tr(S.recap_music_neon_mood))
    case "sunday": (tr(S.recap_music_sunday), tr(S.recap_music_sunday_mood))
    case "stars": (tr(S.recap_music_stars), tr(S.recap_music_stars_mood))
    case "finish": (tr(S.recap_music_finish), tr(S.recap_music_finish_mood))
    default: (id, "")
    }
  }
}
