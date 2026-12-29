import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// Every server call of people, in the server's words. Lists are decoded by hand: stock Immich and older Gallery servers
/// leave out fields the generated types require, and a list must not fail for them.
public struct PeopleCalls: PeopleServer {
  /// What one page asks for, and how many pages are read at most: a server that never says the last page was is not followed
  /// for ever (`person.dart`).
  static let pageSize = 1000
  static let mostPages = 100
  static let spacePage = 100
  /// The web's picker reads as many.
  static let facePage = 50
  /// As the web asks for those who have a name already.
  static let namesakes = 20
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  public func everybody(_ filter: PeopleFilter) async throws -> [Person] {
    var people: [Person] = []
    for page in 1...Self.mostPages {
      var query: [(String, [String])] = [
        ("withSharedSpaces", ["true"]), ("withHidden", ["false"]), ("page", [String(page)]), ("size", [String(Self.pageSize)]),
      ]
      if let type = filter.wire { query.append(("type", [type])) }
      let answer: WirePeople = try await caller.fetch(ApiRequest(method: "GET", path: ["people"], query: query))
      people += answer.people.filter { $0.isHidden != true }.compactMap { $0.person() }
      if answer.hasNextPage != true || answer.people.isEmpty { break }
    }
    return people
  }

  /// A bare array: a short page is the only end (`shared_space_api.repository.dart`).
  public func people(of space: RemoteId, _ filter: PeopleFilter) async throws -> [Person] {
    var people: [Person] = []
    for page in 0..<Self.mostPages {
      var query: [(String, [String])] = [
        ("limit", [String(Self.spacePage)]), ("offset", [String(page * Self.spacePage)]), ("withHidden", ["false"]),
      ]
      if let type = filter.wire { query.append(("type", [type])) }
      let batch: [Tolerant<WireSpacePerson>] = try await caller.fetch(
        ApiRequest(method: "GET", path: ["shared-spaces", space.description, "people"], query: query))
      people += batch.compactMap(\.value).filter { $0.isHidden != true }.compactMap { $0.person(in: space) }
      if batch.count < Self.spacePage { break }
    }
    return people
  }

  public func person(_ ref: PersonRef) async throws -> Person {
    switch ref.write {
    case let .own(id):
      let p: WirePerson = try await caller.fetch(ApiRequest(method: "GET", path: ["people", id.description]))
      guard let person = p.person() else { throw AppError.gone }
      return person
    case let .space(space, id):
      let p: WireSpacePerson = try await caller.fetch(
        ApiRequest(method: "GET", path: ["shared-spaces", space.description, "people", id.description]))
      guard let person = p.person(in: space) else { throw AppError.gone }
      return person
    }
  }

  public func photos(of person: RemoteId, in space: RemoteId) async throws -> [RemoteId] {
    let ids: [Tolerant<String>] = try await caller.fetch(
      ApiRequest(method: "GET", path: ["shared-spaces", space.description, "people", person.description, "assets"]))
    return ids.compactMap { $0.value.flatMap(RemoteId.init) }
  }

  /// A space's person comes with the id of its profile and the space the photo was reached through; both are needed, or it is
  /// the owner's own (`person_api_repository.dart` `_toAssetPerson`). On another's photo nobody here owns the own ones.
  public func people(on asset: RemoteId, ownedByViewer: Bool) async throws -> [Person] {
    let answer: WireAssetPeople = try await caller.fetch(ApiRequest(method: "GET", path: ["assets", asset.description]))
    let space = answer.resolvedSpaceId.flatMap(RemoteId.init)
    return (answer.people ?? []).filter { $0.isHidden != true }.compactMap { p in
      if let space, let profile = p.spacePersonId.flatMap(RemoteId.init) {
        return p.person(as: PersonRef(profile, space: space))
      }
      return p.person().map { var o = $0; o.isOthers = !ownedByViewer; return o }
    }
  }

  public func rename(_ ref: PersonRef, to name: String) async throws -> Person? {
    try await update(ref, ["name": .string(name)])
  }

  public func setBirthday(_ ref: PersonRef, to day: BirthDay) async throws -> Person? {
    try await update(ref, ["birthDate": .string(day.wire)])
  }

