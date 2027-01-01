#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

// Faces are UITimeline's `FaceView`, shared with Search.

// MARK: the page of people

/// Everybody, or one space's people. The host gives it a navigation stack.
public struct PeoplePage: View {
  @Bindable var model: PeopleModel
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .body) private var face: CGFloat = 88
  @ScaledMetric(relativeTo: .body) private var smallFace: CGFloat = 60
  @ScaledMetric(relativeTo: .body) private var largeFace: CGFloat = 128
  @AppStorage("people.density") private var density = CardDensity.medium
  @State private var naming: Person?

  public init(_ model: PeopleModel) { self.model = model }

  private var text: PeopleText { PeopleText(strings: strings) }

  public var body: some View {
    content
      .navigationTitle(strings(S.people))
      // Search is the shell's field at the bottom, which drives what the page shows.
      .toolbar { ToolbarItem(placement: .topBarTrailing) { choices } }
      .refreshable { model.retry() }
      .task { model.appear() }
      .task(id: model.looksForPets) { model.lookForPets() }
      .sheet(item: $naming) { person in
        NameSheet(person: person, book: model.book, namesakes: model.namesakes) { naming = nil }
      }
  }

  @ViewBuilder private var content: some View {
    let list = model.list, shown = model.shown
    if list.isMissing {
      ContentUnavailableView {
        Label(strings(S.spaces_error_loading_people), systemImage: "person.crop.circle.badge.exclamationmark")
      } description: {
        if PeopleText.isAway(list.error) { Text(strings(S.people_need_server)) }
      } actions: {
        Button(strings(S.retry)) { model.retry() }.button(.secondary)
      }
    } else if list.people.isEmpty && list.origin == .nowhere {
      ProgressView().accessibilityLabel(strings(S.loading))
    } else if list.people.isEmpty || (shown.isEmpty && !model.isSearching) {
      // The row stays above an empty list, so that "Pets" with no pets can be left again.
      VStack(spacing: 0) {
        filterRow
        Group { if list.people.isEmpty { empty } else { noMatch } }.frame(maxHeight: .infinity)
      }
    } else {
      // While searching, nothing matching stays in the page's scroll view: where it stood comes back with ✕.
      ScrollView {
        filterRow
        if shown.isEmpty { noMatch.padding(.top, 40) }
        if let stale = text.stale(list, filter: model.asked.filter, space: model.space) {
          Label(stale, systemImage: "icloud.slash").font(.footnote).foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal)
        }
        let gap: CGFloat = density == .small ? 8 : 12
        LazyVGrid(columns: [GridItem(.adaptive(minimum: side + 16), spacing: gap)], spacing: gap + 4) {
          ForEach(shown) { person in cell(person).pinchableCard(person.id) }
        }
        .padding(.horizontal)
      }
      .scrollDismissesKeyboard(.interactively)
      .listSearching(model.isSearching)
      .pinchesCards($density, id: PersonRef.self)
    }
  }

  /// People, pets or both, in the Albums list's segmented style, searching or not, as Albums' row is: while there is a pet or a
  /// choice to undo.
  @ViewBuilder private var filterRow: some View {
    if model.canFilter {
      FilterRow(strings(S.filter_people_by), selection: Binding(get: { model.asked.filter }, set: { model.filter($0) }),
                values: [PeopleFilter.all, .people, .pets], identifier: "people-filter") { filter in
        switch filter {
        case .all: strings(S.all)
        case .people: strings(S.people)
        case .pets: strings(S.pets)
        }
      }
      .padding(.horizontal).padding(.vertical, 4)
    }
  }

  private var noMatch: some View {
    ContentUnavailableView(strings(S.search_no_people_named, ["name": .text(model.search.trimmingCharacters(in: .whitespaces))]),
      systemImage: "magnifyingglass")
  }

  @ViewBuilder private var empty: some View {
    if model.space != nil && model.asked.filter != .pets {
      ContentUnavailableView(strings(S.spaces_no_people), systemImage: "person.2", description: Text(strings(S.spaces_no_people_description)))
    } else if model.asked.filter == .pets {
      ContentUnavailableView(strings(S.search_no_pets), systemImage: "pawprint")
    } else {
      ContentUnavailableView(strings(S.search_no_people), systemImage: "person")
    }
  }

  /// The circle of the size the page is pinched to.
  private var side: CGFloat {
    switch density {
    case .large: largeFace
    case .medium: face
    case .small: smallFace
    }
  }

  private func cell(_ person: Person) -> some View {
    let naming = model.access(.personName, person)
    return Button { model.book.hooks.open?(person.ref) } label: {
      VStack(spacing: density == .small ? 4 : 6) {
        FaceView(model.book.faces, person: person, side: side)
        switch density {
        case .small:
          Text(person.hasName ? person.name : " ").font(.caption.weight(.medium)).lineLimit(1).foregroundStyle(.primary)
        case .medium:
          Text(person.hasName ? person.name : " ").font(.subheadline.weight(.medium)).lineLimit(2).multilineTextAlignment(.center)
            .foregroundStyle(.primary)
        case .large:
          // Fewer to a row: what the list already knows of them, never a question to the server.
          Text(person.hasName ? person.name : " ").font(.headline).lineLimit(2).multilineTextAlignment(.center)
            .foregroundStyle(.primary)
          ForEach(facts(person), id: \.self) {
            Text($0).font(.footnote).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.8)
          }
        }
      }
      .frame(maxWidth: .infinity)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityLabel(text.label(person))
    .accessibilityValue(density == .large ? facts(person).joined(separator: ", ") : "")
    .accessibilityHint(strings(S.view_person))
    .contextMenu {
      if naming.isOffered {
        Button(strings(person.hasName ? S.edit_name : S.add_a_name), systemImage: "pencil") { self.naming = person }
          .disabled(naming != .allowed)
      }
    }
  }

  /// How many photos, and how old, where the list says.
  private func facts(_ person: Person) -> [String] {
    let now = today(model.book.services.now())
    return [
      person.photos.map { strings(S.items_count, ["count": .number($0)]) },
      person.birthDate.flatMap { ageAt($0, on: now) }.map(text.age),
    ].compactMap { $0 }
  }

  private var choices: some View {
    Menu {
      // What a pinch does, for whoever cannot pinch.
      CardDensityPicker($density)
      Picker(strings(S.sort_people_by), selection: Binding(get: { model.asked.sort }, set: { model.sort($0) })) {
        Text(strings(S.sort_people_most_photos)).tag(PeopleSort.photoCount)
        Text(strings(S.name)).tag(PeopleSort.name)
      }
      // People, pets or both is the row above the faces.
    } label: {
      Label(strings(S.sort_people_by), systemImage: "line.3.horizontal.decrease")
    }
  }
}

