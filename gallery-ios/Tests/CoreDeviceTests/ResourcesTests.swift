import CoreAPI
import Foundation
import Testing
@testable import CoreDevice

/// Which file of a photo is hashed and uploaded, as the Flutter app chooses it (PHAssetExtensions.swift).
struct ResourcesTests {
  private func file(_ kind: ResourceKind, _ name: String = "", current: Bool? = nil, raw: Bool = false) -> ResourceFacts {
    ResourceFacts(kind: kind, name: name, isCurrent: current, isRaw: raw)
  }

  private func current(_ type: DeviceAssetType, _ files: ResourceFacts...) -> ResourceKind? {
    Resources.current(files, type).map { files[$0].kind }
  }

  @Test func theOnlyOneOfItsKind() {
    #expect(current(.image, file(.photo)) == .photo)
    #expect(current(.image, file(.adjustmentData), file(.alternatePhoto), file(.pairedVideo, current: true)) == .alternatePhoto)
    #expect(current(.video, file(.video), file(.adjustmentData)) == .video)
    #expect(current(.video, file(.fullSizePairedVideo)) == .fullSizePairedVideo)
    #expect(current(.image, file(.video)) == nil)
    #expect(current(.image, file(.photoProxy), file(.adjustmentBasePhoto)) == nil)
    #expect(current(.image) == nil)
  }

  @Test func theOneTheLibraryCallsCurrentThenTheEditThenTheOriginal() {
    #expect(current(.image, file(.photo, current: false), file(.fullSizePhoto, current: true)) == .fullSizePhoto)
    #expect(current(.image, file(.photo, current: true), file(.alternatePhoto, current: false)) == .photo)
    #expect(current(.image, file(.photo, current: true), file(.fullSizePhoto, current: false)) == .photo)
    #expect(current(.image, file(.photo), file(.fullSizePhoto)) == .fullSizePhoto)
    #expect(current(.video, file(.video), file(.fullSizeVideo)) == .fullSizeVideo)
    // Today's app gives up on this one.
    #expect(current(.image, file(.alternatePhoto), file(.photo)) == .photo)
    // The edit's data is current too, and is no photo.
    #expect(current(.image, file(.photo, current: false), file(.adjustmentData, current: true), file(.fullSizePhoto, current: true)) == .fullSizePhoto)
  }

  @Test func theVideoOfALivePhoto() {
    let files = [file(.photo), file(.pairedVideo, "a"), file(.fullSizePairedVideo, "b"), file(.adjustmentBasePairedVideo)]
    #expect(Resources.pairedVideo(files) == 2)
    #expect(Resources.pairedVideo(Array(files[0...1])) == 1)
    #expect(Resources.pairedVideo([files[0], files[3]]) == nil)
  }

  @Test func whatIsNeverUploaded() {
    #expect(Resources.others([file(.photo)], .image) == [])
    #expect(Resources.others([file(.photo, current: false), file(.fullSizePhoto, current: true)], .image) == .original)
    #expect(Resources.others([file(.video, current: false), file(.fullSizeVideo, current: true)], .video) == .original)
    #expect(Resources.others([file(.photo, current: true), file(.alternatePhoto, current: false, raw: true)], .image) == .raw)
    #expect(Resources.others([file(.photo, current: true, raw: true)], .image) == [])
    #expect(
      Resources.others([file(.photo, current: false), file(.alternatePhoto, raw: true), file(.fullSizePhoto, current: true)], .image)
        == [.original, .raw]
    )
    #expect(Resources.others([file(.photo, current: true), file(.pairedVideo, current: true)], .image) == [])
  }

  @Test func theNameIsTheOriginalsWithTheExtensionOfWhatIsSent() {
    func name(_ type: DeviceAssetType, listed: String? = nil, _ files: ResourceFacts...) -> String? {
      Resources.name(files, type, listed: listed)
    }
    #expect(name(.image, listed: "IMG_0007.HEIC", file(.photo, "holiday.heic")) == "holiday.heic")
    let edit = file(.fullSizePhoto, "FullSizeRender.jpeg", current: true)
    #expect(name(.image, listed: "IMG_0007.HEIC", file(.photo, "IMG_1.HEIC", current: false), edit) == "IMG_1.jpeg")
    #expect(name(.video, file(.video, "a.b.mp4", current: false), file(.fullSizeVideo, "FullSizeRender.mov", current: true)) == "a.b.mov")
    // Some apps save photos without an extension.
    #expect(name(.image, listed: "IMG_0007.JPG", file(.photo, "dji_fly")) == "dji_fly.JPG")
    #expect(name(.image, listed: "IMG_0007.JPG", file(.photo, "")) == "IMG_0007.JPG")
    #expect(name(.image, file(.photo, "nothing")) == "nothing")
    #expect(name(.image, file(.photo, ".hidden")) == ".hidden")
    #expect(name(.image, file(.alternatePhoto, "raw.dng")) == "raw.dng")
    #expect(name(.image) == nil)
  }

  @Test func extensions() {
    #expect(["a.JPG", "a.b.Mov", "a", ".a", "a.", ""].map(Resources.extension) == [".jpg", ".mov", "", "", "", ""])
  }

  /// The Flutter app sends whole seconds, rounded down, and the server's are compared with those.
  @Test func secondsStayTheSecondsTheFlutterAppSends() {
    for value in [1_796_144_858.5292659, 1_796_144_858.9999, 1_796_144_858.0, 0.0004, 1_000_000_000.25, 978_307_200.001] {
      #expect(milliseconds(Date(timeIntervalSince1970: value)) / 1000 == Int64(Date(timeIntervalSince1970: value).timeIntervalSince1970), "\(value)")
    }
    for whole in [1_796_144_858_001, 1_796_144_858_999, 1_000_000_000_250] as [Int64] {
      #expect(milliseconds(Date(timeIntervalSince1970: Double(whole) / 1000)) == whole)
    }
  }
}
