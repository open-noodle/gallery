#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The rules: the user's own, and those everybody has.
struct RulesScreen: View {
  private struct Editing: Identifiable {
    let id = UUID()
    let rule: CreationRule?
  }

  @State private var model: RulesModel
  @State private var editing: Editing?
  @State private var deleting: CreationRule?
  @Environment(\.strings) private var tr

  init(_ ports: CreationPorts) { _model = State(initialValue: RulesModel(ports)) }

  var body: some View {
    List {
      Section {
        Text(tr(S.creation_rules_hint)).font(.subheadline).foregroundStyle(.secondary)
        if !model.ports.hasMemories() { Notice(tr(S.creation_rules_off)).accessibilityIdentifier("creation-rules-off") }
        if let problem = model.problem { Notice(tr(problem), .problem).accessibilityIdentifier("creation-rules-problem") }
      }
      .listRowBackground(Color.clear).listRowSeparator(.hidden)
      if model.rules == nil, model.problem == nil { ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear) }
      if !model.own.isEmpty { Section(tr(S.creation_rules_own)) { ForEach(model.own, content: row) } }
      if !model.fixed.isEmpty { Section(tr(S.creation_rules_fixed)) { ForEach(model.fixed, content: row) } }
    }
    .navigationTitle(tr(S.creation_rules)).inlineTitle()
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Button(tr(S.creation_rule_new), systemImage: "plus") { editing = Editing(rule: nil) }.accessibilityIdentifier("creation-rule-new")
          .disabled(model.rules == nil)
      }
    }
    .task { await model.load() }
    .refreshable { await model.load() }
    .sheet(item: $editing) { now in RuleScreen(RuleEditor(model.ports, now.rule, makes: model.makes), model.ports) { model.put($0) } }
    .alert(
      tr(S.creation_rule_delete_confirm, ["name": .text(deleting?.name ?? "")]), isPresented: Binding { deleting != nil } set: { if !$0 { deleting = nil } },
      presenting: deleting
    ) { rule in
      Button(tr(S.delete), role: .destructive) { Task { await model.delete(rule) } }
      Button(tr(S.cancel), role: .cancel) {}
    }
  }

  @ViewBuilder private func row(_ rule: CreationRule) -> some View {
    let words = CreationWords(tr), isOwn = rule.fixedKey == nil
    HStack(spacing: 12) {
      if isOwn {
        Button { editing = Editing(rule: rule) } label: { text(rule, words) }.buttonStyle(.plain)
          .accessibilityHint(tr(S.edit)).accessibilityIdentifier("creation-rule-edit")
      } else {
        text(rule, words)
      }
      Toggle(words.name(rule), isOn: Binding { rule.isOn } set: { isOn in Task { await model.turn(rule, on: isOn) } })
        .labelsHidden().accessibilityIdentifier("creation-rule-switch")
    }
    .swipeActions {
      if isOwn {
        Button(tr(S.delete), systemImage: "trash") { deleting = rule }.tint(.red)
        Button(tr(S.edit), systemImage: "pencil") { editing = Editing(rule: rule) }
      }
    }
    .contextMenu {
      if isOwn {
        Button(tr(S.edit), systemImage: "pencil") { editing = Editing(rule: rule) }
        Button(tr(S.delete), systemImage: "trash", role: .destructive) { deleting = rule }
      }
    }
  }

  private func text(_ rule: CreationRule, _ words: CreationWords) -> some View {
    VStack(alignment: .leading, spacing: 3) {
      Text(words.name(rule)).font(.body.weight(.medium))
      Text(words.line(rule)).font(.footnote).foregroundStyle(.secondary)
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .contentShape(.rect)
  }
}

/// One rule while it is written. What it would make now is shown as it changes.
struct RuleScreen: View {
  @State private var editor: RuleEditor
  @State private var image: DrawnCreation?
  @State private var person: Person?
  @State private var picks = false
  private let ports: CreationPorts, done: (CreationRule) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss

