import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// `prerelease` is the number of a release candidate, which comes before its release.
public struct ServerVersion: Hashable, Codable, Sendable, Comparable, CustomStringConvertible {
  public var major: Int
  public var minor: Int
  public var patch: Int
  public var prerelease: Int?

  public init(_ major: Int, _ minor: Int, _ patch: Int, prerelease: Int? = nil) {
    self.major = major
    self.minor = minor
    self.patch = patch
    self.prerelease = prerelease
  }

  public init?(_ text: String) {
    guard let parts = text.wholeMatch(of: /[vV]?(\d+)\.(\d+)\.(\d+)(?:-[rR][cC]\.(\d+))?(?:[-+].*)?/)?.output,
          let major = Int(parts.1), let minor = Int(parts.2), let patch = Int(parts.3) else { return nil }
    self.init(major, minor, patch, prerelease: parts.4.flatMap { Int($0) })
  }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    major = try box.decode(Int.self, forKey: .major)
    minor = try box.decode(Int.self, forKey: .minor)
    patch = try box.decode(Int.self, forKey: .patch)
    prerelease = box.lenient(Int.self, .prerelease)
  }

  public static func < (a: ServerVersion, b: ServerVersion) -> Bool {
    (a.major, a.minor, a.patch, a.prerelease ?? .max) < (b.major, b.minor, b.patch, b.prerelease ?? .max)
  }

  public var description: String { "\(major).\(minor).\(patch)" + (prerelease.map { "-rc.\($0)" } ?? "") }
}

/// Every field may be missing: older servers and stock Immich lack some. One of another form than ours counts as missing and
/// takes no other with it.
public struct ServerFeatures: Hashable, Codable, Sendable {
  public var passwordLogin: Bool?
  public var oauth: Bool?
  public var trash: Bool?
  public var map: Bool?
  public var smartSearch: Bool?
  public var ocr: Bool?
  /// Absent is not empty: a server that does not declare its types is asked by version.
  public var syncRequestTypes: Set<String>?
  /// That it is said at all is a mark of a Gallery server (`ServerKind`), so one of another form still counts as said.
  public var peopleStatistics: Bool?
  public var localTakenRange: Bool?
  public var searchOptions: Bool?
  public var spatialScene: Bool?
  public var dataSaverVideo: Bool?
  /// `POST /assets/raw`, which the upload extension needs. Absent on older Gallery servers and stock Immich: 9b uploads.
  public var rawUpload: Bool?

  public init(passwordLogin: Bool? = nil, oauth: Bool? = nil, syncRequestTypes: Set<String>? = nil, peopleStatistics: Bool? = nil) {
    self.passwordLogin = passwordLogin
    self.oauth = oauth
    self.syncRequestTypes = syncRequestTypes
    self.peopleStatistics = peopleStatistics
  }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    passwordLogin = box.lenient(Bool.self, .passwordLogin)
    oauth = box.lenient(Bool.self, .oauth)
    trash = box.lenient(Bool.self, .trash)
    map = box.lenient(Bool.self, .map)
    smartSearch = box.lenient(Bool.self, .smartSearch)
    ocr = box.lenient(Bool.self, .ocr)
    syncRequestTypes = box.lenient(Set<String>.self, .syncRequestTypes).map { Set($0.filter { $0.utf8.count <= 100 }.sorted().prefix(500)) }
    peopleStatistics = box.contains(.peopleStatistics) ? box.lenient(Bool.self, .peopleStatistics) ?? false : nil
    localTakenRange = box.lenient(Bool.self, .localTakenRange)
    searchOptions = box.lenient(Bool.self, .searchOptions)
    spatialScene = box.lenient(Bool.self, .spatialScene)
    dataSaverVideo = box.lenient(Bool.self, .dataSaverVideo)
    rawUpload = box.lenient(Bool.self, .rawUpload)
  }
}

public struct ServerConfig: Hashable, Codable, Sendable {
  public var oauthButtonText: String?
  public var loginPageMessage: String?
  public var trashDays: Int?
  public var externalDomain: String?
  public var mapDarkStyleUrl: String?
  public var mapLightStyleUrl: String?
  public var minFaces: Int?

  public init(oauthButtonText: String? = nil, loginPageMessage: String? = nil) {
    self.oauthButtonText = oauthButtonText
    self.loginPageMessage = loginPageMessage
  }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    // It is kept, with the form and in the cache, so it has a size.
    func text(_ key: CodingKeys, _ limit: Int = 2_000) -> String? { box.lenient(String.self, key).map { String($0.unicodeScalars.prefix(limit)) } }
    oauthButtonText = text(.oauthButtonText)
    loginPageMessage = text(.loginPageMessage, 16_000)
    trashDays = box.lenient(Int.self, .trashDays)
    externalDomain = text(.externalDomain)
    mapDarkStyleUrl = text(.mapDarkStyleUrl)
    mapLightStyleUrl = text(.mapLightStyleUrl)
    minFaces = box.lenient(Int.self, .minFaces)
  }
}

extension ServerConfig {
  /// As screens may show them.
  public var shownOAuthButton: String? { oauthButtonText.map { ServerText.line($0) } }
  public var shownLoginMessage: String? { loginPageMessage.map { ServerText.clean($0, limit: 2000, keeps: 2) } }
}

extension KeyedDecodingContainer {
  func lenient<T: Decodable>(_ type: T.Type, _ key: Key) -> T? { (try? decodeIfPresent(type, forKey: key)) ?? nil }
}

