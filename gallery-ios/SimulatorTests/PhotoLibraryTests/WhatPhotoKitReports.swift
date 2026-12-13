import CoreAPI
import CoreDevice
import CoreLocation
import CoreModel
import Foundation
@testable import GalleryPhotos
import Photos
import Testing

/// What PhotoKit reports for a same-second edit, a revert and a favorite, on a simulator. The device index's version of a
/// photo rests on these; a device has to confirm them.
extension OnePhotoLibrary {
  struct WhatPhotoKitReports {
    let library = SystemPhotoLibrary()

    func photo(_ id: String) async throws -> DevicePhoto { try #require(try await library.photos([DeviceKey(id)]).first) }

    @Test func aNewPhotoHasNoAdjustment() async throws {
      let photo = try await photo(Person.photo("holiday.JPG"))
      #expect(photo.version.adjustedAt == nil)
      #expect(photo.name == "holiday.JPG" && photo.extension == ".jpg" && photo.version.resourceName == "holiday.JPG")
      #expect(photo.otherParts == [] && photo.type == .image && photo.playbackStyle == .image && !photo.isShared)
      #expect(photo.version.width == 320 && photo.version.height == 240 && photo.durationMs == nil)
    }

    @Test func aFavoriteMovesTheModificationDateAndNotTheVersion() async throws {
      let id = try await Person.photo()
      let before = try await photo(id)
      try await Person.favorite(id)
      let after = try await photo(id)
      #expect(after.version == before.version)
      #expect(after.modifiedAt != before.modifiedAt && after.isFavorite)
    }

    @Test func anotherPlaceMovesTheModificationDateAndNotTheVersion() async throws {
      let id = try await Person.photo()
      let before = try await photo(id)
      try await Person.move(id, to: CLLocation(latitude: 52.5, longitude: 13.25))
      let after = try await photo(id)
      #expect(after.version == before.version)
      #expect(after.modifiedAt != before.modifiedAt && after.latitude == 52.5 && after.longitude == 13.25)
    }

    @Test func anotherDateIsAnotherVersion() async throws {
      let id = try await Person.photo()
      let before = try await photo(id)
      try await Person.redate(id, Date(timeIntervalSince1970: 1_000_000_000.25))
      let after = try await photo(id)
      #expect(after.version != before.version && after.version.createdAt == 1_000_000_000_250)
    }

    @Test func anEditIsAnotherVersionAndKeepsTheName() async throws {
      let id = try await Person.photo("holiday.JPG")
      try await Person.edit(id)
      let photo = try await photo(id)
      #expect(photo.version.adjustedAt != nil && photo.version.resourceName.hasPrefix("FullSizeRender"))
      #expect(photo.name == "holiday.jpeg" && photo.otherParts == .original)
    }

    /// The adjustment time is not cut to seconds, so two edits within one second are two versions. The Flutter app cuts it.
    @Test func twoEditsWithinASecondAreTwoVersions() async throws {
      let id = try await Person.photo()
      var versions: [DeviceVersion] = []
      for _ in 0..<4 {
        try await Person.edit(id)
        versions.append(try await photo(id).version)
      }
      #expect(Set(versions).count == 4)
      let seconds = Set(versions.compactMap { $0.adjustedAt.map { $0 / 1000 } })
      print("S7 four edits in \(seconds.count) different seconds: \(versions.compactMap(\.adjustedAt))")
    }

    /// Not back to none: the time of the revert.
    @Test func aRevertIsAnotherVersionWithTheOriginalsFile() async throws {
      let id = try await Person.photo("holiday.JPG")
      let new = try await photo(id).version
      try await Person.edit(id)
      let edited = try await photo(id).version
      try await Person.revert(id)
      let reverted = try await photo(id)
      #expect(reverted.version != edited && reverted.version != new)
      #expect(reverted.version.adjustedAt != nil && reverted.version.resourceName == "holiday.JPG")
      #expect(reverted.name == "holiday.JPG" && reverted.otherParts == [])
    }

    @Test func aLivePhotoAVideoAndAGif() async throws {
      let live = try await photo(Person.livePhoto())
      #expect(live.playbackStyle == .livePhoto && live.type == .image && live.name == "LIVE.JPG")
      let video = try await photo(Person.add([(.video, Media.video("clip.MOV"))]))
      #expect(video.type == .video && video.playbackStyle == .video && video.durationMs == 1000 && video.extension == ".mov")
      let gif = try await photo(Person.add([(.photo, Media.gif())]))
      #expect(gif.playbackStyle == .imageAnimated)
    }

    @Test func theKeysThatAreNotInTheHeadersAreStillThere() async throws {
      let id = try await Person.photo()
      let asset = Person.asset(id)
      #expect(Undocumented.name(of: asset)?.hasPrefix("IMG_") == true)
      #expect(Undocumented.isCurrent(PHAssetResource.assetResources(for: asset)[0]) == true)
    }

    @Test func aCloudIdThatIsHalfOfOneIsIncomplete() {
      #expect(SystemPhotoLibrary.cloudId(.success(PHCloudIdentifier(stringValue: "a:b:c"))) == .known("a:b:c"))
      #expect(SystemPhotoLibrary.cloudId(.success(PHCloudIdentifier(stringValue: "a:b:"))) == .incomplete)
      #expect(SystemPhotoLibrary.cloudId(.failure(PHPhotosError(.identifierNotFound))) == .none)
    }
  }
}

/// One after the other: they share one photo library.
@Suite(.serialized) struct OnePhotoLibrary {}
