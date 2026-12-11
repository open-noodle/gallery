#if canImport(UIKit)
import CoreModel
import Foundation
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

// The pickers of the widgets that have their own (search spec 6.5): People, When, Places and Text. Their contents are the
// sheet models of `CoreModel/Search` over the options already loaded; nothing here asks the server.

/// Faces in four columns, the chosen first, ringed with a tick; All, People and Pets where the scope has pets; the Recent
/// row; a sort by most photographed or by name.
struct PeoplePicker: View {
  let c: PickerContext
  @Environment(\.strings) private var tr
  @ScaledMetric(relativeTo: .body) private var side: CGFloat = 60

  var body: some View {
    let people = c.options.lists.people
    let sheet = PeopleSheet(
      people, filters: c.filters, fixed: c.model.fixedPerson, recentIds: c.model.recentPeople(), prefs: c.model.prefs,
      typed: c.typed)
    let chosen = [sheet.fixed].compactMap(\.self) + sheet.selected
    ScrollView {
      VStack(alignment: .leading, spacing: 18) {
        if sheet.showsType {
          FilterRow(
            tr(S.filter_people_by), selection: Binding(get: { c.model.prefs.peopleType }, set: { c.model.prefs.peopleType = $0 }),
            values: SearchSheetPrefs.PeopleType.allCases, identifier: "people-type"
          ) { type in
            switch type {
            case .all: tr(S.all)
            case .people: tr(S.people)
            case .pets: tr(S.pets)
            }
          }
        }
        if !sheet.recent.isEmpty {
          VStack(alignment: .leading, spacing: 8) {
            Text(tr(S.recent)).font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
            ScrollView(.horizontal, showsIndicators: false) {
              LazyHStack(alignment: .top, spacing: 14) { ForEach(sheet.recent, id: \.person.filterId) { cell($0, chosen: false) } }
            }
            .scrollClipDisabled()
          }
        }
        if people == nil {
          LazyVGrid(columns: columns, spacing: 14) {
            ForEach(0..<8, id: \.self) { _ in Skeleton().clipShape(.circle).frame(width: side, height: side) }
          }
        } else if chosen.isEmpty && sheet.matches.isEmpty {
          ContentUnavailableView.search(text: c.typed)
        } else {
          if chosen.count >= 2 {
            Text(tr(S.search_mode_people_selected_hint)).font(.footnote).foregroundStyle(.secondary)
          }
          // One list, the chosen first: a person who is chosen becomes another cell, ringed, not the one that was there.
          let cells = chosen.map { person in
            Cell(option: SearchPersonOption(person, count: people?.first { $0.person.filterId == person.filterId }?.count), chosen: true,
                 fixed: person.filterId == sheet.fixed?.filterId)
          } + sheet.matches.map { Cell(option: $0, chosen: false, fixed: false) }
          LazyVGrid(columns: columns, alignment: .center, spacing: 14) {
            ForEach(cells) { cell($0.option, chosen: $0.chosen, fixed: $0.fixed) }
          }
        }
      }
      .padding(.horizontal, 16)
      .padding(.vertical, 8)
    }
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Menu {
          Picker(tr(S.sort_people_by), selection: Binding(get: { c.model.prefs.peopleSort }, set: { c.model.prefs.peopleSort = $0 })) {
            Text(tr(S.search_mode_people_most_photographed)).tag(SearchSheetPrefs.ListSort.count)
            Text(tr(S.search_mode_people_sort_name)).tag(SearchSheetPrefs.ListSort.name)
          }
          .pickerStyle(.inline)
        } label: {
          Label(tr(S.sort_people_by), systemImage: "arrow.up.arrow.down")
        }
        .accessibilityIdentifier("people-sort")
      }
    }
  }

  private struct Cell: Identifiable {
    let option: SearchPersonOption
    let chosen: Bool
    let fixed: Bool
    var id: String { (chosen ? "chosen " : "") + option.person.filterId }
  }

  private var columns: [GridItem] { Array(repeating: GridItem(.flexible(), spacing: 6, alignment: .top), count: 4) }

  private func cell(_ option: SearchPersonOption, chosen: Bool, fixed: Bool = false) -> some View {
    let person = option.person, empty = option.count == 0 && !chosen
    return Button {
      Haptics.shared.play(.tick)
      c.model.select(WidgetOption(id: person.filterId, label: .verbatim(person.name), face: person.profile), in: c.widget)
    } label: {
      FaceCell(person.name.isEmpty ? tr(S.cmdk_unnamed_person) : person.name, side: side, detail: SearchWords.number(option.count, tr)) {
        FaceCircle(model: c.model, profile: person.profile, isPet: option.isPet == true, side: side)
          .padding(chosen ? 3 : 0)
          .overlay { if chosen { Circle().strokeBorder(.tint, lineWidth: 2.5) } }
          .overlay(alignment: .bottomTrailing) {
            if chosen {
              Image(systemName: "checkmark.circle.fill").font(.system(size: 20)).symbolRenderingMode(.palette)
                .foregroundStyle(.white, .tint).background(Circle().fill(.background)).accessibilityHidden(true)
            }
          }
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .disabled(fixed || empty)
    .opacity(empty ? 0.4 : 1)
    .accessibilityAddTraits(chosen ? .isSelected : [])
    .accessibilityIdentifier("person-\(person.name)")
  }
}

/// Today, This week, This month, This year; then the years with counts, each opening its months at once; a range of days of
/// one's own at the bottom. One period at a time.
struct WhenPicker: View {
  let c: PickerContext
  @State private var open: Int?
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    let date = c.filters.date
    List {
      Section {
        Picker(tr(S.search_filter_date), selection: quick) {
          ForEach(SearchQuickRange.allCases, id: \.self) { Text(SearchWords.quick($0, tr)).tag(Optional($0)) }
        }
        .pickerStyle(.segmented)
        .accessibilityIdentifier("when-ranges")
      }
      .listRowBackground(Color.clear)
      .listRowInsets(EdgeInsets())
      Section {
        if let months = c.options.lists.months {
          ForEach(WhenSheet(months).years, id: \.year) { year in
            row(year, months, date)
            if open == year.year { monthsGrid(year, months, date) }
          }
        } else {
          SkeletonRows()
        }
      }
      Section(tr(S.date_range)) {
        DatePicker(tr(S.filter_from), selection: day(\.first), displayedComponents: .date)
        DatePicker(tr(S.filter_to), selection: day(\.last), displayedComponents: .date)
      }
    }
    .onAppear { open = open ?? WhenSheet.initiallyOpen(date) }
    .accessibilityIdentifier("picker-list")
  }

  private var quick: Binding<SearchQuickRange?> {
    Binding(
      get: { if case let .quick(range) = c.filters.date { range } else { nil } },
      set: { range in c.model.filters { $0.date = range.map(SearchDate.quick) } })
  }

  private func row(_ year: WhenSheet.Year, _ months: [SearchMonth], _ date: SearchDate?) -> some View {
    let chosen = date == .year(year.year)
    return HStack(spacing: 12) {
      Button {
        Haptics.shared.play(.tick)
        c.model.filters { $0.date = WhenSheet.toggled(.year(year.year), $0.date) }
      } label: {
        HStack {
          Text(verbatim: "\(year.year)").foregroundStyle(.primary)
          Spacer(minLength: 8)
          Text(SearchWords.number(year.count, tr)).foregroundStyle(.secondary).monospacedDigit()
          Image(systemName: "checkmark").font(.body.weight(.semibold)).foregroundStyle(.tint).opacity(chosen ? 1 : 0)
            .accessibilityHidden(true)
        }
        .contentShape(.rect)
      }
      .buttonStyle(.borderless)
      .tint(.primary)
      .accessibilityAddTraits(chosen ? .isSelected : [])
      .accessibilityIdentifier("year-\(year.year)")
      Button {
        withAnimation(policy.move(Motion.snappy)) { open = open == year.year ? nil : year.year }
      } label: {
        Label(tr(S.search_mode_when_months), systemImage: open == year.year ? "chevron.up" : "chevron.down")
          .labelStyle(.titleAndIcon).font(.footnote.weight(.medium))
      }
      .buttonStyle(.borderless)
      .accessibilityIdentifier("months-\(year.year)")
    }
  }

  /// Twelve cells, those without photos greyed: they open at once, from what is loaded (no spinner between levels).
  private func monthsGrid(_ year: WhenSheet.Year, _ months: [SearchMonth], _ date: SearchDate?) -> some View {
    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 4), spacing: 6) {
      ForEach(1...12, id: \.self) { month in
        let count = months.first { $0.year == year.year && $0.month == month }?.count ?? 0
        let chosen = date == .month(year: year.year, month: month)
        Button {
          Haptics.shared.play(.tick)
          c.model.filters { $0.date = WhenSheet.toggled(.month(year: year.year, month: month), $0.date) }
        } label: {
          VStack(spacing: 1) {
            Text(SearchWords.monthName(month, tr, short: true)).font(.subheadline)
            Text(count > 0 ? SearchWords.number(count, tr) : "–").font(.caption2).monospacedDigit()
              .foregroundStyle(chosen ? AnyShapeStyle(.primary) : AnyShapeStyle(.secondary))
          }
          .frame(maxWidth: .infinity, minHeight: 44)
          .background(RoundedRectangle(cornerRadius: Corner.small).fill(chosen ? AnyShapeStyle(.tint.opacity(0.25)) : AnyShapeStyle(.quaternary)))
          .overlay { if chosen { RoundedRectangle(cornerRadius: Corner.small).strokeBorder(.tint, lineWidth: 1.5) } }
          .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .disabled(count == 0 && !chosen)
        .opacity(count == 0 && !chosen ? 0.4 : 1)
        .accessibilityLabel("\(SearchWords.monthName(month, tr)) \(year.year)")
        .accessibilityValue(SearchWords.number(count, tr))
        .accessibilityAddTraits(chosen ? .isSelected : [])
      }
    }
    .padding(.vertical, 4)
  }

  /// One end of a range of one's own; the other end moves along when they would cross.
  private func day(_ end: KeyPath<SearchDays, CalendarDay?>) -> Binding<Date> {
    Binding(
      get: {
        let days = c.filters.date?.isCustom == true ? c.filters.date?.days(today: c.model.feature.clock.today) : nil
        return (days?[keyPath: end] ?? c.model.feature.clock.today).date
      },
      set: { picked in
        let day = CalendarDay(picked, in: .current)
        c.model.filters { filters in
          filters.date = end == \SearchDays.first ? SearchDate.custom(filters.date, from: day) : SearchDate.custom(filters.date, to: day)
        }
      })
  }
}

