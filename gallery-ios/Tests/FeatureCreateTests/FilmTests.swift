import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import ImageIO
import Testing
import UIMusic
@testable import FeatureCreate

private let red: UInt32 = 0xC02020, blue: UInt32 = 0x2040C0

/// The colors of a picture, `alpha` last.
private struct Dots {
  let width: Int, height: Int
  private var bytes: [UInt8]

  init(_ image: CGImage) {
    (width, height) = (image.width, image.height)
    bytes = [UInt8](repeating: 0, count: image.width * image.height * 4)
    bytes.withUnsafeMutableBytes { memory in
      let context = CGContext(
        data: memory.baseAddress, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: image.width * 4,
        space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
      context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
    }
  }

  /// From the top left, as shares of the picture.
  subscript(_ x: Double, _ y: Double) -> [Int] {
    let at = (min(height - 1, Int(y * Double(height))) * width + min(width - 1, Int(x * Double(width)))) * 4
    return bytes[at..<at + 4].map(Int.init)
  }

  func isNear(_ x: Double, _ y: Double, _ rgb: UInt32, within: Int = 8) -> Bool {
    zip(self[x, y], [Int(rgb >> 16 & 0xFF), Int(rgb >> 8 & 0xFF), Int(rgb & 0xFF)]).allSatisfy { abs($0 - $1) <= within }
  }
}

struct FilmDrawingTests {
  private func film(_ frames: [CGImage?], title: CGImage? = nil, at time: Double) throws -> Dots {
    let context = try #require(CGContext(
      data: nil, width: 480, height: 270, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
    context.translateBy(x: 0, y: 270)
    context.scaleBy(x: 1, y: -1)
    FilmDrawing.draw(Film(count: frames.count, hold: 3), frames: frames, title: title, at: time, context, CGSize(width: 480, height: 270))
    return Dots(try #require(context.makeImage()))
  }

  @Test func aPhotoFillsTheFrameTheRightWayUpOrIsWholeOverItsBlur() async throws {
    let wide = Dots(try await FilmDrawing.frame(picture(400, 300, red, lower: blue), .landscape))
    #expect(wide.width == 960 && wide.height == 540)
    #expect(wide.isNear(0.01, 0.1, red) && wide.isNear(0.99, 0.9, blue))
    let tall = Dots(try await FilmDrawing.frame(picture(300, 600, red, lower: blue), .landscape))
    #expect(tall.isNear(0.5, 0.05, red) && tall.isNear(0.5, 0.95, blue), "all of it")
    // Beside it a darker one of itself, without an edge between its colors.
    #expect(tall[0.05, 0.1][0] < 0xA8 && tall[0.05, 0.1][0] > 0x50 && tall[0.05, 0.1][2] < 0x60)
    let middle = tall[0.05, 0.5]
    #expect(middle[0] > 0x30 && middle[0] < 0x90 && middle[2] > 0x30 && middle[2] < 0x90, "\(middle)")
  }

  @Test func photosFadeIntoEachOtherAndTheFilmEndsInBlack() throws {
    let frames = [picture(96, 54, red), picture(96, 54, blue), nil]
    #expect(try film(frames, at: 1).isNear(0.5, 0.5, red) && film(frames, at: 4).isNear(0.5, 0.5, blue))
    let between = try film(frames, at: 3)[0.5, 0.5]
    #expect(abs(between[0] - 0x70) < 10 && abs(between[2] - 0x70) < 10, "\(between)")
    #expect(try film(frames, at: 7).isNear(0.5, 0.5, 0), "one that is not here yet")
    #expect(try film([picture(96, 54, red)], at: 3).isNear(0.5, 0.5, 0))
  }

  @Test(arguments: Film.Shape.allCases, ["Iceland", String(repeating: "Iceland in June ", count: 5), "Donaudampfschifffahrtsgesellschaftskapitän", "冰岛的夏天和漫长的白昼与午夜太阳"])
  func aTitleIsWhiteInTheMiddleAndNeverWiderThanTheFilm(_ shape: Film.Shape, _ text: String) throws {
    let title = try FilmDrawing.title(text, shape, scale: 0.25), dots = Dots(title)
    #expect(Double(title.width) == shape.size.width / 4 && Double(title.height) == shape.size.height / 4)
    var left = 1.0, right = 0.0, top = 1.0, bottom = 0.0
    for x in stride(from: 0, to: title.width, by: 2) {
      for y in stride(from: 0, to: title.height, by: 2) {
        let at = (Double(x) / Double(title.width), Double(y) / Double(title.height))
        if dots[at.0, at.1][0] > 200 { (left, right, top, bottom) = (min(left, at.0), max(right, at.0), min(top, at.1), max(bottom, at.1)) }
      }
    }
    #expect(left >= 0.07 && right <= 0.93 && right > left, "\(left)–\(right)")
    #expect(abs((left + right) / 2 - 0.5) < 0.02 && abs((top + bottom) / 2 - 0.5) < 0.06, "\(top)–\(bottom)")
    let middle = dots[0.02, 0.5][3], corner = dots[0.001, 0.001][3]
    #expect(corner >= 36 && middle > corner && middle < 115, "a shade that is darkest in the middle: \(middle) \(corner)")
  }

  @Test func theServerGetsTheTitleInTheSizeOfTheFilm() async throws {
    let file = try await FilmDrawing.titleFile("Iceland", .portrait)
    let source = try #require(CGImageSourceCreateWithData(file as CFData, nil)), image = try #require(CGImageSourceCreateImageAtIndex(source, 0, nil))
    #expect(CGImageSourceGetType(source) as String? == "public.png" && image.width == 1080 && image.height == 1920)
    #expect(Dots(image)[0.001, 0.001][3] < 60, "what is behind it shows")
  }
}

private final class Server: FilmServer {
  let answer = Shared<Result<[MadeFilm], AppError>>(.success([]))
  let orders = Shared<[FilmOrder]>([])
  let refuses = Shared(false)
  /// Asked for while an answer is under way.
  let meanwhile = Shared<(@Sendable () async -> Void)?>(nil)
  let asked = Shared(0)