  init(_ editor: RuleEditor, _ ports: CreationPorts, done: @escaping (CreationRule) -> Void) {
    _editor = State(initialValue: editor)
    (self.ports, self.done) = (ports, done)
  }

  private var kind: String { tr(editor.recipe.when.words) }

  var body: some View {
    NavigationStack {
      Form {
        if let problem = editor.problem { Section { Notice(tr(problem), .problem).accessibilityIdentifier("creation-rule-problem") } }
        Section {
          picker(S.creation_rule_when, Binding { editor.recipe.when } set: { editor.recipe.wait(for: $0) }, Creation.When.allCases) { $0.words }
            .accessibilityIdentifier("creation-rule-when")
          if editor.recipe.when == .person { personRow }
          if editor.recipe.when == .words { wordsField }
          picker(S.creation_rule_make, $editor.recipe.make, editor.makes) { $0.words }
          if editor.hasLook {
            picker(S.creation_rule_look, $editor.recipe.look, CreationLook.allCases) { $0.words }.accessibilityIdentifier("creation-rule-look")
          }
          picker(S.creation_rule_often, $editor.often, Creation.Often.allCases) { $0.words }
        }
        Section(tr(S.name)) {
          TextField(tr(S.name), text: $editor.name, prompt: Text(editor.finalName(kind)))
            .onChange(of: editor.name) { editor.name = String(editor.name.prefix(CreationRule.longestName)) }
            .accessibilityIdentifier("creation-rule-name")
        }
        Section(tr(S.creation_rule_preview)) { preview.listRowInsets(EdgeInsets()).listRowBackground(Color.clear) }
      }
      .scrollDismissesKeyboard(.interactively)
      .navigationTitle(tr(editor.isNew ? S.creation_rule_new : S.creation_rule_edit)).inlineTitle()
      .toolbar {
        CancelButton { dismiss() }
        ConfirmButton(tr(S.save), isEnabled: editor.canSave, isBusy: editor.isSaving) {
          Task {
            guard let rule = await editor.save(kind) else { return Haptics.shared.play(.reject) }
            done(rule)
            dismiss()
          }
        }
      }
      .navigationDestination(isPresented: $picks) {
        PersonPicker(ports) { chosen in
          person = chosen
          editor.choose(chosen.ref.id, name: chosen.hasName ? chosen.name : nil)
          picks = false
        }
      }
      .task(id: editor.wanted) { await editor.look() }
      .task { await findPerson() }
    }
    .interactiveDismissDisabled(editor.isSaving)
  }

  /// Of a rule that has one already.
  private func findPerson() async {
    guard person == nil, let id = editor.recipe.person, let found = try? await ports.people().first(where: { $0.ref.id == id }) else { return }
    person = found
    editor.choose(id, name: found.hasName ? found.name : nil)
  }

