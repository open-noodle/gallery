import CoreAPI
import CoreDevice
import ShareHandOver
import Testing

/// The upload extension picks a photo's file as the app's hasher does (9c), where the library does not say which is current:
/// every set of up to three of the kinds involved, in every order.
struct JobResourcesTests {
  private static let pairs: [(ResourceKind, JobResourceKind)] = [
    (.photo, .photo), (.video, .video), (.alternatePhoto, .alternatePhoto), (.fullSizePhoto, .fullSizePhoto),
    (.fullSizeVideo, .fullSizeVideo), (.pairedVideo, .pairedVideo), (.fullSizePairedVideo, .fullSizePairedVideo),
    (.adjustmentData, .other),
  ]

  private static let names = ["IMG_0001.HEIC", "FullSizeRender.jpg", "", "IMG_0002", "IMG_0003.MOV"]

  private static func lists() -> [[Int]] {
    var out: [[Int]] = [[]]
    for length in 1...3 {
      var next: [[Int]] = [[]]
      for _ in 0..<length { next = next.flatMap { list in pairs.indices.map { list + [$0] } } }
      out += next
    }
    return out
  }

  @Test func theSameFileAsTheHasher() {
    var compared = 0
    for list in Self.lists() {
      let facts = list.map { ResourceFacts(kind: Self.pairs[$0].0, name: "\($0)", isCurrent: nil) }
      let kinds = list.map { Self.pairs[$0].1 }
      for type in [DeviceAssetType.image, .video] {
        #expect(JobResources.current(kinds, type) == Resources.current(facts, type), "\(list) \(type)")
        compared += 1
      }
      #expect(JobResources.pairedVideo(kinds) == Resources.pairedVideo(facts), "\(list)")
      let named = list.enumerated().map { ResourceFacts(kind: Self.pairs[$1].0, name: Self.names[$0 % Self.names.count], isCurrent: nil) }
      for type in [DeviceAssetType.image, .video] {
        #expect(JobResources.name(kinds, named.map(\.name), type) == Resources.name(named, type, listed: nil), "\(list) \(type)")
      }
    }
    #expect(compared > 1000)
  }
}
