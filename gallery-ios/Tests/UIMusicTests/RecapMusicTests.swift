import Foundation
import GalleryStrings
import Testing
@testable import UIMusic

/// The same cases as the web's `recap-music.spec.ts`.
struct RecapMusicTests {
  @Test func theFilesAreTheWebs() throws {
    let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../..").standardized
    let ours = repo.appendingPathComponent("gallery-ios/Sources/UIMusic/Music"), webs = repo.appendingPathComponent("web/src/lib/gallery/recap/music")
    let names = try FileManager.default.contentsOfDirectory(atPath: webs.path).sorted()
    #expect(try FileManager.default.contentsOfDirectory(atPath: ours.path).sorted() == names)
    for name in names { #expect(try Data(contentsOf: ours.appendingPathComponent(name)) == Data(contentsOf: webs.appendingPathComponent(name)), "\(name)") }
    #expect(names == (RecapTrack.all.map { "\($0.id).mp3" } + ["tracks.json"]).sorted())
  }

  /// A loop whose end does not lead into its start is heard as a jump.
  @Test(arguments: RecapTrack.all) func aLoopLeadsIntoItself(_ track: RecapTrack) throws {
    let beats = Double(track.samples) / 44_100 * track.bpm / 60
    #expect(abs(beats - beats.rounded()) < 0.02 && Int(beats.rounded()) % (4 * track.beats) == 0, "whole bars")
    let loop = try track.loop()
    #expect(loop.count == 44 + track.samples * 2)
    let bytes = [UInt8](loop.dropFirst(44))
    let sound = stride(from: 0, to: bytes.count, by: 2).map { Int(Int16(bitPattern: UInt16(bytes[$0]) | UInt16(bytes[$0 + 1]) << 8)) }
    let steps = zip(sound, sound.dropFirst()).map { abs($1 - $0) }
    let loudest = sound.map(abs).max() ?? 0, steepest = steps.max() ?? 0
    #expect(loudest > 1600)
    #expect(abs(sound[0] - sound[sound.count - 1]) <= steepest)
  }

  @Test(arguments: RecapTrack.all) func aPageEndsOnABeat(_ track: RecapTrack) {
    let step = Double(track.beats) * 60 / track.bpm
    for position in [0, 1.3, 17] {
      let seconds = track.beat.fitting(position, 5)
      #expect(abs(seconds - 5) <= step / 2 + 1e-9)
      let beats = (position + seconds) / step
      #expect(abs(beats - beats.rounded()) < 0.01)
    }
  }

  @Test func everyTrackHasAName() {
    let words = StringCatalog.shared.strings(AppLocale("de"))
    for track in RecapTrack.all { #expect(track.words(words).name != track.id && !track.words(words).mood.isEmpty) }
    for set in RecapTrack.Set.allCases { #expect(!set.words(words).name.isEmpty && RecapTrack.all.contains { $0.set == set }) }
  }

  @MainActor @Test func theChoiceIsKeptAndNothingIsHeardUntilThen() throws {
    let name = "recap-music-tests", defaults = try #require(UserDefaults(suiteName: name))
    defaults.removePersistentDomain(forName: name)
    defer { defaults.removePersistentDomain(forName: name) }
    #expect(RecapMusic(defaults, othersPlay: true).chosen == nil, "another app's music goes on")
    let music = RecapMusic(defaults, othersPlay: false)
    #expect(music.chosen?.id == "finish" && music.stay(5) == 5)
    music.choose(.loop(RecapTrack.all[1]))
    #expect(RecapMusic(defaults).chosen == .loop(RecapTrack.all[1]))
    #expect(RecapMusic(defaults, othersPlay: true).chosen == .loop(RecapTrack.all[1]), "what was chosen plays")
    music.choose(nil)
    #expect(RecapMusic(defaults, othersPlay: false).chosen == nil, "so does nothing")
    defaults.set("gone", forKey: "recap.music")
    #expect(RecapMusic(defaults).chosen == nil)
  }

  @MainActor @Test func aFilmGetsTheFileOfALoop() throws {
    let name = "film-music-tests", defaults = try #require(UserDefaults(suiteName: name))
    defer { defaults.removePersistentDomain(forName: name) }
    let music = RecapMusic(defaults, key: "film.music", othersPlay: false)
    for track in RecapTrack.all {
      music.choose(.loop(track))
      let sent = try music.file(), url = try #require(RecapTrack.file(track.id, "mp3"))
      #expect(try sent == Data(contentsOf: url))
    }
    music.choose(nil)
    let none = try music.file()
    #expect(none == nil && music.position(after: 3) == nil, "a clock leads a silent film")
  }

  /// A film can be longer than the song under it, which begins again then.
  @MainActor @Test(arguments: [(0.0, 0.0, 0.0), (0.5, 0.45, 0.5), (0.1, 5.9, 6.1), (5.9, 6.0, 5.9), (2.0, 13.9, 14.0), (0.0, 12.0, 12.0)])
  func aFilmGoesOnWhenItsSongBeginsAgain(_ now: Double, _ last: Double, _ position: Double) {
    #expect(abs(RecapMusic.position(now, of: 6, after: last) - position) < 1e-9)
  }

  @MainActor @Test func aSongOfOnesOwnIsCopiedAndTakesThePlaceOfTheOneBefore() async throws {
    let name = "recap-song-tests", defaults = try #require(UserDefaults(suiteName: name)), files = FileManager.default
    defaults.removePersistentDomain(forName: name)
    let folder = files.temporaryDirectory.appendingPathComponent("recap-song-\(UUID().uuidString)")
    defer {
      defaults.removePersistentDomain(forName: name)
      try? files.removeItem(at: folder)
    }
    let kept = folder.appendingPathComponent("kept"), notes = folder.appendingPathComponent("notes.mp3")
    try files.createDirectory(at: folder, withIntermediateDirectories: true)
    try Data("no music at all".utf8).write(to: notes)
    let music = RecapMusic(defaults, folder: kept, othersPlay: true)

    await music.add(notes)
    #expect(music.hasFailed && music.own == nil && music.chosen == nil)
    #expect(try files.contentsOfDirectory(atPath: kept.path).isEmpty)

    await music.add(try #require(RecapTrack.file("neon", "mp3")))
    let first = try #require(music.own)
    #expect(!music.hasFailed && first.name == "neon" && music.chosen == .own(first) && music.stay(5) == 5)
    let neon = try Data(contentsOf: try #require(RecapTrack.file("neon", "mp3"))), sent = try music.file()
    #expect(sent == neon, "what a film is sent")
    await music.add(try #require(RecapTrack.file("stars", "mp3")))
    let second = try #require(music.own)
    #expect(try files.contentsOfDirectory(atPath: kept.path) == [second.file])
    #expect(RecapMusic(defaults, folder: kept).chosen == .own(second))

    try files.removeItem(at: kept)
    #expect(RecapMusic(defaults, folder: kept).chosen == nil, "a song that is gone is no song")
    #expect(throws: (any Error).self) { try music.file() }
  }
}