extension CalendarDay {
  /// Noon of the day here, so that no zone moves it to another.
  fileprivate var date: Date {
    Calendar.current.date(from: DateComponents(year: year, month: month, day: day, hour: 12)) ?? Date()
  }
}

/// Countries with counts, each opening its cities; what is typed opens a country at the cities it matches. One place.
struct PlacesPicker: View {
  let c: PickerContext
  @State private var opened: Set<String>?
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    let place = c.filters.place
    let open = opened ?? PlacesSheet.initiallyOpen(place)
    let sheet = PlacesSheet(c.options.lists.countries, place: place, open: open, sort: c.model.prefs.placesSort, typed: c.typed)
    List {
      if c.options.lists.countries == nil {
        SkeletonRows()
      } else if sheet.rows.isEmpty {
        ContentUnavailableView.search(text: c.typed).listRowBackground(Color.clear)
      } else {
        ForEach(sheet.rows, id: \.country.name) { row in
          line(row.country.name, row.country.count, chosen: row.isSelected, depth: 0) {
            c.model.filters { $0.place = PlacesSheet.toggled(SearchPlace(country: row.country.name), $0.place) }
          } more: {
            if row.canOpen || (row.country.cities == nil && !c.options.hasCounts) {
              Button {
                withAnimation(policy.move(Motion.snappy)) { opened = open.symmetricDifference([row.country.name]) }
                if row.country.cities == nil { c.model.cities(of: row.country.name) }
              } label: {
                Label(tr(S.search_mode_place_cities), systemImage: row.isOpen ? "chevron.up" : "chevron.down")
                  .labelStyle(.titleAndIcon).font(.footnote.weight(.medium))
              }
              .buttonStyle(.borderless)
              .accessibilityIdentifier("cities-\(row.country.name)")
            }
          }
          if row.isOpen {
            ForEach(row.cities, id: \.name) { city in
              line(city.name, city.count, chosen: place?.country == row.country.name && place?.city == city.name, depth: 1) {
                c.model.filters {
                  $0.place = PlacesSheet.toggled(SearchPlace(country: row.country.name, city: city.name), $0.place)
                }
              } more: { EmptyView() }
            }
          }
        }
      }
    }
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Menu {
          Picker(tr(S.search_sort_title), selection: Binding(get: { c.model.prefs.placesSort }, set: { c.model.prefs.placesSort = $0 })) {
            Text(tr(S.sort_photo_count)).tag(SearchSheetPrefs.ListSort.count)
            Text(tr(S.search_mode_people_sort_name)).tag(SearchSheetPrefs.ListSort.name)
          }
          .pickerStyle(.inline)
        } label: {
          Label(tr(S.sort_photo_count), systemImage: "arrow.up.arrow.down")
        }
        .accessibilityIdentifier("places-sort")
      }
    }
    .accessibilityIdentifier("picker-list")
  }

  private func line(
    _ name: String, _ count: Int?, chosen: Bool, depth: Int, choose: @escaping () -> Void, @ViewBuilder more: () -> some View
  ) -> some View {
    let empty = count == 0 && !chosen
    return HStack(spacing: 12) {
      Button {
        Haptics.shared.play(.tick)
        choose()
      } label: {
        HStack {
          Text(name).foregroundStyle(.primary)
          Spacer(minLength: 8)
          Text(SearchWords.number(count, tr)).foregroundStyle(.secondary).monospacedDigit()
          Image(systemName: "checkmark").font(.body.weight(.semibold)).foregroundStyle(.tint).opacity(chosen ? 1 : 0)
            .accessibilityHidden(true)
        }
        .padding(.leading, depth > 0 ? 24 : 0)
        .contentShape(.rect)
      }
      .buttonStyle(.borderless)
      .tint(.primary)
      .disabled(empty)
      .opacity(empty ? 0.4 : 1)
      .accessibilityAddTraits(chosen ? .isSelected : [])
      .accessibilityIdentifier("place-\(name)")
      more()
    }
  }
}

