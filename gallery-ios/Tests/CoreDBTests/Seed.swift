import CoreAPI
import CoreModel
import Foundation
@testable import CoreDB

/// A large library, the same one for every run, of the shape of Android's. Of the assets 70% are the viewer's, 10% a partner's
/// and 20% other members', reached through spaces; 4% are trashed, archived or locked. Photos come in days of very different
/// sizes over 15 years. Of the device photos 80% are uploaded, 1% not hashed yet, half Live Photos, 2% of iCloud shared albums;
/// they are in one and a half albums each besides Recents, and 13% in an excluded one.
struct Seed: Sendable {
  var assets = 200_000
  var device = 50_000
  var albums = 2_000
  var spaces = 50

  let viewer = RemoteId(high: 0x1111_1111_1111_4111, low: 1)
  let partner = RemoteId(high: 0x1111_1111_1111_4111, low: 2)
  let members = (0..<8).map { RemoteId(high: 0x1111_1111_1111_4111, low: 10 + $0) }
  let zone = TimeZone(identifier: "Europe/Berlin")!
  var account: AccountKey { AccountKey(userId: viewer, local: "seed") }
  var session: Session { Session(account: account, generation: 1) }
  static let day: Int64 = 86_400_000

  static func id(_ random: inout SplitMix64) -> RemoteId {
    RemoteId(high: random.next() & ~0xF000 | 0x4000, low: random.next() >> 2 | 1 << 63)
  }

  func fill(_ db: CoreDatabase) async throws {
    var random = SplitMix64(42)
    try await db.write { [self] t in
      try t.startSession(session)
      for user in [viewer, partner] + members { try t.upsert(.user, user, "User", "user@example.com", true, 0, "primary") }
      try t.upsert(.partner, partner, viewer, true)
    }
    let spaceIds = (0..<spaces).map { _ in Self.id(&random) }
    let albumIds = (0..<albums).map { _ in Self.id(&random) }
    let libraries = (0..<4).map { _ in Self.id(&random) }
    try await db.write { [self] t in
      for (i, space) in spaceIds.enumerated() {
        let color = SpaceColor.allCases[i % SpaceColor.allCases.count]
        try t.upsert(.sharedSpace, space, "Space \(i)", nil, "\(color)", viewer, nil, nil, true, false, nil, 0, 0)
        // One space in ten is hidden from the timeline.
        try t.upsert(.sharedSpaceMember, space, viewer, "editor", 0, i % 10 != 9)
        for member in members.prefix(1 + i % 8) { try t.upsert(.sharedSpaceMember, space, member, "viewer", 0, true) }
      }
      for (i, album) in albumIds.enumerated() {
        try t.upsert(.remoteAlbum, album, "Album \(i)", "", 0, 0, nil, true, false, "desc")
        // One album in twenty is linked into a space; every tenth of those the viewer hid.
        if i % 20 == 0 {
          let space = spaceIds[i / 20 % spaces]
          try t.upsert(.sharedSpaceAlbum, album, "Album \(i)", "", nil, 0, 0, true, "desc")
          try t.upsert(.sharedSpaceAlbumLink, space, album, true, nil, nil, 0, 0)
          if i % 200 == 0 { try t.upsert(.sharedSpaceAlbumHidden, space, album, viewer) }
        }
      }
      for (i, library) in libraries.enumerated() {
        try t.upsert(.library, library, "Library \(i)", viewer, 0, 0)
        try t.upsert(.sharedSpaceLibrary, spaceIds[i], library, nil, 0)
      }
    }
    var uploaded: [Uploaded] = []
    var stack: RemoteId?
    let step = 15 * 365 * Self.day / Int64(assets)
    var time = 14_975 * Self.day + 15 * 365 * Self.day
    for first in stride(from: 0, to: assets, by: 5_000) {
      (random, uploaded, stack, time) = try await db.write { [self, random, uploaded, stack, time] t in
        var (random, uploaded, stack, time) = (random, uploaded, stack, time)
        var rows: [RemoteAssetRow] = []
        for i in first..<min(first + 5_000, assets) {
          // Bursts: most photos follow the one before within a minute, some after days.
          time -= random.below(8) == 0 ? Int64(random.below(Int(step) * 15)) : Int64(random.below(60_000))
          let who = random.below(10)
          let owner = who < 7 ? viewer : who < 8 ? partner : random.one(of: members)
          let inLibrary = owner == viewer && i % 50 == 0
          let shot = Self.id(&random)
          if i % 40 == 0 {
            stack = Self.id(&random)
            try t.upsert(.stack, stack, 0, 0, owner, shot)
          } else if i % 40 > 2 {
            stack = nil
          }
          let checksum = random.bytes(20)
          let isLive = i % 5 < 3 && i % 12 != 0
          if owner == viewer, !inLibrary, uploaded.count < device * 8 / 10 { uploaded.append(Uploaded(checksum: checksum, isLive: isLive)) }
          let visibility = switch random.below(100) {
          case 0: "archive"
          case 1: "locked"
          case 2: "hidden"
          default: "timeline"
          }
          var row = RemoteAssetRow(
            id: shot, ownerId: owner, checksum: checksum, name: "IMG_\(i).jpg", type: i % 12 == 0 ? "video" : "image", visibility: visibility,
            createdAt: time, updatedAt: time
          )
          row.uploadedAt = time
          row.localDateTime = time + 3_600_000
          row.deletedAt = random.below(100) == 0 ? time : nil
          row.width = 4000
          row.height = 3000
          row.isFavorite = i % 30 == 0
          // One Live Photo in two hundred came without its video.
          row.livePhotoVideoId = isLive && random.below(200) != 0 ? Self.id(&random) : nil
          row.stackId = owner == viewer && i % 40 <= 2 ? stack : nil
          row.libraryId = inLibrary ? libraries[i / 50 % libraries.count] : nil
          row.thumbHash = random.bytes(25)
          rows.append(row)
        }
        try t.upsertAssets(rows, viewer: viewer, now: time, zone: zone)
        for row in rows {
          let mine = row.ownerId == viewer
          if !mine && row.ownerId != partner || mine && random.below(5) == 0 {
            try t.upsert(.sharedSpaceAsset, spaceIds[random.below(mine ? spaces : spaces * 9 / 10)], row.id)
          }
          if random.below(2) == 0 {
            try t.upsert(.remoteAlbumAsset, random.one(of: albumIds), row.id)
            if random.below(10) == 0 { try t.upsert(.sharedSpaceAlbumAsset, albumIds[random.below(albums / 20) * 20], row.id) }
          }
          try t.upsert(
            .remoteExif, row.id, "Berlin", "Berlin", "Germany", row.createdAt, "", 3000, 4000, "1/100", 2.8, 4_000_000, 35.0, 52.5, 13.4, 100,
            "Make", "Model", "Lens", "1", "Europe/Berlin", nil, nil
          )
        }
        return (random, uploaded, stack, time)
      }
    }
    try await fillDevice(db, uploaded, random)
    try await db.write { [self] in _ = try $0.completeSync(session, now: 0) }
  }