  public func faces(of ref: PersonRef, page: Int) async throws -> PersonFaces {
    let answer: WireFaces = try await caller.fetch(
      ApiRequest(method: "GET", path: ref.path + ["faces"], query: [("page", [String(page)]), ("size", [String(Self.facePage)])]))
    let faces = (answer.faces ?? []).compactMap(\.value).compactMap { f in
      RemoteId(f.id).map { PersonFace($0, takenAt: f.fileCreatedAt, isPicture: f.isRepresentative ?? false) }
    }
    return PersonFaces(faces, hasMore: answer.hasNextPage == true)
  }

  /// A space's faces name its own people, the others the viewer's own.
  public func face(of ref: PersonRef, on asset: RemoteId) async throws -> RemoteId? {
    let request =
      ref.space.map { ApiRequest(method: "GET", path: ["shared-spaces", $0.description, "assets", asset.description, "faces"]) }
      ?? ApiRequest(method: "GET", path: ["faces"], query: [("id", [asset.description])])
    let faces: [Tolerant<WireAssetFace>] = try await caller.fetch(request)
    let found = faces.compactMap(\.value).first { ((ref.space == nil ? $0.person?.id : $0.spacePersonId).flatMap(RemoteId.init)) == ref.id }
    return found.flatMap { RemoteId($0.id) }
  }

  public func setPicture(_ ref: PersonRef, to face: RemoteId) async throws -> Person? {
    let body = try caller.encode(JSONValue.object(["assetFaceId": .string(face.description)]))
    let request = ApiRequest(method: "PUT", path: ref.path + ["representative-face"], body: body)
    if let space = ref.space {
      let p: WireSpacePerson = try await caller.fetch(request)
      return p.person(in: space)
    }
    let p: WirePerson = try await caller.fetch(request)
    return p.person(as: ref)
  }

  /// By the name others see, not the viewer's own nickname: the one a merge would give them.
  public func namesake(of ref: PersonRef, named name: String, in scope: NamesakeScope) async throws -> Person? {
    if case let .space(space) = scope {
      let found: [Tolerant<WireSpacePerson>] = try await caller.fetch(
        ApiRequest(
          method: "GET", path: ["shared-spaces", space.description, "people"],
          query: [("name", [name]), ("named", ["true"]), ("limit", [String(Self.namesakes)])]))
      return found.compactMap(\.value).first { RemoteId($0.id) != ref.id && isSameName($0.name ?? "", name) }.flatMap {
        var person = $0
        person.alias = nil
        return person.person(in: space)
      }
    }
    var query: [(String, [String])] = [("name", [name]), ("withSharedSpaces", ["true"])]
    if scope == .everybody { query.append(("withHidden", ["true"])) }
    let found: [Tolerant<WirePerson>] = try await caller.fetch(ApiRequest(method: "GET", path: ["search", "person"], query: query))
    return found.lazy.compactMap { $0.value?.person() }.first {
      $0.ref.id != ref.id && isSameName($0.name, name) && (scope == .everybody || $0.ref.space == nil)
    }
  }

  public func merge(_ ref: PersonRef, into other: PersonRef, confirmed: Bool) async throws -> MergeAnswer {
    var body: [String: JSONValue] = confirmed ? ["confirmCrossOwner": .bool(true)] : [:]
    do {
      if ref.space != other.space {
        // The web's endpoint for people who are not all of one place.
        body["target"] = other.scoped
        body["sources"] = .array([ref.scoped])
        try await caller.send(ApiRequest(method: "POST", path: ["people", "same-person"], body: try caller.encode(JSONValue.object(body))))
        return .merged
      }
      body["ids"] = .array([.string(ref.id.description)])
      let request = ApiRequest(method: "POST", path: other.path + ["merge"], body: try caller.encode(JSONValue.object(body)))
      if other.space != nil {
        try await caller.send(request)
        return .merged
      }
      // A merge that was not done is an answer here, no error.
      let answers: [Tolerant<WireMerged>] = try await caller.fetch(request)
      return answers.contains { $0.value?.success == false } ? .refused(.other) : .merged
    } catch let AppError.validation(code) {
      switch code {
      case "cross_owner_merge_confirmation_required": return .needsConfirmation
      case "cross_owner_merge_blocked": return .refused(.acrossOwners)
      case "merge_not_accessible": return .refused(.notAccessible)
      case "merge_conflict": return .refused(.conflict)
      default: throw AppError.validation(code)
      }
    }
  }

