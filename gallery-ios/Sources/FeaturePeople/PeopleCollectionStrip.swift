#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

struct PeopleCollectionStrip: View {
  let book: PeopleBook
  let groups: PeopleCollections
  @Environment(\.strings) private var strings
  @State private var removing: PeopleCollection?
  @State private var error: AppError?

  var body: some View {
    let items = groups.items ?? []
    VStack(alignment: .leading, spacing: 16) {
      Text(strings(S.people_collections)).font(.title2.bold()).accessibilityAddTraits(.isHeader)
        .padding(.horizontal)
      ScrollView(.horizontal) {
        LazyHStack(spacing: 12) {
          ForEach(items, id: \.personIds) { group in
            Button {
              book.hooks.search?(.collection(group, people: book.collectionPeople))
            } label: {
              PeopleCollectionCard(group: group, groups: groups)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(group.name)
            .containerRelativeFrame(.horizontal) { width, _ in min(width * (items.count == 1 ? 1 : 0.92), 440) }
            .contextMenu {
              Button(strings(S.people_collection_remove), systemImage: "trash", role: .destructive) { removing = group }
                .disabled(groups.busy || book.services.isOffline())
            }
          }
        }
        .scrollTargetLayout()
      }
      .scrollTargetBehavior(.viewAligned)
      .scrollIndicators(.hidden)
      .contentMargins(.horizontal, 16, for: .scrollContent)
      if let error {
        Text(PeopleText(strings: strings).failure(error, S.errors_cant_apply_changes))
          .font(.footnote).foregroundStyle(.red).padding(.horizontal)
      }
    }
    .padding(.top, 8).padding(.bottom, 20)
    .alert(strings(S.people_collection_remove), isPresented: Binding(
      get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing
    ) { group in
      Button(strings(S.delete), role: .destructive) {
        Task { error = await groups.remove(group) }
      }
      Button(strings(S.cancel), role: .cancel) {}
    } message: { group in
      Text(strings(S.people_collection_remove_prompt, ["name": .text(group.name)]))
    }
  }
}

private struct PeopleCollectionCard: View {
  let group: PeopleCollection
  let groups: PeopleCollections
  @State private var cover: CGImage?

  var body: some View {
    Color.secondary.opacity(0.15)
      .aspectRatio(4 / 3, contentMode: .fit)
      .overlay {
        if let cover {
          Image(decorative: cover, scale: 1).resizable().scaledToFill()
        } else {
          Image(systemName: "person.2.fill").font(.largeTitle).foregroundStyle(.secondary)
        }
      }
      .overlay {
        LinearGradient(colors: [.clear, .clear, .black.opacity(0.68)], startPoint: .top, endPoint: .bottom)
      }
      .overlay(alignment: .bottomLeading) {
        Text(group.name).font(.headline.bold()).lineLimit(2).multilineTextAlignment(.leading)
          .foregroundStyle(.white).padding(14)
      }
      .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
      .task(id: groups.revision) {
        let next = await groups.cover(group)
        if !Task.isCancelled { cover = next }
      }
  }
}
#endif