  private struct Uploaded {
    let checksum: Data
    let isLive: Bool
  }

  private func fillDevice(_ db: CoreDatabase, _ uploaded: [Uploaded], _ start: SplitMix64) async throws {
    let now = 20_454 * Self.day
    let smart = [("Live Photos", 60), ("Screenshots", 10), ("Videos", 8), ("Selfies", 8), ("Portraits", 15), ("Favorites", 3)]
    let keys = try await db.write { [self] t in
      try t.putDeviceAlbum(id: "Recents", name: "Recents", kind: .library)
      try t.chooseAlbum(account, "Recents", .selected)
      var keys: [String: Int64] = [:]
      for (name, _) in smart { keys[name] = try t.putDeviceAlbum(id: name, name: name, kind: .smart) }
      for i in 0..<49 { keys["album \(i)"] = try t.putDeviceAlbum(id: "album \(i)", name: "Album \(i)", kind: .user) }
      for i in 0..<4 { keys["shared \(i)"] = try t.putDeviceAlbum(id: "shared \(i)", name: "Shared \(i)", kind: .shared) }
      for name in ["Screenshots", "album 0", "album 1"] { try t.chooseAlbum(account, name, .excluded) }
      for name in ["shared 0", "shared 1", "album 2"] { try t.chooseAlbum(account, name, .selected) }
      return keys
    }
    var random = start
    for first in stride(from: 0, to: device, by: 5_000) {
      random = try await db.write { [self, random] t in
        var random = random
        for i in first..<min(first + 5_000, device) {
          let created = now - Int64(i) * (4 * 365 * Self.day / Int64(device))
          let isShared = i % 50 == 7
          let isVideo = i % 12 == 0
          let isLive = !isVideo && (i < uploaded.count ? uploaded[i].isLive : i % 5 < 3)
          var asset = DevicePhoto(
            key: DeviceKey(UUID(uuid: random.bytes(16).withUnsafeBytes { $0.loadUnaligned(as: uuid_t.self) }).uuidString + "/L0/001"),
            name: "IMG_\(i).HEIC", extension: ".heic", type: isVideo ? .video : .image,
            playbackStyle: isVideo ? .video : isLive ? .livePhoto : .image, isShared: isShared,
            version: DeviceVersion(adjustedAt: i % 10 == 0 ? created : nil, createdAt: created, width: 4000, height: 3000, resourceName: "IMG_\(i).HEIC")
          )
          asset.modifiedAt = created
          let row = try t.putDeviceAsset(asset, zone: zone)
          var inside: Set<Int64> = []
          if isShared {
            inside.insert(keys["shared \(random.below(4))"]!)
          } else {
            for (name, percent) in smart where random.chance(percent) { inside.insert(keys[name]!) }
            if random.chance(40) { inside.insert(keys["album \(random.below(49))"]!) }
            if random.chance(10) { inside.insert(keys["album \(random.below(49))"]!) }
          }
          try t.setAlbums(of: row, to: inside)
          let hash = i < uploaded.count ? uploaded[i].checksum : i % 20 == 0 ? nil : random.bytes(20)
          if let hash { try t.setChecksum(row, asset.version, sha1: hash, paired: isLive ? random.bytes(20) : nil) }
        }
        return random
      }
    }
  }
}
