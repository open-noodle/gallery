@testable import CoreAPI
@testable import CoreDB
@testable import CoreDevice
import CoreModel
import CryptoKit
import Foundation
import GalleryPhotos
import Photos
import Synchronization
import Testing

/// What downloads do to the photo library of a simulator (16.6), and that nothing takes a photo out of it (16d).
extension OnePhotoLibrary {
  @Suite(.enabled(if: PHPhotoLibrary.authorizationStatus(for: .readWrite) == .authorized)) struct SavingTests {
    private let adder = PhotoAdder()

    private func bytes(_ key: DeviceKey, _ part: PhotoPart) async throws -> Data {
      let all = Mutex(Data())
      try await SystemPhotoReader().read(key, part, network: false, progress: { _ in }) { piece in all.withLock { $0.append(piece) } }
      return all.withLock { $0 }
    }

    private func photo(_ key: DeviceKey) async throws -> DevicePhoto {
      try #require(try await SystemPhotoLibrary().photos([key]).first)
    }

    @Test func aPhotoIsKeptByteForByteUnderItsName() async throws {
      let file = try Media.jpeg("IMG_1234.JPG")
      #expect(await adder.mayAdd())
      let key = try #require(try await adder.save(.image(file), name: "IMG_1234.JPG"))
      #expect(try await bytes(key, .current) == Data(contentsOf: file))
      let saved = try await photo(key)
      #expect(saved.name == "IMG_1234.JPG" && saved.playbackStyle == .image)
    }

    @Test func aVideoToo() async throws {
      let file = try await Media.video("VID_1.MOV")
      let key = try #require(try await adder.save(.video(file), name: "VID_1.MOV"))
      #expect(try await bytes(key, .current) == Data(contentsOf: file))
      #expect(try await photo(key).type == .video)
    }

    @Test func aPairBecomesALivePhoto() async throws {
      let content = UUID().uuidString
      let image = try Media.jpeg("LIVE.JPG", content: content), video = try await Media.video("moving.mov", content: content)
      let key = try #require(try await adder.save(.livePhoto(image: image, video: video), name: "LIVE.JPG"))
      #expect(try await photo(key).playbackStyle == .livePhoto)
      #expect(try await bytes(key, .current) == Data(contentsOf: image))
      #expect(try await bytes(key, .pairedVideo) == Data(contentsOf: video))
    }

    @Test func twoThatAreNoPairAreRefusedAndLeaveNothing() async throws {
      let before = PHAsset.fetchAssets(with: nil).count
      let image = try Media.jpeg("A.JPG"), video = try await Media.video("moving.mov")
      await #expect(throws: SaveError.refused) { _ = try await adder.save(.livePhoto(image: image, video: video), name: "A.JPG") }
      #expect(PHAsset.fetchAssets(with: nil).count == before)
    }

    @Test func whatIsNoPictureIsRefused() async throws {
      let file = try Media.folder().appendingPathComponent("A.JPG")
      try Data("no picture".utf8).write(to: file)
      await #expect(throws: SaveError.refused) { _ = try await adder.save(.image(file), name: "A.JPG") }
    }

    /// The server's bytes and the library's are the same, so the next plan of the backup knows the photo as the server's.
    @Test func whatWasSavedIsIndexedAndHashedAtOnce() async throws {
      let folder = try Media.folder()
      let db = try await CoreDatabase.open(path: folder.appendingPathComponent("core.sqlite").path)
      let library = SystemPhotoLibrary(), reader = SystemPhotoReader()
      let index = DeviceIndex(
        library, reader, DeviceStore(db), session: LiveValue(.signedOut), foreground: LiveValue(true),
        conditions: HashRules().conditions, freeSpace: freeSpace
      )
      index.start()
      let file = try Media.jpeg("IMG_77.JPG")
      let key = try #require(try await adder.save(.image(file), name: "IMG_77.JPG"))
      #expect(await SavedPhotos(index, library, reader).take([key]) == 1)
      let sha1 = try await db.read { try $0.single("SELECT checksum FROM device_asset WHERE id = ?1", key.localIdentifier) { $0.blob(0) } }
      #expect(sha1 == Data(Insecure.SHA1.hash(data: try Data(contentsOf: file))))
      await index.stop()
      await db.close()
    }

    /// The switch is off: asked directly, PhotoKit is not.
    @Test func theDeleterDeletesNothing() async throws {
      let id = try await Person.photo()
      #expect(try await PhotoDeleter().remove([DeviceKey(id)]).isEmpty)
      #expect(PHAsset.fetchAssets(withLocalIdentifiers: [id], options: nil).count == 1)
    }

    @Test func aPhotoIsHandedOutAsItIsNow() async throws {
      let id = try await Person.photo()
      try await Person.edit(id)
      let url = try Media.folder().appendingPathComponent("out.jpg")
      try await PhotoExport(SystemPhotoReader()).write(DeviceKey(id), video: false, to: url) { _ in }
      #expect(try Data(contentsOf: url) == (try await bytes(DeviceKey(id), .current)))
    }
  }
}
