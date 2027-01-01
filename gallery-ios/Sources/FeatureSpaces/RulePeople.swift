#if canImport(UIKit)
import CoreModel
import CoreREST
import GalleryStrings
import SwiftUI
import UIDesign

struct RulePerson: View {
  let profile: SpacePersonProfile
  let ports: SpacesPorts
  @Environment(\.strings) private var tr
  @State private var picture: CGImage?

  var body: some View {
    HStack(spacing: 12) {
      Group {
        if let picture {
          Image(decorative: picture, scale: 1).resizable().scaledToFill()
        } else {
          Image(systemName: "person.crop.circle.fill").resizable().foregroundStyle(.secondary)
        }
      }
      .frame(width: 44, height: 44)
      .clipShape(Circle())
      .task(id: profile.personGroupId) {
        picture = nil
        let image = await ports.face(profile.personGroupId)
        if !Task.isCancelled { picture = image }
      }
      Text(profile.name.isEmpty ? tr(S.unknown) : profile.name).foregroundStyle(.primary)
    }
  }
}

struct RulePeople: View {
  let space: RemoteId
  let calls: SpacePersonRuleCalls
  let ports: SpacesPorts
  let choose: (SpacePersonProfile) -> Void
  @Environment(\.strings) private var tr
  @State private var search = ""
  @State private var profiles: [SpacePersonProfile] = []
  @State private var cursor: String?
  @State private var next: String?
  @State private var loading = true
  @State private var failed = false
  @State private var request = 0

  var body: some View {
    Section(tr(S.select_person)) {
      TextField(tr(S.search_people), text: $search)
        .autocorrectionDisabled()
        .onChange(of: search) {
          cursor = nil
          next = nil
          profiles = []
          loading = true
          request += 1
        }
      ForEach(profiles, id: \.personGroupId) { person in
        Button { choose(person) } label: { RulePerson(profile: person, ports: ports) }
      }
      if loading {
        ProgressView().frame(maxWidth: .infinity)
      } else if failed {
        Button(tr(S.retry)) { request += 1 }
      } else if profiles.isEmpty {
        Text(tr(S.no_people_found)).foregroundStyle(.secondary)
      } else if let next {
        Button(tr(S.load_more)) { cursor = next; request += 1 }
      }
    }
    .task(id: request) {
      loading = true
      failed = false
      let query = search.trimmingCharacters(in: .whitespacesAndNewlines)
      do {
        if cursor == nil && !query.isEmpty { try await Task.sleep(for: .milliseconds(250)) }
        let page = try await calls.people(space, search: String(query.prefix(256)), cursor: cursor)
        guard !Task.isCancelled else { return }
        if cursor == nil { profiles = [] }
        let known = Set(profiles.map(\.personGroupId))
        profiles += page.items.filter { !known.contains($0.personGroupId) }
        next = page.nextCursor
      } catch {
        guard !Task.isCancelled else { return }
        failed = true
      }
      loading = false
    }
  }
}
#endif