  /// The one place a change of a person's name or birthday is sent: where `ref.write` says, and nowhere else.
  private func update(_ ref: PersonRef, _ fields: [String: JSONValue]) async throws -> Person? {
    let body = try caller.encode(JSONValue.object(fields))
    switch ref.write {
    case let .own(id):
      let p: WirePerson = try await caller.fetch(ApiRequest(method: "PUT", path: ["people", id.description], body: body))
      return p.person()
    case let .space(space, id):
      let p: WireSpacePerson = try await caller.fetch(
        ApiRequest(method: "PUT", path: ["shared-spaces", space.description, "people", id.description], body: body))
      return p.person(in: space)
    }
  }
}

/// The picture of a face, from the endpoint its profile names (`person_thumbnail_url.dart`).
public struct ServerFacePictures: FacePictures {
  private let connection: ServerConnection
  private let session: Session

  public init(_ connection: ServerConnection, _ session: Session) {
    self.connection = connection
    self.session = session
  }

  public func picture(of ref: PersonRef, version: String?) async -> Data? {
    // The version changes the address, so a new face is not taken for the old one by any cache on the way.
    let query: [(String, [String])] = version.map { [("c", [$0])] } ?? []
    guard let answer = try? await connection.media(session, ref.thumbnailPath, query: query, headers: [("Accept", "image/*")]),
      answer.code == 200
    else { return nil }
    return answer.body
  }

  public func picture(ofFace face: RemoteId, of ref: PersonRef) async -> Data? {
    let path = ref.path + ["faces", face.description, "thumbnail"]
    guard let answer = try? await connection.media(session, path, query: [], headers: [("Accept", "image/*")]), answer.code == 200 else { return nil }
    return answer.body
  }
}

extension PersonRef {
  /// Where the server has them: a space's person at the space.
  fileprivate var path: [String] {
    space.map { ["shared-spaces", $0.description, "people", id.description] } ?? ["people", id.description]
  }

  /// As `same-person` takes them.
  fileprivate var scoped: JSONValue {
    guard let space else { return .object(["type": .string("person"), "id": .string(id.description)]) }
    return .object(["type": .string("space-person"), "id": .string(id.description), "spaceId": .string(space.description)])
  }
}

// MARK: what the server says, as far as it is needed

struct WirePeople: Decodable {
  var people: [WirePerson] = []
  var hasNextPage: Bool?

  enum CodingKeys: CodingKey { case people, hasNextPage }
  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    people = (try c.decodeIfPresent([Tolerant<WirePerson>].self, forKey: .people))?.compactMap(\.value) ?? []
    hasNextPage = try? c.decodeIfPresent(Bool.self, forKey: .hasNextPage)
  }
}

struct WireFaces: Decodable {
  struct Face: Decodable {
    var id: String
    var fileCreatedAt: String?
    var isRepresentative: Bool?
  }
  var faces: [Tolerant<Face>]?
  var hasNextPage: Bool?
}

struct WireAssetFace: Decodable {
  struct Named: Decodable { var id: String }
  var id: String
  var person: Named?
  var spacePersonId: String?
}

struct WireMerged: Decodable { var success: Bool }

struct WireProfile: Decodable {
  var id: String?
  var spaceId: String?
  var type: String?
}

struct WirePerson: Decodable {
  var id: String
  var name: String?
  var birthDate: String?
  var updatedAt: String?
  var numberOfAssets: Int?
  var isFavorite: Bool?
  var isHidden: Bool?
  var type: String?
  var spacePersonId: String?
  var primaryProfile: WireProfile?

  enum CodingKeys: CodingKey {
    case id, name, birthDate, updatedAt, numberOfAssets, isFavorite, isHidden, type, spacePersonId, primaryProfile
  }