/// What a server says about itself. A part that could not be read is nil, which is not the same as "no".
public struct ServerFacts: Hashable, Codable, Sendable {
  public var version: ServerVersion?
  public var features: ServerFeatures?
  public var config: ServerConfig?
  /// Immich's `featureLevel`, said with the version: nil where it is not said (before Immich 4, and in what was kept before the app
  /// read it), which counts as 0.
  public var featureLevel: Int?

  public init(version: ServerVersion? = nil, features: ServerFeatures? = nil, config: ServerConfig? = nil, featureLevel: Int? = nil) {
    self.version = version
    self.features = features
    self.config = config
    self.featureLevel = featureLevel
  }

  public var isComplete: Bool { version != nil && features != nil && config != nil }

  /// Keeps what was known where `newer` could not be read. The level goes with the version it was said with.
  public func updated(by newer: ServerFacts) -> ServerFacts {
    ServerFacts(
      version: newer.version ?? version, features: newer.features ?? features, config: newer.config ?? config,
      featureLevel: newer.version != nil ? newer.featureLevel : featureLevel
    )
  }

  public var kind: ServerKind {
    ServerKind(featuresRead: features != nil, declaredSyncTypes: features?.syncRequestTypes, peopleStatistics: features?.peopleStatistics)
  }

  public var capabilities: Capabilities {
    guard let features, let version else { return .unknown }
    let isGallery = kind == .gallery
    /// Declared, or undeclared by a Gallery from `release` on.
    func syncs(_ type: String, from release: ServerVersion) -> Bool {
      features.syncRequestTypes?.contains(type) ?? (isGallery && version >= release)
    }
    var available: Set<Capability> = [.memories]
    if features.trash == true { available.insert(.trash) }
    if features.map == true { available.insert(.map) }
    if features.smartSearch == true { available.insert(.smartSearch) }
    if features.syncRequestTypes != nil { available.insert(.declaredSyncTypes) }
    // The endpoint and the stream came together.
    if features.syncRequestTypes?.contains("AssetFavoritesV1") == true { available.insert(.viewerFavorites) }
    if version >= ServerVersion(2, 6, 2) { available.insert(.albumEditors) }
    // The PIN and the session's elevation came together; an older server answers neither.
    if version >= ServerVersion(1, 133, 0) { available.insert(.lockedFolder) }
    // As the sync asks for them (`requestTypes`): 5.0.0 has no spaces.
    if syncs("SharedSpacesV1", from: ServerVersion(5, 0, 1)) { available.insert(.sharedSpaces) }
    if syncs("SharedSpaceAlbumsV1", from: ServerVersion(5, 2, 0)) { available.insert(.spaceAlbums) }
    if syncs("SharedSpaceAlbumHiddensV1", from: ServerVersion(5, 6, 0)) { available.insert(.spaceAlbumHiding) }
    // Only a server that declares the folders has them: 5.1 takes the calls' neighbours and answers 404 to these.
    if features.syncRequestTypes?.contains("SharedSpaceAlbumFoldersV1") == true { available.insert(.spaceAlbumFolders) }
    // By the level alone, as the sync asks for `AlbumsV3` (`SyncRequests.swift`) and the Flutter app offers it
    // (`supportsAlbumPinning`): a Gallery server's level is Immich's.
    if (featureLevel ?? 0) >= DTO.ServerFeatureLevel.albumPinning.rawValue { available.insert(.albumPinning) }
    return Capabilities(available, loaded: true)
  }

  /// Each part on its own: one that fails takes nothing with it.
  static func load(_ transport: any HTTPTransport) async -> ServerFacts {
    async let version = read("version", transport)
    async let features = read("features", transport)
    async let config = read("config", transport)
    let said = await version, parsed = decode(ServerVersion.self, said)
    return await ServerFacts(
      version: parsed, features: decode(ServerFeatures.self, features), config: decode(ServerConfig.self, config),
      featureLevel: parsed == nil ? nil : decode(Level.self, said)?.featureLevel
    )
  }

  /// The level beside the version; one of another form is not said.
  struct Level: Decodable {
    var featureLevel: Int?
    init(from decoder: any Decoder) throws { featureLevel = try decoder.container(keyedBy: CodingKeys.self).lenient(Int.self, .featureLevel) }
    enum CodingKeys: CodingKey { case featureLevel }
  }

  private static func read(_ what: String, _ transport: any HTTPTransport) async -> Data? {
    try? await transport.execute(ApiRequest(method: "GET", path: ["server", what]))
  }

  private static func decode<T: Decodable>(_: T.Type, _ data: Data?) -> T? { data.flatMap { try? JSONDecoder().decode(T.self, from: $0) } }
}

/// The Gallery version this app speaks, and the Immich one it is based on.
public struct SpokenVersions: Hashable, Sendable {
  public let gallery: ServerVersion
  public let immich: ServerVersion

  public init(gallery: ServerVersion, immich: ServerVersion) {
    self.gallery = gallery
    self.immich = immich
  }
}

/// Warned about, never enforced (`version_compatibility.dart`).
public enum VersionMismatch: Sendable {
  case appTooOld, serverTooOld

  /// Gallery and Immich number on their own. A server of which only the version could be read is compared with neither.
  public init?(server: ServerFacts, speaks: SpokenVersions) {
    guard let version = server.version, server.kind != .unknown else { return nil }
    self.init(server: version, app: server.kind == .gallery ? speaks.gallery : speaks.immich)
  }

  init?(server: ServerVersion, app: ServerVersion) {
    if app.major < server.major { self = .appTooOld } else if app.major > server.major + 1 { self = .serverTooOld } else { return nil }
  }
}
