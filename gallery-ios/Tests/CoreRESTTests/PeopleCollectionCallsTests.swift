import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

struct PeopleCollectionCallsTests {
  static let group = PeopleCollection(
    name: "Family", personIds: ["person:\(PeopleCallsTests.a)", "space-person:\(PeopleCallsTests.b)"])
  static let preferences = #"{"people":{"collections":[{"name":"Family","personIds":["person:\#(PeopleCallsTests.a)","space-person:\#(PeopleCallsTests.b)"]}]}}"#

  @Test func collectionsUseTheFilterThenThePrimaryProfileThenThePersonId() async throws {
    let server = PeopleCallsTests.Server { _ in
      #"""
      {"people":[
        {"id":"55555555-5555-4555-8555-555555555555","name":"Ben",
         "primaryProfile":{"type":"space-person","id":"\#(PeopleCallsTests.b)","spaceId":"\#(PeopleCallsTests.s)"}},
        {"id":"66666666-6666-4666-8666-666666666666","name":"Ann","filterId":"person:\#(PeopleCallsTests.a)",
         "primaryProfile":{"type":"user-person","id":"77777777-7777-4777-8777-777777777777"}},
        {"id":"88888888-8888-4888-8888-888888888888","name":"Cleo",
         "primaryProfile":{"type":"user-person","id":"99999999-9999-4999-8999-999999999999"}},
        {"id":"10101010-1010-4010-8010-101010101010","name":"Dan"}
      ],"hasNextPage":false,"total":4,"hidden":0}
      """#
    }
    let people = try await PeopleCalls(ApiCaller(server)).everybody(.all)
    #expect(people.first { $0.name == "Ann" }?.collectionFilterId == "person:\(PeopleCallsTests.a)")
    #expect(people.first { $0.name == "Ben" }?.collectionFilterId == "space-person:\(PeopleCallsTests.b)")
    #expect(people.first { $0.name == "Cleo" }?.collectionFilterId == "person:99999999-9999-4999-8999-999999999999")
    #expect(people.first { $0.name == "Dan" }?.collectionFilterId == "10101010-1010-4010-8010-101010101010")

    let selected = SearchStart.collection(Self.group, people: people).state.filters.people
    #expect(selected.map(\.filterId) == Self.group.personIds)
    #expect(selected.map(\.name) == ["Ann", "Ben"])
    #expect(selected.last?.profile?.space == PeopleCallsTests.s)
  }

  @Test func missingCollectionsAreDifferentFromAnEmptyList() async throws {
    let old = PeopleCallsTests.Server { _ in #"{"people":{"minimumFaces":4}}"# }
    #expect(try await PeopleCalls(ApiCaller(old)).collections() == nil)
    let current = PeopleCallsTests.Server { _ in #"{"people":{"collections":[]}}"# }
    #expect(try await PeopleCalls(ApiCaller(current)).collections() == [])
    for server in [old, current] {
      let request = try #require(server.requests.first)
      #expect(request.method == "GET" && request.path == ["users", "me", "preferences"])
    }
  }

  @Test func savingGroupsChangesOnlyTheCollectionPreference() async throws {
    let server = PeopleCallsTests.Server { _ in Self.preferences }
    let calls = PeopleCalls(ApiCaller(server))
    #expect(try await calls.saveCollections([Self.group]) == [Self.group])
    let request = try #require(server.requests.first)
    #expect(request.method == "PATCH" && request.path == ["users", "me", "preferences"])
    let body = try #require(request.body)
    let expected = try JSONSerialization.jsonObject(with: Data(Self.preferences.utf8))
    #expect(try sameJSON(JSONSerialization.jsonObject(with: body), expected))
    #expect(try await calls.collections() == [Self.group])
  }

  @Test func coverRequestsOnePhotoWithAllMembersIncludingSpaceProfiles() async throws {
    struct Query: Decodable {
      let personIds: [String]
      let page: Int
      let size: Int
      let withSharedSpaces: Bool
    }
    let server = PeopleCallsTests.Server { _ in #"{"assets":{"items":[{"id":"\#(PeopleCallsTests.asset)"}]}}"# }
    #expect(try await PeopleCalls(ApiCaller(server)).cover(of: Self.group) == PeopleCallsTests.asset)
    let request = try #require(server.requests.first)
    #expect(request.method == "POST" && request.path == ["search", "metadata"])
    let query = try JSONDecoder().decode(Query.self, from: #require(request.body))
    #expect(query.personIds == Self.group.personIds)
    #expect(query.page == 1 && query.size == 1 && query.withSharedSpaces)
    let empty = PeopleCallsTests.Server { _ in #"{"assets":{"items":[]}}"# }
    #expect(try await PeopleCalls(ApiCaller(empty)).cover(of: Self.group) == nil)
  }
}