// MARK: one person

/// Somebody's page: the photos come from the host, which knows timelines.
public struct PersonPage<Photos: View>: View {
  let model: PersonModel
  let photos: Photos
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .title) private var face: CGFloat = 72
  @State private var open: Open?

  enum Open: String, Identifiable {
    case name, birthday, picture
    var id: String { rawValue }
  }

  public init(_ model: PersonModel, @ViewBuilder photos: () -> Photos) {
    self.model = model
    self.photos = photos()
  }

  private var text: PeopleText { PeopleText(strings: strings) }

  public var body: some View {
    Group {
      if let person = model.person {
        VStack(spacing: 0) {
          header(person)
          photos.frame(maxHeight: .infinity)
        }
      } else if model.isGone {
        ContentUnavailableView(
          strings(S.person_unavailable_title), systemImage: "person.slash", description: Text(strings(S.person_unavailable_description)))
      } else if model.error != nil {
        ContentUnavailableView {
          Label(strings(S.spaces_error_loading_people), systemImage: "person.crop.circle.badge.exclamationmark")
        } description: {
          Text(strings(S.people_need_server))
        } actions: {
          Button(strings(S.retry)) { model.appear() }.button(.secondary)
        }
      } else {
        ProgressView().accessibilityLabel(strings(S.loading))
      }
    }
    .navigationTitle(model.person.map { $0.hasName ? $0.name : "" } ?? "")
    .inlineTitle()
    .toolbar { ToolbarItemGroup(placement: .topBarTrailing) { tools } }
    // Again for another model: a task runs once for the view, and a model the page is handed later was never asked.
    .task(id: ObjectIdentifier(model)) { model.appear() }
    .sheet(item: $open) { which in
      if let person = model.person {
        switch which {
        case .name: NameSheet(person: person, book: model.book, namesakes: model.namesakes) { open = nil }
        case .birthday: BirthdaySheet(person: person, book: model.book) { open = nil }
        case .picture: PictureSheet(person: person, book: model.book) { open = nil }
        }
      }
    }
  }

  @ViewBuilder private var tools: some View {
    if let person = model.person {
      let name = model.access(.personName), birthday = model.access(.personBirthday), picture = model.access(.personPicture)
      if name.isOffered || birthday.isOffered || picture.isOffered {
        Menu {
          if name.isOffered { option(strings(S.edit_name), "pencil", name) { open = .name } }
          if birthday.isOffered {
            option(strings(person.birthDate == nil ? S.add_birthday : S.edit_birthday), "birthday.cake", birthday) { open = .birthday }
          }
          if picture.isOffered { option(strings(S.select_featured_photo), "person.crop.circle", picture) { open = .picture } }
        } label: {
          Label(strings(S.show_person_options), systemImage: "ellipsis.circle")
        }
      }
    }
  }

  /// Disabled offline, and saying so.
  private func option(_ title: String, _ symbol: String, _ access: EditAccess, _ action: @escaping () -> Void) -> some View {
    Button(action: action) {
      Label(title, systemImage: symbol)
      if access != .allowed { Text(strings(S.offline)) }
    }
    .disabled(access != .allowed)
  }

  private func header(_ person: Person) -> some View {
    let name = model.access(.personName), birthday = model.access(.personBirthday)
    let now = today(model.book.services.now())
    return HStack(alignment: .center, spacing: 16) {
      FaceView(model.book.faces, person: person, side: face)
      VStack(alignment: .leading, spacing: 4) {
        if person.hasName {
          Text(person.name).font(.title2.weight(.bold)).accessibilityAddTraits(.isHeader)
        } else if name == .allowed {
          Button(strings(S.add_a_name)) { open = .name }.font(.title3.weight(.semibold))
        }
        if let day = person.birthDate {
          Text(text.birthday(day, today: now)).font(.subheadline).foregroundStyle(.secondary)
        } else if birthday == .allowed {
          Button(strings(S.add_birthday)) { open = .birthday }.font(.subheadline)
        }
        if let count = person.photos {
          Text(strings(S.items_count, ["count": .number(count)])).font(.subheadline).foregroundStyle(.secondary)
        }
      }
      Spacer(minLength: 0)
    }
    .padding(.horizontal)
    .padding(.vertical, 12)
    .accessibilityElement(children: .contain)
  }
}

