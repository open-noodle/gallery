#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UITimeline

struct PeopleCollectionSheet: View {
  let book: PeopleBook
  let groups: PeopleCollections
  @Environment(\.strings) private var strings
  @Environment(\.dismiss) private var dismiss
  @State private var selected: [Person] = []
  @State private var customName: String?
  @State private var search = ""
  @State private var error: AppError?

  private func label(_ person: Person) -> String { person.hasName ? person.name : strings(S.no_name) }

  private var suggested: String {
    let name = selected.map(label).formatted(.list(type: .and).locale(strings.locale.locale))
    return name.utf16.count <= PeopleCollection.nameLimit ? name : ""
  }

  var body: some View {
    let draft = PeopleCollection(name: customName ?? suggested, personIds: selected.map(\.collectionFilterId))
    NavigationStack {
      VStack(alignment: .leading, spacing: 12) {
        Text(strings(S.people_collection_hint)).font(.subheadline).foregroundStyle(.secondary)
        TextField(strings(S.people_collection_name), text: Binding(get: { customName ?? suggested }, set: { customName = $0 }))
          .textFieldStyle(.roundedBorder)
        if draft.isDuplicate(in: groups.items ?? []) {
          Text(strings(S.people_collection_duplicate)).font(.footnote).foregroundStyle(.red)
        } else if draft.name.utf16.count > PeopleCollection.nameLimit {
          Text(verbatim: "\(draft.name.utf16.count) / \(PeopleCollection.nameLimit)").font(.footnote).foregroundStyle(.red)
        }
        if let error {
          Text(PeopleText(strings: strings).failure(error, S.errors_cant_apply_changes)).font(.footnote).foregroundStyle(.red)
        }
        people
      }
      .padding(.horizontal)
      .disabled(groups.busy)
      .navigationTitle(strings(S.people_collection_create))
      .inlineTitle()
      .searchable(text: $search, prompt: strings(S.search_people))
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(strings(S.cancel), role: .cancel) { dismiss() }.disabled(groups.busy)
        }
        ToolbarItem(placement: .confirmationAction) {
          Button(strings(S.create), role: .confirm) {
            Task {
              error = await groups.add(draft)
              if error == nil { dismiss() }
            }
          }
          .disabled(groups.busy || book.services.isOffline() || !draft.canAdd(to: groups.items))
        }
      }
    }
    .interactiveDismissDisabled(groups.busy)
    .task {
      let all = book.list(nil, .all)
      if all.value == nil || all.isKept { book.refresh(nil, .all) }
    }
  }

  @ViewBuilder private var people: some View {
    let source = book.list(nil, .all)
    let matches = peopleMatching(book.collectionPeople, search)
    if source.value == nil && source.error != nil {
      Button(strings(S.retry)) { book.refresh(nil, .all) }.button(.secondary)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    } else if source.value == nil {
      ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
    } else if matches.isEmpty {
      ContentUnavailableView(strings(S.no_people_found), systemImage: "person.2")
    } else {
      ScrollView {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 92))], spacing: 16) {
          ForEach(matches) { person in
            let active = selected.contains { $0.collectionFilterId == person.collectionFilterId }
            Button { toggle(person) } label: {
              VStack {
                FaceView(book.faces, person: person, side: 76)
                  .overlay(alignment: .bottomTrailing) {
                    if active {
                      Image(systemName: "checkmark.circle.fill").font(.title2).symbolRenderingMode(.palette)
                        .foregroundStyle(.white, Color.accentColor)
                    }
                  }
                Text(label(person)).font(.subheadline).lineLimit(1)
              }
            }
            .buttonStyle(.plain)
            .disabled(!active && selected.count >= PeopleCollection.members.upperBound)
            .accessibilityAddTraits(active ? .isSelected : [])
          }
        }
      }
      .scrollDismissesKeyboard(.interactively)
    }
  }

  private func toggle(_ person: Person) {
    if let index = selected.firstIndex(where: { $0.collectionFilterId == person.collectionFilterId }) {
      selected.remove(at: index)
    } else if selected.count < PeopleCollection.members.upperBound {
      selected.append(person)
    }
  }
}
#endif
