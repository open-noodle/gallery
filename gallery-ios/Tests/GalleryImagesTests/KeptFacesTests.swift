import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import GalleryImages

/// Faces stay on the disk, so that a people page opened in the next run draws them without the server.
struct KeptFacesTests {
  final class Source: FacePictures {
    let asked = Mutex<[String]>([])
    func picture(of ref: PersonRef, version: String?) async -> Data? {
      asked.withLock { $0.append("\(ref.id) \(version ?? "")") }
      return version == "none" ? nil : Data("face \(ref.id) \(version ?? "")".utf8)
    }
    var count: Int { asked.withLock { $0.count } }
  }

  let folder = FileManager.default.temporaryDirectory.appendingPathComponent("faces-\(UUID().uuidString)")
  static let ann = PersonRef(RemoteId(high: 1, low: 1))
  static let spaced = PersonRef(RemoteId(high: 1, low: 1), space: RemoteId(high: 2, low: 2))

  @Test func aFaceIsAskedForOnceAcrossRuns() async {
    defer { try? FileManager.default.removeItem(at: folder) }
    let source = Source()
    let first = await KeptFaces(folder, source).picture(of: Self.ann, version: "a")
    let again = await KeptFaces(folder, source).picture(of: Self.ann, version: "a")
    #expect(first != nil && again == first)
    #expect(source.count == 1, "the next run reads the disk")
  }

  @Test func whatArrivesAfterItsSessionEndedIsNotKept() async {
    defer { try? FileManager.default.removeItem(at: folder) }
    let source = Source(), faces = KeptFaces(folder, source) { false }
    #expect(await faces.picture(of: Self.ann, version: "a") == nil)
    #expect(!FileManager.default.fileExists(atPath: folder.path), "nothing of it on the disk")
  }

  @Test func aNewFaceOrAnotherProfileIsAskedFor() async {
    defer { try? FileManager.default.removeItem(at: folder) }
    let source = Source(), faces = KeptFaces(folder, source)
    _ = await faces.picture(of: Self.ann, version: "a")
    let newer = await faces.picture(of: Self.ann, version: "b")
    let space = await faces.picture(of: Self.spaced, version: "a")
    #expect(source.count == 3)
    #expect(newer != nil && space != nil)
  }

  @Test func aChosenPictureTakesThePlaceOfTheOneWithoutAVersion() async {
    defer { try? FileManager.default.removeItem(at: folder) }
    let source = Source(), faces = KeptFaces(folder, source), chosen = Data("chosen".utf8)
    _ = await faces.picture(of: Self.ann, version: nil)
    faces.keep(chosen, of: Self.ann, version: "b")
    #expect(await KeptFaces(folder, source).picture(of: Self.ann, version: nil) == chosen)
    #expect(await KeptFaces(folder, source).picture(of: Self.ann, version: "b") == chosen)
    #expect(source.count == 1)
  }

  @Test func noFaceIsNotKeptAndClearingForgetsAll() async {
    defer { try? FileManager.default.removeItem(at: folder) }
    let source = Source(), faces = KeptFaces(folder, source)
    #expect(await faces.picture(of: Self.ann, version: "none") == nil)
    #expect(await faces.picture(of: Self.ann, version: "none") == nil)
    #expect(source.count == 2, "a missing face is asked for again")
    _ = await faces.picture(of: Self.ann, version: "a")
    faces.clear()
    _ = await KeptFaces(folder, source).picture(of: Self.ann, version: "a")
    #expect(source.count == 4)
  }
}