// MARK: forms

/// An empty name takes it away. Stays open, with the reason, when the server refuses; closes when it agreed. A name somebody
/// has already asks first whether they are the same person.
struct NameSheet: View {
  let person: Person
  let book: PeopleBook
  let namesakes: NamesakeScope
  let close: () -> Void
  @State private var name = ""
  @State private var busy = false
  @State private var failure: String?
  @State private var namesake: Person?
  @State private var confirming = false
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .title) private var face: CGFloat = 96

  var body: some View {
    NavigationStack {
      Group { if let namesake { question(namesake) } else { form } }
        .pageColor()
        .inlineTitle()
    }
    .presentationDetents([.medium, .large])
    .onAppear { name = person.name }
  }

  private var form: some View {
    Form {
      TextField(strings(S.name), text: $name).textContentType(.name).textInputAutocapitalization(.words)
        .submitLabel(.done).onSubmit(save).disabled(busy)
      if let failure { Notice(failure, .problem) }
    }
    .navigationTitle(strings(person.hasName ? S.edit_name : S.add_a_name))
    .toolbar {
      CancelButton(action: close)
      ConfirmButton(strings(S.save), isBusy: busy, action: save)
    }
  }

  private func save() {
    let wanted = name.trimmingCharacters(in: .whitespacesAndNewlines)
    if wanted == person.name.trimmingCharacters(in: .whitespacesAndNewlines) { return close() }
    run {
      if let found = await book.namesake(of: person, named: wanted, in: namesakes) { namesake = found } else { await rename() }
    }
  }

  private func rename() async {
    let error = await book.rename(person, name.trimmingCharacters(in: .whitespacesAndNewlines))
    if let error { failure = PeopleText(strings: strings).failure(error, S.errors_unable_to_save_name) } else { close() }
  }

  private func merge(into other: Person, confirmed: Bool = false) async {
    switch await book.merge(person, into: other, confirmed: confirmed) {
    case .success(.merged):
      // The page below may be of who is gone.
      close()
      book.hooks.merged?(person.ref, other.ref)
    case .success(.needsConfirmation): confirming = true
    case let .success(.refused(why)): failure = PeopleText(strings: strings).refusal(why)
    case let .failure(error): failure = PeopleText(strings: strings).failure(error, S.cannot_merge_people)
    }
  }

  private func run(_ work: @escaping () async -> Void) {
    guard !busy else { return }
    busy = true
    failure = nil
    Task {
      await work()
      busy = false
    }
  }

  /// "No" and closing are different answers, as on the web: with "no" the name is somebody else's and is saved, closing saves
  /// nothing.
  private func question(_ other: Person) -> some View {
    ScrollView {
      VStack(spacing: 20) {
        HStack(spacing: 20) {
          FaceView(book.faces, person: person, side: face)
          Image(systemName: "arrow.trianglehead.merge").rotationEffect(.degrees(90)).font(.title).foregroundStyle(.secondary).accessibilityHidden(true)
          FaceView(book.faces, person: other, side: face)
        }
        .accessibilityHidden(true)
        VStack(spacing: 6) {
          Text(strings(S.are_these_the_same_person)).font(.title3.weight(.semibold)).accessibilityAddTraits(.isHeader)
          Text(strings(S.they_will_be_merged_together)).font(.subheadline).foregroundStyle(.secondary)
        }
        .multilineTextAlignment(.center)
        if let failure { Notice(failure, .problem) }
        HStack(spacing: 12) {
          Button(strings(S.no)) { run { await rename() } }.button(.secondary, wide: true).accessibilityIdentifier("same-person-no")
          Button(strings(S.yes)) { run { await merge(into: other) } }.button(.main, wide: true).accessibilityIdentifier("same-person-yes")
        }
        .disabled(busy)
      }
      .padding()
    }
    .overlay { if busy { ProgressView() } }
    .navigationTitle("\(strings(S.merge_people)) - \(other.name)")
    .toolbar { CancelButton(action: close) }
    .alert(strings(S.merge_people_across_owners), isPresented: $confirming) {
      Button(strings(S.merge), role: .destructive) { run { await merge(into: other, confirmed: true) } }
      Button(strings(S.cancel), role: .cancel) {}
    } message: {
      Text(strings(S.merge_people_across_owners_confirmation))
    }
  }
}

