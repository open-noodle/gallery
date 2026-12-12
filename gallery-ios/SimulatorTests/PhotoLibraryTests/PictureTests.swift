import CoreModel
import Foundation
import GalleryPhotos
import Photos
import Testing

/// Pictures of the photo library as the grid asks for them.
extension OnePhotoLibrary {
  @Suite(.enabled(if: PHPhotoLibrary.authorizationStatus(for: .readWrite) == .authorized)) struct PictureTests {
    private let pictures = SystemPhotoPictures()

    @Test func theShorterSideIsWhatWasAskedForAndNeverMoreThanThePhotoHas() async throws {
      let id = try await Person.photo()
      let small = try await pictures.picture(DeviceKey(id), version: 1, side: 120, network: false)
      #expect(min(small.image.width, small.image.height) >= 120 && !small.isStandIn)
      #expect(small.image.width > small.image.height, "the whole of it, 320 by 240")
      let large = try await pictures.picture(DeviceKey(id), version: 1, side: 4_000, network: false)
      #expect(large.image.width == 320 && large.image.height == 240)
    }

    @Test func aVideoHasAPosterAndAnAnimatedImageItsFirstFrame() async throws {
      let video = try await Person.add([(.video, try await Media.video())]), gif = try await Person.add([(.photo, try Media.gif())])
      for id in [video, gif] {
        #expect(try await pictures.picture(DeviceKey(id), version: nil, side: 100, network: false).image.width > 0)
      }
    }

    @Test func anEditShowsTheEdit() async throws {
      let id = try await Person.photo()
      let before = try await pictures.picture(DeviceKey(id), version: 1, side: 50, network: false).image
      try await Person.edit(id)
      let after = try await pictures.picture(DeviceKey(id), version: 2, side: 50, network: false).image
      #expect(before.dataProvider?.data != after.dataProvider?.data)
    }

    @Test func onePhotoThatIsNotThereIsGone() async throws {
      await #expect(throws: SystemPhotoPictures.Failure.gone) {
        try await pictures.picture(DeviceKey("no such photo"), version: nil, side: 100, network: false)
      }
    }

    @Test(.timeLimit(.minutes(2))) func whoIsCancelledIsAnsweredOnce() async throws {
      let id = try await Person.photo()
      for i in 0..<60 {
        let task = Task { try await pictures.picture(DeviceKey(id), version: 1, side: 100, network: false) }
        if i % 3 == 0 { await Task.yield() }
        if i % 3 == 1 { try await Task.sleep(for: .milliseconds(1)) }
        task.cancel()
        _ = await task.result
      }
      #expect(try await pictures.picture(DeviceKey(id), version: 1, side: 100, network: false).image.width > 0)
    }

    @Test(.timeLimit(.minutes(2))) func aScreenfulAtOnceAllCome() async throws {
      let ids = try await [Person.photo(), Person.photo(), Person.photo()]
      try await withThrowingTaskGroup(of: Int.self) { group in
        for i in 0..<60 {
          group.addTask { try await pictures.picture(DeviceKey(ids[i % 3]), version: 1, side: 64 + i, network: false).image.width }
        }
        for try await width in group { #expect(width > 0) }
      }
    }
  }
}
