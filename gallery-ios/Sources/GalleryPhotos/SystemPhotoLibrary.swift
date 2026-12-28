import CoreAPI
import CoreDevice
import CoreModel
import Foundation
import Photos
import PhotosUI

/// The photo library of the device. Only reads; what PhotoKit does on the calling thread runs on a thread of its own.
public actor SystemPhotoLibrary: PhotoLibrary {
  private let queue = DispatchSerialQueue(label: "de.opennoodle.gallery.photos", qos: .utility)
  public nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }

  /// Photos recovered by a repair, which the system lists apart and the Flutter app leaves out. The headers have no name for it.
  private static let recoveredAlbum = 1_000_000_219

  public init() {}

  // Access

  public nonisolated func access() -> PhotoAccess { Self.access(PHPhotoLibrary.authorizationStatus(for: .readWrite)) }

  public nonisolated func requestAccess() async -> PhotoAccess {
    Self.access(await PHPhotoLibrary.requestAuthorization(for: .readWrite))
  }

  private static func access(_ status: PHAuthorizationStatus) -> PhotoAccess {
    switch status {
    case .notDetermined: .notAsked
    case .restricted: .restricted
    case .authorized: .full
    case .limited: .limited
    case .denied: .denied
    @unknown default: .denied
    }
  }

  @MainActor public func pickMore() async {
    #if os(iOS)
      guard let top = Self.topController() else { return }
      _ = await PHPhotoLibrary.shared().presentLimitedLibraryPicker(from: top)
    #endif
  }

  #if os(iOS)
    @MainActor private static func topController() -> UIViewController? {
      let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
      let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
      var top = scene?.keyWindow?.rootViewController
      while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
      return top
    }
  #endif

  // Changes

  public nonisolated func changes() -> AsyncStream<Void> {
    AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
      let observer = Observer { continuation.yield() }
      let library = PHPhotoLibrary.shared()
      library.register(observer as any PHPhotoLibraryChangeObserver)
      library.register(observer as any PHPhotoLibraryAvailabilityObserver)
      // Not inside of a cancellation, which holds a lock that waking the task needs, with one of PhotoKit's held meanwhile.
      continuation.onTermination = { _ in
        Task.detached {
          library.unregisterChangeObserver(observer)
          library.unregisterAvailabilityObserver(observer)
        }
      }
    }
  }

  private final class Observer: NSObject, PHPhotoLibraryChangeObserver, PHPhotoLibraryAvailabilityObserver, Sendable {
    private let onChange: @Sendable () -> Void

    init(_ onChange: @escaping @Sendable () -> Void) { self.onChange = onChange }

    func photoLibraryDidChange(_: PHChange) { onChange() }
    func photoLibraryDidBecomeUnavailable(_: PHPhotoLibrary) { onChange() }
  }

  public func token() throws -> Data {
    try reading { try NSKeyedArchiver.archivedData(withRootObject: PHPhotoLibrary.shared().currentChangeToken, requiringSecureCoding: true) }
  }

  public func changes(since token: Data) throws -> LibraryChanges? {
    guard let token = try? NSKeyedUnarchiver.unarchivedObject(ofClass: PHPersistentChangeToken.self, from: token) else { return nil }
    return try reading {
      if token == PHPhotoLibrary.shared().currentChangeToken { return LibraryChanges() }
      var changes = LibraryChanges()
      do {
        for change in try PHPhotoLibrary.shared().fetchPersistentChanges(since: token) {
          try Task.checkCancellation()
          let photos = try change.changeDetails(for: .asset)
          for ids in [photos.insertedLocalIdentifiers, photos.updatedLocalIdentifiers, photos.deletedLocalIdentifiers] {
            for id in ids { changes.touched.insert(DeviceKey(id)) }
          }
          let albums = try change.changeDetails(for: .assetCollection)
          changes.albums.formUnion(albums.insertedLocalIdentifiers)
          changes.albums.formUnion(albums.updatedLocalIdentifiers)
        }
      } catch let error as PHPhotosError where Self.isForgotten(error) {
        return nil
      }
      // What the cover of a burst is told of goes for every frame: which albums it is in, and that it is the cover.
      try each(PHAsset.named(changes.touched.map(\.localIdentifier), Self.options())) { asset in
        for frame in Self.frames(under: asset) { changes.touched.insert(frame.key) }
      }
      return changes
    }
  }

  /// The history does not reach back so far, or has a hole.
  private static func isForgotten(_ error: PHPhotosError) -> Bool {
    error.code == .persistentChangeTokenExpired || error.code == .persistentChangeDetailsUnavailable
  }

  // Photos

  public func list() throws -> [LibraryEntry] {
    try reading {
      let options = Self.options()
      options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
      return try entries(PHAsset.fetchAssets(with: options)) { !$0.sourceType.contains(.typeCloudShared) }
    }
  }

  public func photos(_ keys: [DeviceKey]) throws -> [DevicePhoto] {
    try reading {
      var found: [DeviceKey: DevicePhoto] = [:]
      let assets = PHAsset.named(keys.map(\.localIdentifier), Self.options())
      try each(assets) { asset in
        if asset.isHidden { return }
        // The files of a photo are loaded one photo at a time, and what that leaves behind with them.
        autoreleasepool { found[asset.key] = asset.photo(PhotoResources(asset)) }
      }
      return keys.compactMap { found[$0] }
    }
  }

  public func frames(ofBurst id: String) throws -> [DeviceKey] {
    let options = Self.options()
    options.includeHiddenAssets = true
    return try reading {
      var frames: [DeviceKey] = []
      try each(PHAsset.fetchAssets(withBurstIdentifier: id, options: options)) { frames.append($0.key) }
      return frames
    }
  }

  /// The frames that are where the cover `asset` is; none under any other photo. PhotoKit lists only the cover in an album,
  /// whatever it is asked for. Picked frames too, or choosing an album would back up the others and leave them out.
  private static func frames(under asset: PHAsset) -> [PHAsset] {
    guard asset.representsBurst, let burst = asset.burstIdentifier else { return [] }
    let frames = PHAsset.fetchAssets(withBurstIdentifier: burst, options: options())
    return frames.objects(at: IndexSet(integersIn: 0..<frames.count)).filter { !$0.representsBurst }
  }

  public func albums() throws -> [LibraryAlbum] {
    try reading {
      var albums: [LibraryAlbum] = []
      for type in [PHAssetCollectionType.album, .smartAlbum] {
        let found = PHAssetCollection.fetchAssetCollections(with: type, subtype: .any, options: nil)
        found.enumerateObjects { album, _, _ in
          guard let kind = Self.kind(album) else { return }
          albums.append(LibraryAlbum(id: album.localIdentifier, name: album.localizedTitle ?? album.localIdentifier, kind: kind))
        }
      }
      return albums.sorted { $0.id < $1.id }
    }
  }

  /// Nil for albums that take no part.
  private static func kind(_ album: PHAssetCollection) -> DeviceAlbumKind? {
    switch album.assetCollectionSubtype {
    case .smartAlbumUserLibrary: .library
    case .albumCloudShared, .albumMyPhotoStream: .shared
    case .smartAlbumAllHidden: nil
    case let subtype where subtype.rawValue == recoveredAlbum: nil
    default: album.assetCollectionType == .smartAlbum ? .smart : .user
    }
  }

  public func entries(of album: String) throws -> [LibraryEntry] {
    try reading { try fetch(album, Self.options()).map { try entries($0) { _ in true } } ?? [] }
  }

  public func members(of album: String) throws -> [DeviceKey] {
    try reading {
      var members = Set<DeviceKey>()
      if let assets = fetch(album, Self.options()) {
        try each(assets) { asset in
          members.insert(asset.key)
          for frame in Self.frames(under: asset) { members.insert(frame.key) }
        }
      }
      return Array(members)
    }
  }

  public func members(of album: String, among keys: [DeviceKey]) throws -> [DeviceKey] {
    try reading {
      let wanted = Set(keys), asked = try withCovers(keys)
      var members = Set<DeviceKey>()
      for start in stride(from: 0, to: asked.count, by: 500) {
        let options = Self.options()
        options.predicate = NSPredicate(format: "localIdentifier IN %@", Array(asked[start..<min(start + 500, asked.count)]))
        guard let assets = fetch(album, options) else { continue }
        try each(assets) { asset in
          members.insert(asset.key)
          for frame in Self.frames(under: asset) { members.insert(frame.key) }
        }
      }
      return Array(members.intersection(wanted))
    }
  }

  /// With the cover of every burst that one of them is a frame of.
  private func withCovers(_ keys: [DeviceKey]) throws -> [String] {
    var ids = Set(keys.map(\.localIdentifier)), bursts = Set<String>()
    try each(PHAsset.named(Array(ids), Self.options())) { asset in
      if let burst = asset.burst, burst.role != .cover { bursts.insert(burst.id) }
    }
    for burst in bursts {
      try each(PHAsset.fetchAssets(withBurstIdentifier: burst, options: Self.options())) { asset in
        if asset.representsBurst { ids.insert(asset.localIdentifier) }
      }
    }
    return Array(ids)
  }

  private func fetch(_ album: String, _ options: PHFetchOptions) -> PHFetchResult<PHAsset>? {
    let found = PHAssetCollection.fetchAssetCollections(withLocalIdentifiers: [album], options: nil)
    return found.firstObject.map { PHAsset.fetchAssets(in: $0, options: options) }
  }

  private static func options() -> PHFetchOptions {
    let options = PHFetchOptions()
    options.includeHiddenAssets = false
    options.includeAllBurstAssets = true
    return options
  }

  private func entries(_ assets: PHFetchResult<PHAsset>, where isWanted: (PHAsset) -> Bool) throws -> [LibraryEntry] {
    var entries: [LibraryEntry] = []
    entries.reserveCapacity(assets.count)
    try each(assets) { if $0.type != nil, isWanted($0) { entries.append(LibraryEntry(key: $0.key, look: $0.look)) } }
    return entries
  }

  private func each(_ assets: PHFetchResult<PHAsset>, _ body: (PHAsset) -> Void) throws {
    for i in 0..<assets.count {
      if i % 512 == 0 { try Task.checkCancellation() }
      autoreleasepool { body(assets.object(at: i)) }
    }
  }

  /// PhotoKit answers with nothing when the library cannot be read, so it is asked whether it could.
  private func reading<T>(_ body: () throws -> T) throws -> T {
    let result = try body()
    if let reason = PHPhotoLibrary.shared().unavailabilityReason { throw LibraryUnavailable("\(reason)") }
    return result
  }

  // iCloud

  public func cloudIds(_ keys: [DeviceKey]) throws -> [DeviceKey: CloudId] {
    try reading {
      let found = PHPhotoLibrary.shared().cloudIdentifierMappings(forLocalIdentifiers: keys.map(\.localIdentifier))
      return Dictionary(uniqueKeysWithValues: found.map { key, result in (DeviceKey(key), Self.cloudId(result)) })
    }
  }

  static func cloudId(_ result: Result<PHCloudIdentifier, any Error>) -> CloudId {
    switch result {
    // A whole one is "GUID:ID:HASH". The library answers "GUID:ID:" until it knows the rest.
    case let .success(id): id.stringValue.hasSuffix(":") ? .incomplete : .known(id.stringValue)
    case .failure: .none
    }
  }
}