/// A day that has been. Without one, thirty years ago, as in Flutter.
struct BirthdaySheet: View {
  let person: Person
  let book: PeopleBook
  let close: () -> Void
  @State private var day = Date()
  @State private var busy = false
  @State private var failure: String?
  @Environment(\.strings) private var strings

  private var calendar: Calendar {
    var c = Calendar(identifier: .gregorian)
    c.timeZone = .gmt
    return c
  }

  var body: some View {
    NavigationStack {
      Form {
        DatePicker(strings(S.edit_birthday), selection: $day, in: ...Date(), displayedComponents: .date)
          .datePickerStyle(.graphical).environment(\.timeZone, .gmt).labelsHidden().disabled(busy)
        if let failure { Notice(failure, .problem) }
      }
      .pageColor()
      .navigationTitle(strings(person.birthDate == nil ? S.add_birthday : S.edit_birthday))
      .inlineTitle()
      .toolbar {
        CancelButton(action: close)
        ConfirmButton(strings(S.save), isBusy: busy, action: save)
      }
    }
    .onAppear {
      let now = today(book.services.now())
      let start = person.birthDate ?? BirthDay(year: now.year - 30, month: 1, day: 1)
      day = calendar.date(from: DateComponents(year: start.year, month: start.month, day: start.day)) ?? Date()
    }
  }

  private func save() {
    let c = calendar.dateComponents([.year, .month, .day], from: day)
    let chosen = BirthDay(year: c.year ?? 1970, month: c.month ?? 1, day: c.day ?? 1)
    busy = true
    failure = nil
    Task {
      let error = await book.setBirthday(person, chosen)
      busy = false
      if let error { failure = PeopleText(strings: strings).failure(error, S.errors_unable_to_save_date_of_birth) } else { close() }
    }
  }
}