/// Three texts that can all be set: in the photo, the file name, the description. A text search drops the last two, so they
/// cannot be edited during one (Flutter rule).
struct TextPicker: View {
  let c: PickerContext
  @State private var ocr = ""
  @State private var fileName = ""
  @State private var description = ""
  @Environment(\.strings) private var tr

  var body: some View {
    let canEdit = c.model.session?.state.canEditFileNameAndDescription ?? true
    Form {
      Section {
        field(S.search_mode_text_ocr, $ocr, "text-ocr")
        field(S.filename, $fileName, "text-file").disabled(!canEdit)
        field(S.description, $description, "text-description").disabled(!canEdit)
      } footer: {
        if !canEdit { Text(tr(S.search_mode_text_query_hint)) }
      }
    }
    .onAppear {
      ocr = c.filters.text.ocr ?? ""
      fileName = c.filters.text.fileName ?? ""
      description = c.filters.text.description ?? ""
    }
    .onDisappear(perform: apply)
  }

  private func field(_ title: StringKey, _ text: Binding<String>, _ id: String) -> some View {
    TextField(tr(title), text: text)
      .submitLabel(.search)
      .onSubmit(apply)
      .accessibilityIdentifier(id)
  }

  private func apply() {
    let ocr = ocr, fileName = fileName, description = description
    func kept(_ text: String) -> String? { text.trimmingCharacters(in: .whitespaces).isEmpty ? nil : text }
    let now = SearchText(ocr: kept(ocr), fileName: kept(fileName), description: kept(description))
    guard now != c.filters.text else { return }
    c.model.filters { $0.text = now }
  }
}
#endif