  /// Only the id must be there; whatever else is wrong is left out.
  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    id = try c.decode(String.self, forKey: .id)
    name = try? c.decodeIfPresent(String.self, forKey: .name)
    birthDate = try? c.decodeIfPresent(String.self, forKey: .birthDate)
    updatedAt = try? c.decodeIfPresent(String.self, forKey: .updatedAt)
    numberOfAssets = try? c.decodeIfPresent(Int.self, forKey: .numberOfAssets)
    isFavorite = try? c.decodeIfPresent(Bool.self, forKey: .isFavorite)
    isHidden = try? c.decodeIfPresent(Bool.self, forKey: .isHidden)
    type = try? c.decodeIfPresent(String.self, forKey: .type)
    spacePersonId = try? c.decodeIfPresent(String.self, forKey: .spacePersonId)
    primaryProfile = try? c.decodeIfPresent(WireProfile.self, forKey: .primaryProfile)
  }

  /// A space's profile where the server names one, so that edits and the picture go to the space (`_toPerson`).
  func person() -> Person? {
    if let profile = primaryProfile, profile.type == "space-person", let space = profile.spaceId.flatMap(RemoteId.init),
      let id = RemoteId(self.id)
    {
      return person(as: PersonRef(id, space: space))
    }
    return RemoteId(id).flatMap { person(as: PersonRef($0)) }
  }

  func person(as ref: PersonRef) -> Person? {
    Person(
      ref, name: name ?? "", birthDate: birthDate.flatMap(BirthDay.init(wire:)), updatedAt: updatedAt, photos: numberOfAssets,
      isFavorite: isFavorite ?? false, isPet: type == "pet")
  }
}

struct WireSpacePerson: Decodable {
  var id: String
  var name: String?
  /// The viewer's own name for them, which they alone see.
  var alias: String?
  var birthDate: String?
  var updatedAt: String?
  var assetCount: Int?
  var isFavorite: Bool?
  var isHidden: Bool?
  var type: String?

  enum CodingKeys: CodingKey { case id, name, alias, birthDate, updatedAt, assetCount, isFavorite, isHidden, type }

  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    id = try c.decode(String.self, forKey: .id)
    name = try? c.decodeIfPresent(String.self, forKey: .name)
    alias = try? c.decodeIfPresent(String.self, forKey: .alias)
    birthDate = try? c.decodeIfPresent(String.self, forKey: .birthDate)
    updatedAt = try? c.decodeIfPresent(String.self, forKey: .updatedAt)
    assetCount = try? c.decodeIfPresent(Int.self, forKey: .assetCount)
    isFavorite = try? c.decodeIfPresent(Bool.self, forKey: .isFavorite)
    isHidden = try? c.decodeIfPresent(Bool.self, forKey: .isHidden)
    type = try? c.decodeIfPresent(String.self, forKey: .type)
  }

  /// The viewer's nickname is the name they see, as the list built from the space people streams has it.
  func person(in space: RemoteId) -> Person? {
    guard let id = RemoteId(id) else { return nil }
    let shown = alias.flatMap { $0.allSatisfy(\.isWhitespace) ? nil : $0 } ?? name ?? ""
    return Person(
      PersonRef(id, space: space), name: shown, birthDate: birthDate.flatMap(BirthDay.init(wire:)), updatedAt: updatedAt,
      photos: assetCount, isFavorite: isFavorite ?? false, isPet: type == "pet")
  }
}

struct WireAssetPeople: Decodable {
  var people: [WirePerson]?
  var resolvedSpaceId: String?

  enum CodingKeys: CodingKey { case people, resolvedSpaceId }

  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    people = try? c.decodeIfPresent([Tolerant<WirePerson>].self, forKey: .people)?.compactMap(\.value)
    resolvedSpaceId = try? c.decodeIfPresent(String.self, forKey: .resolvedSpaceId)
  }
}

/// One element of a list that may be what it should, or not; a broken one is dropped, not the list.
struct Tolerant<T: Decodable>: Decodable {
  let value: T?
  init(from decoder: any Decoder) throws { value = try? T(from: decoder) }
}