/// Their faces, as the web's picker shows them: the one that is tapped becomes their picture. Stays open, with the reason, when
/// the server refuses.
struct PictureSheet: View {
  let person: Person
  let book: PeopleBook
  let close: () -> Void
  @State private var faces: [PersonFace] = []
  @State private var next: Int? = 1
  @State private var isReading = false
  @State private var files: [RemoteId: Data] = [:]
  @State private var busy: RemoteId?
  @State private var failure: String?
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 88

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 16) {
          if let failure { Notice(failure, .problem).padding(.horizontal) }
          LazyVGrid(columns: [GridItem(.adaptive(minimum: side), spacing: 12)], spacing: 12) { ForEach(faces, content: tile) }
          if next != nil {
            if failure == nil {
              // Another page once its end is reached.
              ProgressView().accessibilityLabel(strings(S.loading)).padding().task(id: faces.count) { await read() }
            } else if !isReading {
              Button(strings(S.retry)) { Task { await read() } }.button(.secondary)
            }
          } else if faces.isEmpty {
            Text(strings(S.no_faces_found)).foregroundStyle(.secondary).padding(.vertical, 48)
          }
        }
        .padding()
      }
      .pageColor()
      .navigationTitle(strings(S.select_featured_photo))
      .inlineTitle()
      .toolbar { CancelButton(action: close) }
    }
    .presentationDetents([.medium, .large])
  }

  private func tile(_ face: PersonFace) -> some View {
    Button { choose(face) } label: {
      FaceCrop(faces: book.faces, person: person, face: face.id, side: side) { files[face.id] = $0 }
        .overlay { if busy == face.id { Circle().fill(.black.opacity(0.4)).overlay { ProgressView().tint(.white) } } }
        .overlay(alignment: .bottomTrailing) {
          if face.isPicture {
            Image(systemName: "checkmark.circle.fill").symbolRenderingMode(.palette).foregroundStyle(.white, .tint).font(.title3)
          }
        }
        .contentShape(.circle)
    }
    .buttonStyle(.plain)
    .disabled(busy != nil)
    .accessibilityLabel(face.takenAt.flatMap { BirthDay(wire: $0) }.map(PeopleText(strings: strings).day) ?? strings(S.image))
    .accessibilityAddTraits(face.isPicture ? .isSelected : [])
    .accessibilityIdentifier("person-face")
  }

  private func read() async {
    guard let page = next, !isReading else { return }
    isReading = true
    failure = nil
    defer { isReading = false }
    do {
      let found = try await book.services.server.faces(of: person.ref, page: page)
      let known = Set(faces.map(\.id))
      let new = found.faces.filter { !known.contains($0.id) }
      faces += new
      next = found.hasMore && !new.isEmpty ? page + 1 : nil
    } catch is CancellationError {
    } catch {
      failure = PeopleText(strings: strings).failure(error as? AppError ?? .bug(error), S.errors_unable_to_load_faces)
    }
  }

  private func choose(_ face: PersonFace) {
    if face.isPicture { return close() }
    busy = face.id
    failure = nil
    Task {
      let error = await book.setPicture(person, face.id, data: files[face.id])
      busy = nil
      if let error { failure = PeopleText(strings: strings).failure(error, S.errors_unable_to_set_feature_photo) } else { close() }
    }
  }
}

/// One face, in a circle. `loaded` is told its file.
private struct FaceCrop: View {
  let faces: Faces
  let person: Person
  let face: RemoteId
  let side: CGFloat
  let loaded: (Data) -> Void
  @State private var picture: UIImage?

  var body: some View {
    ZStack {
      Circle().fill(.quaternary)
      if let picture { Image(uiImage: picture).resizable().scaledToFill() }
    }
    .frame(width: side, height: side)
    .clipShape(.circle)
    .task {
      guard picture == nil, let data = await faces.face(face, of: person.ref) else { return }
      picture = await UIImage(data: data)?.byPreparingForDisplay()
      loaded(data)
    }
  }
}

// MARK: elsewhere