  private func picker<Value: Hashable>(
    _ title: StringKey, _ value: Binding<Value>, _ all: [Value], _ words: @escaping (Value) -> StringKey
  ) -> some View {
    // A picker of its own puts the value beside the title and cuts the longer ones in the middle.
    Menu {
      Picker(tr(title), selection: value) { ForEach(all, id: \.self) { Text(tr(words($0))).tag($0) } }.pickerStyle(.inline).labelsHidden()
    } label: {
      HStack(spacing: 12) {
        VStack(alignment: .leading, spacing: 2) {
          Text(tr(title)).foregroundStyle(Color.primary)
          Text(tr(words(value.wrappedValue))).font(.subheadline).foregroundStyle(Color.secondary)
        }
        .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
        Spacer(minLength: 0)
        Image(systemName: "chevron.up.chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(Color.secondary).accessibilityHidden(true)
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain).accessibilityElement(children: .ignore).accessibilityLabel(tr(title)).accessibilityValue(tr(words(value.wrappedValue)))
    .accessibilityAddTraits(.isButton)
  }

  private var personRow: some View {
    Button { picks = true } label: {
      LabeledContent(tr(S.creation_rule_person)) {
        HStack(spacing: 8) {
          if let person {
            ports.face(person, 30)
            Text(person.hasName ? person.name : tr(S.no_name))
          } else {
            Text(tr(S.select_person))
          }
          Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary).accessibilityHidden(true)
        }
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain).accessibilityIdentifier("creation-rule-person")
  }

  private var wordsField: some View {
    VStack(alignment: .leading, spacing: 4) {
      Text(tr(S.creation_rule_words)).font(.footnote).foregroundStyle(.secondary).accessibilityHidden(true)
      TextField(tr(S.creation_rule_words), text: Binding { editor.recipe.words ?? "" } set: { editor.recipe.words = $0 }, prompt: Text(tr(S.creation_rule_words_example)))
        .onChange(of: editor.recipe.words) {
          if let words = editor.recipe.words, words.count > CreationRule.longestWords { editor.recipe.words = String(words.prefix(CreationRule.longestWords)) }
        }
      .accessibilityIdentifier("creation-rule-words")
    }
  }

  @ViewBuilder private var preview: some View {
    let now = editor.preview
    Group {
      if case let .found(picture) = now {
        CreationArt(image: image, label: tr(S.creation_rule_preview))
          .task(id: picture) {
            guard let drawn = await editor.draw(picture), !Task.isCancelled else { return }
            image = drawn
          }
      } else {
        RoundedRectangle(cornerRadius: Corner.large, style: .continuous).fill(.fill.tertiary).aspectRatio(2, contentMode: .fit)
          .overlay {
            switch now {
            case .looking: ProgressView()
            case .nothing: Text(tr(S.creation_rule_preview_none)).font(.subheadline).multilineTextAlignment(.center).padding(24)
            case .none, .found: EmptyView()
            }
          }
          .onAppear { image = nil }
      }
    }
    .frame(maxWidth: 420).frame(maxWidth: .infinity)
    .accessibilityIdentifier("creation-rule-preview")
  }
}

/// One of the user's own people or pets: a space's belong to everybody there, and a rule finds only the user's own photos.
private struct PersonPicker: View {
  private let ports: CreationPorts, choose: (Person) -> Void
  @State private var people: [Person]?
  @State private var problem: StringKey?
  @State private var text = ""
  @Environment(\.strings) private var tr

  init(_ ports: CreationPorts, choose: @escaping (Person) -> Void) { (self.ports, self.choose) = (ports, choose) }

  var body: some View {
    let shown = (people ?? []).filter { text.isEmpty || $0.name.localizedStandardContains(text) }
    ScrollView {
      if let problem { Notice(tr(problem), .problem).padding(18) }
      if people == nil, problem == nil { ProgressView().padding(.top, 80) }
      if people != nil, shown.isEmpty { Text(tr(S.no_people_found)).foregroundStyle(.secondary).padding(.top, 60) }
      LazyVGrid(columns: [GridItem(.adaptive(minimum: 88), spacing: 12, alignment: .top)], spacing: 18) {
        ForEach(shown) { person in
          Button { choose(person) } label: {
            VStack(spacing: 6) {
              ports.face(person, 76)
              Text(person.hasName ? person.name : tr(S.no_name)).font(.caption).lineLimit(1)
                .foregroundStyle(person.hasName ? .primary : .secondary)
            }
          }
          .buttonStyle(PressStyle())
          .accessibilityLabel(person.hasName ? person.name : tr(S.no_name)).accessibilityIdentifier("creation-person")
        }
      }
      .padding(18)
    }
    .searchable(text: $text, prompt: tr(S.filter_search_people))
    .navigationTitle(tr(S.select_person)).inlineTitle()
    .task {
      do { people = try await ports.people() } catch { problem = CreateModel.words(error) }
    }
  }
}
#endif