  func films() async throws -> [MadeFilm] {
    asked.change { $0 += 1 }
    let now = answer.value
    if let work = meanwhile.value {
      meanwhile.change { $0 = nil }
      await work()
    }
    return try now.get()
  }

  func make(_ order: FilmOrder) async throws -> MadeFilm {
    if refuses.value { throw AppError.quota }
    orders.change { $0.append(order) }
    let film = MadeFilm(id: remote(900 + orders.value.count), title: order.title, stage: .making)
    answer.change { $0 = .success([film] + ((try? $0.get()) ?? [])) }
    return film
  }
}

private final class NoMemories: Memories {
  let isOn = LiveValue(true)
  let lane = LiveValue<[Memory]?>(nil)
  func refresh() {}
  func page(saved _: Bool, after _: MemoryCursor?) async throws -> MemoryPage { MemoryPage([]) }
  func synced(saved _: Bool) async -> [Memory] { [] }
  func one(_: RemoteId) async -> Memory? { nil }
  func space(of _: MemoryPhoto) async -> RemoteId? { nil }
}

private struct Words: DescribeServer {
  let photos: [CreatePhoto]
  func describe(_: String, language _: String?, look _: String?) async throws -> Described { Described(title: "Iceland", parts: [], photos: photos) }
}

private func photos(_ numbers: ClosedRange<Int>, width: Int = 400, height: Int = 300) -> [CreatePhoto] {
  numbers.map { CreatePhoto(id: remote($0), width: width, height: height) }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct FilmModelTests {
  private let server = Server()

  private func ports(_ shelf: FilmShelf?, words: [CreatePhoto] = [], picture: @escaping CreatePorts.Picture = { _, _ in FeatureCreateTests.picture(40, 30, 0x808080) }) -> CreatePorts {
    var ports = CreatePorts(
      describe: Words(photos: words), memories: NoMemories(), picture: picture, save: { _, _ in .uploaded },
      strings: StringCatalog.shared.strings(.english), title: { _ in "A day" })
    ports.pick = nil
    ports.films = shelf
    return ports
  }

  private func music(_ song: RecapSong?) throws -> RecapMusic {
    let name = "film-tests-\(UUID().uuidString)", defaults = try #require(UserDefaults(suiteName: name))
    let music = RecapMusic(defaults, key: "film.music", othersPlay: true)
    defaults.removePersistentDomain(forName: name)
    if let song { music.choose(song) }
    defaults.removePersistentDomain(forName: name)
    return music
  }

  private func model(_ start: FilmStart, _ song: RecapSong? = nil) throws -> FilmModel {
    try #require(FilmModel(ports(FilmShelf(server)), start, music: try music(song)))
  }

  @Test func startsWithAllPhotosInTheirShapeAndHasTooFewWithTwo() throws {
    let model = try model(FilmStart(photos(1...40, width: 300, height: 400), title: String(repeating: "a", count: 100)))
    #expect(model.chosen.count == 30 && model.shape == .portrait && model.title.count == 80 && model.canMake)
    #expect(FilmModel(ports(FilmShelf(server)), FilmStart(photos(1...2)), music: try music(nil)) == nil)
    #expect(FilmModel(ports(nil), FilmStart(photos(1...5)), music: try music(nil)) == nil, "no server that makes films")
  }

  @Test func aPhotoThatComesBackIsWhereItWas() throws {
    let model = try model(FilmStart(photos(1...4)))
    model.toggle(remote(2))
    #expect(model.chosen == [1, 3, 4].map(remote) && model.canMake)
    model.toggle(remote(1))
    #expect(!model.canMake, "two are too few")
    model.toggle(remote(2))
    model.toggle(remote(1))
    #expect(model.chosen == (1...4).map(remote))
    for number in 1...4 { model.toggle(remote(number)) }
    #expect(model.chosen == [remote(4)], "a film has a photo to show")
  }

  @Test func theFilmIsSentAsItIsAndOnceUntilItChanges() async throws {
    let neon = try #require(RecapTrack.all.first { $0.id == "neon" }), model = try model(FilmStart(photos(1...4), title: " Iceland "), .loop(neon))
    model.toggle(remote(3))
    model.setPace(.quick)
    await model.make()
    #expect(model.sending == .sent && !model.canMake)
    let order = try #require(server.orders.value.first)
    #expect(order.photos == [1, 2, 4].map(remote) && order.shape == .landscape && order.title == "Iceland")
    #expect(order.hold == Film.Pace.quick.hold(to: neon.beat) && order.loopSamples == neon.samples && order.titlePicture != nil)
    #expect(try order.music == model.music.file())
    #expect(model.made == [remote(901)] && model.shelf.films.first?.stage == .making)
    await model.make()
    #expect(server.orders.value.count == 1, "not twice")
    model.setTitle(" ")
    model.music.choose(nil)
    model.songChanged()
    #expect(model.sending == .none)
    await model.make()
    let silent = try #require(server.orders.value.last)
    #expect(silent.title.isEmpty && silent.titlePicture == nil && silent.music == nil && silent.loopSamples == nil && silent.hold == 2)
  }

  @Test func aRefusedFilmCanBeSentAgain() async throws {
    let model = try model(FilmStart(photos(1...3)))
    server.refuses.change { $0 = true }
    await model.make()
    #expect(model.sending == .failed && model.canMake && model.made.isEmpty)
    server.refuses.change { $0 = false }
    await model.make()
    #expect(model.sending == .sent)
  }

  @Test func aClockLeadsASilentFilmWhichStopsAtItsEnd() throws {
    let model = try model(FilmStart(photos(1...3))), start = Date(timeIntervalSince1970: 1_000)
    #expect(model.shown == FilmModel.poster && model.film.length == 9)
    model.tick(start)
    #expect(model.time == 0, "it does not play")
    model.play()
    model.tick(start)
    #expect(model.shown == 0)
    model.tick(start.addingTimeInterval(2.5))
    model.stop()
    model.tick(start.addingTimeInterval(60))
    #expect(model.time == 2.5)
    model.play()
    model.tick(start.addingTimeInterval(70))
    model.tick(start.addingTimeInterval(71))
    #expect(model.time == 3.5, "the time it stood still does not count")
    model.tick(start.addingTimeInterval(80))
    #expect(!model.isPlaying && model.time == 0 && model.shown == FilmModel.poster)
  }

  @Test func loadsWhatIsInTheFilmAndAgainInAnotherShape() async throws {
    let asked = Shared<[RemoteId]>([]), isBroken = Shared(true)
    let ports = ports(FilmShelf(server), picture: { photo, _ in
      asked.change { $0.append(photo.id) }
      if isBroken.value, photo.id == remote(1) { throw AppError.offline }
      return FeatureCreateTests.picture(40, 30, 0x808080)
    })
    let model = try #require(FilmModel(ports, FilmStart(photos(1...5)), music: try music(nil)))
    model.toggle(remote(5))
    await model.load()
    #expect(asked.value == (1...4).map(remote) && model.frames.count == 3)
    isBroken.change { $0 = false }
    await model.load()
    #expect(asked.value.count == 5 && model.frames.count == 4)
    model.setShape(.square)
    #expect(model.frames.isEmpty)
    await model.load()
    #expect(model.frames.values.allSatisfy { $0.width == 540 && $0.height == 540 } && model.frames.count == 4)
  }

  // MARK: The shelf

  @Test func filmsAreOfferedOnceAServerAnsweredForThem() async throws {
    let shelf = FilmShelf(server), create = CreateModel(ports(shelf, words: photos(1...3)))
    create.text = "Iceland"
    await create.find()
    #expect(create.film == nil && create.collage != nil)
    server.answer.change { $0 = .failure(.offline) }
    await shelf.load()
    #expect(!shelf.isSupported)
    server.answer.change { $0 = .success([]) }
    await shelf.load()
    #expect(create.film?.photos.count == 3 && create.film?.title == "Iceland")
    #expect(create.film(of: .init(id: remote(7), title: "A day", photos: photos(1...2))) == nil)
    server.answer.change { $0 = .failure(.offline) }
    await shelf.load()
    #expect(shelf.isSupported, "it did not forget how")
    server.answer.change { $0 = .failure(.unsupported) }
    await shelf.load()
    #expect(create.films == nil, "another server, or an older one again")
  }

  @Test func followsAFilmUntilItIsReadyAndThenAsksForIt() async {
    var arrivals = 0
    let shelf = FilmShelf(server) { arrivals += 1 }, making = MadeFilm(id: remote(1), title: "", stage: .making)
    let old = MadeFilm(id: remote(2), title: "", stage: .ready(remote(8)))
    server.answer.change { $0 = .success([making, old]) }
    let server = server
    let work = Task { await shelf.follow(every: .milliseconds(1)) }
    for _ in 0..<3_000 where server.asked.value < 3 { try? await Task.sleep(for: .milliseconds(1)) }
    #expect(shelf.isMaking && arrivals == 0)
    server.answer.change { $0 = .success([MadeFilm(id: remote(1), title: "", stage: .ready(remote(9))), old]) }
    await work.value
    #expect(!shelf.isMaking && arrivals == 1)
    let asked = server.asked.value
    await shelf.follow(every: .milliseconds(1))
    #expect(server.asked.value == asked + 1 && arrivals == 1)
  }

  @Test func anAnswerFromBeforeAFilmDoesNotTakeItAway() async {
    let shelf = FilmShelf(server)
    server.meanwhile.change { $0 = { _ = try? await shelf.make(FilmOrder(photos: [], shape: .square, hold: 3)) } }
    await shelf.load()
    #expect(shelf.films.count == 1 && shelf.isSupported)
  }
}