/// A row of people for the Library, with space people. `all` opens the page.
public struct PeopleShelf: View {
  let model: PeopleModel
  let all: () -> Void
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .body) private var face: CGFloat = 64

  public init(_ model: PeopleModel, all: @escaping () -> Void) {
    self.model = model
    self.all = all
  }

  public var body: some View {
    let people = Array(model.list.people.prefix(12))
    // The Library's other shelves' title and spacing.
    VStack(alignment: .leading, spacing: 0) {
      if people.isEmpty {
        // Nobody yet: no title over nothing, as Android's shelf. Something to hang the reading on, which reaches no view otherwise.
        Color.clear.frame(height: 0).accessibilityHidden(true)
      } else {
        ShelfTitle(strings(S.people), more: all)
        ScrollView(.horizontal, showsIndicators: false) {
          LazyHStack(alignment: .top, spacing: 14) {
            ForEach(people) { person in
              Button { model.book.hooks.open?(person.ref) } label: {
                FaceCell(person.hasName ? person.name : "", side: face) { FaceView(model.book.faces, person: person, side: face) }
              }
              .buttonStyle(.plain)
              .accessibilityLabel(PeopleText(strings: strings).label(person))
            }
          }
          .padding(.horizontal, 18)
        }
        .scrollClipDisabled()
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .task { model.appear() }
  }
}

/// Who is on a photo, in its details. Read-only on somebody else's photo. Tapping the person the viewer was opened
/// from goes back instead of opening them again.
public struct PhotoPeopleStrip: View {
  let model: PhotoPeopleModel
  let asset: RemoteId?
  let owner: RemoteId?
  /// The day it was taken, on its own clock, for ages.
  let takenOn: BirthDay?
  let cameFrom: PersonRef?
  let back: () -> Void
  @Environment(\.strings) private var strings
  @ScaledMetric(relativeTo: .body) private var face: CGFloat = 72
  @State private var naming: Person?

  public init(
    _ model: PhotoPeopleModel, asset: RemoteId?, owner: RemoteId?, takenOn: BirthDay?, cameFrom: PersonRef?,
    back: @escaping () -> Void
  ) {
    self.model = model
    self.asset = asset
    self.owner = owner
    self.takenOn = takenOn
    self.cameFrom = cameFrom
    self.back = back
  }

  public var body: some View {
    let text = PeopleText(strings: strings)
    // Nothing here asks for the people: a strip with none draws no view, and modifiers of an empty group reach nothing, so it
    // never asked. Whoever shows it calls `model.show` for each photo, as the details do through their section's `shown`.
    Group {
      if !model.people.isEmpty {
        Section(strings(S.people)) {
          ScrollView(.horizontal, showsIndicators: false) {
            HStack(alignment: .top, spacing: 14) {
              ForEach(model.present) { person in avatar(person, text) }
            }
            .padding(.vertical, 4)
          }
          // With all of them in sight there is nothing to scroll, and a swipe is the viewer's: it turns the page.
          .scrollBounceBehavior(.basedOnSize, axes: .horizontal)
        }
      } else if model.failed {
        Section { Text(strings(S.errors_failed_to_load_people)).foregroundStyle(.secondary) }
      }
    }
    .sheet(item: $naming) { person in
      NameSheet(person: person, book: model.book, namesakes: person.ref.space.map { .space($0) } ?? .own) { naming = nil }
    }
  }

  private func avatar(_ person: Person, _ text: PeopleText) -> some View {
    let naming = model.access(person)
    let age = takenOn.flatMap { day in person.birthDate.flatMap { ageAt($0, on: day) } }.map(text.age)
    return VStack(spacing: 4) {
      Button {
        if person.ref == cameFrom.map(model.book.survivor) { back() } else { model.book.hooks.open?(person.ref) }
      } label: {
        FaceView(model.book.faces, person: person, side: face)
      }
      .buttonStyle(.plain)
      .accessibilityLabel([text.label(person), age].compactMap(\.self).joined(separator: ", "))
      .accessibilityHint(strings(S.view_person))
      if person.hasName {
        Text(person.name).font(.caption.weight(.medium)).lineLimit(1)
        if let age { Text(age).font(.caption2).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7) }
      } else if naming.isOffered {
        Button(strings(S.add_a_name)) { self.naming = person }.font(.caption).lineLimit(2).multilineTextAlignment(.center)
          .disabled(naming != .allowed)
      }
    }
    .frame(width: face + 16)
    .contextMenu {
      if person.hasName && naming == .allowed {
        Button(strings(S.edit_name), systemImage: "pencil") { self.naming = person }
      }
    }
  }
}
#endif
