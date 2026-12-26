import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The colours of the pages, which are the web's.
enum RecapInk {
  static let red = Color(rgb: 0xEB5440), yellow = Color(rgb: 0xF6C945), night = Color(rgb: 0x12324A), land = Color(rgb: 0x2B5876)

  static func paper(_ page: RecapPage) -> Color {
    switch page {
    case .cover, .poster, .records: red
    case .count: yellow
    case .days, .cameras: Color(rgb: 0xF3EEE3)
    case .map: night
    case .newPlaces, .returnedPlaces: Color(rgb: 0x2F7F69)
    case .people, .pets: Color(rgb: 0x274B92)
    case .newPeople: Color(rgb: 0x8A3F6D)
    case .hours: Color(rgb: 0x3D2A66)
    default: Color(rgb: 0x111214)
    }
  }

  static func isLight(_ page: RecapPage) -> Bool { [.count, .days, .cameras].contains(page) }
  static func ink(_ page: RecapPage) -> Color { isLight(page) ? Color(rgb: 0x1D1A14) : .white }
}

/// One page of a recap: a big thing to look at, and little to read. Its paper and full photos reach the edges of the
/// screen; what is read stays clear of the status bar and the home indicator.
struct RecapPageView: View {
  let recap: Recap, page: RecapPage, words: RecapWords, pictures: MemoryPictures, face: RecapPorts.Face
  private var tr: Strings { words.strings }
  private var isYear: Bool { recap.year != nil }

  var body: some View {
    ZStack {
      RecapInk.paper(page).ignoresSafeArea(edges: .vertical)
      content.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
    .foregroundStyle(RecapInk.ink(page))
    // Pages are drawn, not scrolled: past this size a headline would push the rest out.
    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("recap-page-\(page.rawValue)")
  }

  @ViewBuilder private var content: some View {
    switch page {
    case .cover: cover
    case .count: count
    case .first: if let first = recap.firstPhoto { full(first, tr(S.recap_first), words.day(first.day)) }
    case .days: days
    case .busiestDay:
      if let busiest = recap.busiestDay, let photo = busiest.photo {
        full(photo, tr(S.recap_busiest_day), words.day(busiest.day), words.joined(words.photos(busiest.count), busiest.city))
      }
    case .map: map
    case .furthest:
      if let place = recap.furthest, let photo = place.photo {
        full(
          photo, tr(S.recap_furthest), [place.city, place.country].compactMap { $0 }.joined(separator: ", "),
          words.joined(words.photos(place.count), place.kilometers.map { tr(S.recap_from_home, ["distance": .text(words.distance($0))]) }))
      }
    case .newPlaces:
      places(recap.newPlaces, tr(S.recap_new_places), tr(S.recap_new_places_count, ["count": .number(recap.newPlaceCount)])) {
        $0.firstDay.map { words.month($0.month) } ?? ""
      }
    case .returnedPlaces:
      places(recap.returnedPlaces, tr(S.recap_returned_places), "") { tr(S.recap_years, ["count": .number($0.years.count)]) }
    case .people: people(recap.people, tr(S.recap_people), "", isOne: isYear) { words.photos($0.count) }
    case .pets: people(recap.pets, tr(S.recap_pets), "") { words.photos($0.count) }
    case .newPeople:
      people(recap.newPeople, tr(S.recap_new_people), tr(S.recap_new_people_count, ["count": .number(recap.newPeopleCount)])) {
        $0.firstDay.map { words.month($0.month) } ?? ""
      }
    case .pair:
      if let pair = recap.pair, let photo = pair.photo {
        full(
          photo, tr(S.recap_pair), tr(S.memory_people_together_title, ["nameA": .text(pair.people[0].name), "nameB": .text(pair.people[1].name)]),
          tr(S.recap_together, ["count": .number(pair.count)]))
      }
    case .group:
      if let group = recap.biggestGroup {
        full(group.photo, tr(S.recap_group), tr(S.recap_people_count, ["count": .number(group.people)]), words.day(group.photo.day))
      }
    case .hours: hours
    case .records: records
    case .cameras: cameras
    case .milestones: milestones
    case .ends: ends
    case .periods: periods
    case .colors: colors
    case .poster: poster
    }
  }

  // MARK: Parts

  private func heading(_ text: String) -> some View { Text(text).font(.title3.weight(.bold)).fixedSize(horizontal: false, vertical: true) }

  private func big(_ text: String, _ size: Double = 48) -> some View {
    Text(text).font(.system(size: size, weight: .heavy)).kerning(-size * 0.03).minimumScaleFactor(0.5).lineLimit(3)
  }

  private func note(_ text: String) -> some View { Text(text).font(.callout.weight(.semibold)).fixedSize(horizontal: false, vertical: true) }

  /// Clear of the marks and buttons at the top, and of the bottom.
  private func text(@ViewBuilder _ content: () -> some View) -> some View {
    VStack(alignment: .leading, spacing: 0) { content() }.padding(EdgeInsets(top: 72, leading: 24, bottom: 72, trailing: 24))
      .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
  }

  private func full(_ photo: RecapPhoto, _ heading: String, _ title: String, _ text: String = "") -> some View {
    ZStack {
      RecapPicture(photo: photo, size: .screen, pictures: pictures).modifier(Zooms()).clipped().ignoresSafeArea(edges: .vertical)
      LinearGradient(
        stops: [.init(color: .black.opacity(0.5), location: 0), .init(color: .clear, location: 0.4), .init(color: .black.opacity(0.75), location: 1)],
        startPoint: .top, endPoint: .bottom
      )
      .ignoresSafeArea(edges: .vertical)
      self.text {
        self.heading(heading)
        Spacer()
        VStack(alignment: .leading, spacing: 12) {
          big(title)
          if !text.isEmpty { note(text) }
        }
        .modifier(Arrives())
      }
    }
  }

  private var cover: some View {
    ZStack {
      GeometryReader { box in
        let side = box.size.width * 0.56
        // Where the middles are, as shares of the page, and how they lean.
        let places: [(x: Double, y: Double, turn: Double)] = [(0.22, 0.22, -6), (0.78, 0.28, 5), (0.32, 0.46, 4), (0.76, 0.55, -4)]
        ForEach(Array(zip(recap.spread(4), places).enumerated()), id: \.offset) { k, one in
          RecapPicture(photo: one.0, size: .screen, pictures: pictures)
            .frame(width: side, height: side)
            .clipShape(.rect(cornerRadius: 16, style: .continuous))
            .shadow(color: .black.opacity(0.33), radius: 9, y: 6)
            .rotationEffect(.degrees(one.1.turn))
            .modifier(Arrives(after: Double(k) * 0.14, from: -40))
            .position(x: box.size.width * one.1.x, y: box.size.height * one.1.y)
        }
      }
      text {
        Spacer()
        big(words.title(recap.year), 60)
        if !isYear, let first = recap.firstPhoto { note(tr(S.recap_since, ["date": .text(words.day(first.day))])).padding(.top, 12) }
      }
    }
  }

  private var count: some View {
    text {
      big(words.number(recap.count), 72).lineLimit(1)
      VStack(alignment: .leading, spacing: 2) {
        Text(tr(S.recap_count, ["count": .number(recap.count)]))
        if let busiest = recap.busiestPeriod {
          Text(tr(S.recap_busiest_period, ["period": .text(words.period(recap.periods[busiest].period))]))
        }
        if let change = words.change(recap) { Text(change) }
      }
      .font(.title3.weight(.bold))
      Spacer(minLength: 24)
      let most = Double(recap.periods.map(\.count).max() ?? 1), every = isYear ? 1 : max(1, (recap.periods.count + 5) / 6)
      GeometryReader { box in
        HStack(alignment: .bottom, spacing: 4) {
          ForEach(Array(recap.periods.enumerated()), id: \.offset) { k, period in
            VStack(spacing: 4) {
              UnevenRoundedRectangle(topLeadingRadius: 6, topTrailingRadius: 6).fill(k == recap.busiestPeriod ? RecapInk.red : RecapInk.ink(.count))
                .frame(height: max(0, (box.size.height - 22) * Double(period.count) / max(most, 1)))
                .modifier(Grows(anchor: .bottom, after: Double(k) * 0.04))
              Text(k % every == 0 ? isYear ? words.period(period.period, .narrow) : "’" + String("\(period.period)".suffix(2)) : " ")
                .font(.caption2.weight(.bold)).fixedSize().frame(height: 18)
            }
            .frame(maxWidth: .infinity)
          }
        }
        .frame(maxHeight: .infinity, alignment: .bottom)
      }
      .frame(maxHeight: 300)
      .accessibilityHidden(true)
    }
  }

  private var days: some View {
    text {
      heading(tr(S.recap_days, ["count": .number(recap.dayCount)]))
      if let streak = recap.longestStreak, streak > 1 { heading(tr(S.recap_streak, ["count": .number(streak)])) }
      let dots = recap.dots
      Canvas { context, size in
        let across = 19, step = size.width / Double(across), side = step * 0.72
        for (k, isTaken) in dots.enumerated() {
          let dot = CGRect(x: Double(k % across) * step, y: Double(k / across) * step, width: side, height: side)
          context.fill(Path(ellipseIn: dot), with: .color(isTaken ? RecapInk.ink(.days) : .black.opacity(0.1)))
        }
      }
      .aspectRatio(19.0 / 20, contentMode: .fit)
      .padding(.top, 32)
      .accessibilityHidden(true)
      Spacer(minLength: 16)
      note(tr(S.recap_days_hint))
    }
  }

  private var map: some View {
    ZStack {
      RecapMapView(recap: recap).accessibilityHidden(true)
      text {
        Spacer()
        let said = words.travels(recap)
        big(said.title)
        note(said.text).padding(.top, 12)
      }
    }
  }

  private func row(_ picture: some View, _ name: String, _ value: String, _ k: Int) -> some View {
    HStack(spacing: 12) {
      picture.frame(width: 56, height: 56).clipShape(.circle)
      Text(name).font(.title3.weight(.bold)).lineLimit(1)
      Spacer(minLength: 8)
      Text(value).font(.subheadline.weight(.semibold)).lineLimit(1).layoutPriority(1)
    }
    .modifier(Arrives(after: Double(k) * 0.09))
  }

  private func places(_ all: [RecapPlace], _ title: String, _ note: String, value: @escaping (RecapPlace) -> String) -> some View {
    text {
      heading(title).padding(.bottom, 32)
      VStack(spacing: 16) {
        ForEach(Array(all.prefix(6).enumerated()), id: \.offset) { k, place in
          if let photo = place.photo { row(RecapPicture(photo: photo, size: .card, pictures: pictures), place.city ?? "", value(place), k) }
        }
      }
      Spacer(minLength: 16)
      self.note(note)
    }
  }

  /// `isOne`: the first of them alone, as large as the page.
  private func people(_ all: [RecapPerson], _ title: String, _ note: String, isOne: Bool = false, value: @escaping (RecapPerson) -> String) -> some View {
    text {
      heading(title).padding(.bottom, 32)
      if let top = all.first, isOne || all.count == 1 {
        RecapFace(person: top, load: face).padding(.horizontal, 36).modifier(Arrives(from: -40))
        Spacer(minLength: 16)
        VStack(spacing: 12) {
          big(top.name).multilineTextAlignment(.center)
          self.note(words.joined(words.photos(top.count), words.days(top.days)))
        }
        .frame(maxWidth: .infinity)
        .modifier(Arrives())
      } else {
        VStack(spacing: 16) {
          ForEach(Array(all.prefix(6).enumerated()), id: \.element.id) { k, person in row(RecapFace(person: person, load: face), person.name, value(person), k) }
        }
        Spacer(minLength: 16)
        self.note(note)
      }
    }
  }

  private var hours: some View {
    text {
      heading(tr(S.recap_hours))
      Spacer()
      let busiest = recap.busiestHour ?? 0, most = Double(recap.hours.max() ?? 1)
      ZStack {
        Canvas { context, size in
          let unit = min(size.width, size.height) / 220
          context.translateBy(x: size.width / 2, y: size.height / 2)
          for (hour, count) in recap.hours.enumerated() {
            var line = Path()
            line.move(to: CGPoint(x: 0, y: -46 * unit))
            line.addLine(to: CGPoint(x: 0, y: -(52 + Double(count) / max(most, 1) * 50) * unit))
            context.stroke(
              line.applying(CGAffineTransform(rotationAngle: Double(hour) * .pi / 12)),
              with: .color(hour == busiest ? RecapInk.yellow : Color(rgb: 0xD8D3EE)), style: StrokeStyle(lineWidth: 8 * unit, lineCap: .round))
          }
        }
        Text(words.hour(busiest)).font(.title2.weight(.heavy)).lineLimit(1).minimumScaleFactor(0.5).frame(width: 96)
      }
      .aspectRatio(1, contentMode: .fit)
      .accessibilityHidden(true)
      Spacer()
      note(tr(S.recap_hours_hint, ["time": .text(words.hour(busiest))]))
    }
  }

  private var records: some View {
    text {
      big(tr(S.recap_records)).padding(.bottom, 40)
      VStack(alignment: .leading, spacing: 28) {
        ForEach(Array(words.records(recap).enumerated()), id: \.offset) { k, record in
          VStack(alignment: .leading, spacing: 4) {
            big(record.value, 36).lineLimit(1)
            note(record.label)
          }
          .modifier(Arrives(after: Double(k) * 0.12))
        }
      }
    }
  }

  private var cameras: some View {
    text {
      heading(tr(S.recap_cameras)).padding(.bottom, 40)
      let most = Double(recap.cameras.map(\.count).max() ?? 1)
      VStack(spacing: 24) {
        ForEach(Array(recap.cameras.prefix(6).enumerated()), id: \.offset) { k, camera in
          VStack(spacing: 8) {
            HStack {
              Text(camera.name).lineLimit(1)
              Spacer(minLength: 12)
              Text(words.number(camera.count))
            }
            .font(.headline)
            GeometryReader { box in
              Capsule().fill(k == 0 ? RecapInk.red : RecapInk.ink(.cameras))
                .frame(width: max(16, box.size.width * Double(camera.count) / max(most, 1)))
                .modifier(Grows(anchor: .leading, after: Double(k) * 0.08))
            }
            .frame(height: 16)
            .accessibilityHidden(true)
          }
        }
      }
    }
  }

  private func strip(_ photo: RecapPhoto, _ title: String, _ text: String, _ k: Int) -> some View {
    RecapPicture(photo: photo, size: .screen, pictures: pictures)
      .overlay { LinearGradient(colors: [.black.opacity(0.65), .clear], startPoint: .bottomLeading, endPoint: .topTrailing) }
      .overlay(alignment: .bottomLeading) {
        VStack(alignment: .leading, spacing: 2) {
          if !title.isEmpty { big(title, 30).lineLimit(1) }
          note(text)
        }
        .foregroundStyle(.white)
        .padding(16)
      }
      .clipShape(.rect(cornerRadius: 16, style: .continuous))
      .modifier(Arrives(after: Double(k) * 0.12))
  }

  private var milestones: some View {
    text {
      big(tr(S.recap_milestones)).padding(.bottom, 32)
      VStack(spacing: 12) {
        ForEach(Array(recap.milestones.suffix(5).enumerated()), id: \.offset) { k, one in
          strip(one.photo, tr(S.recap_milestone, ["number": .text(words.number(one.number))]), words.day(one.photo.day), k)
        }
      }
    }
  }

  private var ends: some View {
    text {
      heading(tr(S.recap_ends)).padding(.bottom, 32)
      VStack(spacing: 12) {
        ForEach(Array([recap.firstPhoto, recap.lastPhoto].compactMap { $0 }.enumerated()), id: \.offset) { k, photo in
          strip(photo, "", words.day(photo.day), k)
        }
      }
    }
  }

  private var periods: some View {
    text {
      heading(tr(isYear ? S.recap_periods_year : S.recap_periods_all_time)).padding(.bottom, 24)
      let all = Array(recap.periods.suffix(28)), across = all.count > 12 ? 4 : 3
      Grid(horizontalSpacing: 8, verticalSpacing: 8) {
        ForEach(Array(stride(from: 0, to: all.count, by: across)), id: \.self) { start in
          GridRow {
            ForEach(start..<start + across, id: \.self) { k in
              if all.indices.contains(k) {
                Color.white.opacity(0.1)
                  .overlay { if let photo = all[k].photo { RecapPicture(photo: photo, size: .card, pictures: pictures) } }
                  .overlay(alignment: .bottomLeading) {
                    Text(words.period(all[k].period, .abbreviated)).font(.caption.weight(.bold)).foregroundStyle(.white)
                      .shadow(color: .black.opacity(0.7), radius: 3).padding(6)
                  }
                  .clipShape(.rect(cornerRadius: 12, style: .continuous))
                  .modifier(Arrives(after: Double(k) * 0.04))
              } else {
                Color.clear
              }
            }
          }
        }
      }
    }
  }

  private var colors: some View {
    ZStack(alignment: .bottom) {
      GeometryReader { box in
        HStack(alignment: .bottom, spacing: 0) {
          ForEach(Array(recap.colors.enumerated()), id: \.offset) { k, color in
            Color(rgb: color).frame(height: box.size.height * Double(58 + k * 29 % 42) / 150).modifier(Grows(anchor: .bottom, after: Double(k) * 0.06))
          }
        }
        .frame(maxHeight: .infinity, alignment: .bottom)
      }
      .ignoresSafeArea(edges: .bottom)
      .accessibilityHidden(true)
      text { big(tr(S.recap_colors)) }
    }
  }

  private var poster: some View {
    RecapPoster(recap: recap, words: words) { RecapPicture(photo: $0, size: .screen, pictures: pictures) }
      .rotationEffect(.degrees(2))
      .shadow(color: .black.opacity(0.35), radius: 16, y: 8)
      .modifier(Arrives(from: -40))
      .padding(24)
      .frame(maxWidth: .infinity, maxHeight: .infinity)
  }
}

/// The picture at the end, on the page and in the file that is shared.
struct RecapPoster<Picture: View>: View {
  let recap: Recap, words: RecapWords
  /// None in the picture that is shared: a JPEG has no see-through corners.
  var corner = 16.0
  @ViewBuilder let picture: (RecapPhoto) -> Picture

  var body: some View {
    let photos = recap.spread(6)
    VStack(spacing: 0) {
      GeometryReader { box in
        let gap = 8.0, cell = (box.size.width - 2 * gap) / 3
        // A large one, and up to five around it.
        let cells: [(column: Int, row: Int, span: Int)] = [(0, 0, 2), (2, 0, 1), (2, 1, 1), (0, 2, 1), (1, 2, 1), (2, 2, 1)]
        ForEach(Array(zip(photos, cells).enumerated()), id: \.offset) { _, one in
          let side = cell * Double(one.1.span) + gap * Double(one.1.span - 1)
          picture(one.0).frame(width: side, height: side).clipShape(.rect(cornerRadius: 8, style: .continuous))
            .offset(x: Double(one.1.column) * (cell + gap), y: Double(one.1.row) * (cell + gap))
        }
      }
      .aspectRatio(1, contentMode: .fit)
      HStack(alignment: .lastTextBaseline) {
        Text(recap.year.map { "\($0)" } ?? words.title(nil)).font(.system(size: 30, weight: .heavy)).kerning(-0.8)
        Spacer(minLength: 12)
        VStack(alignment: .trailing, spacing: 0) {
          Text(words.photos(recap.count))
          if recap.countryCount > 0 { Text(words.countries(recap.countryCount)) }
        }
        .font(.footnote.weight(.bold))
      }
      .lineLimit(1)
      .padding(EdgeInsets(top: 24, leading: 4, bottom: 4, trailing: 4))
    }
    .padding(12)
    .foregroundStyle(Color(rgb: 0x171717))
    .background(.white, in: .rect(cornerRadius: corner, style: .continuous))
  }
}

/// The places lie above what the page says, and the coasts go on to its edges.
private struct RecapMapView: View {
  let recap: Recap
  private static let labels = 5
  /// What the page says under the places.
  private static let words = 150.0

  var body: some View {
    GeometryReader { page in
      Canvas { context, _ in
        context.translateBy(x: 0, y: page.safeAreaInsets.top)
        let room = CGSize(width: page.size.width, height: page.size.height - Self.words)
        let map = RecapMap([recap.home].compactMap { $0 } + recap.places, in: room)
        context.fill(Path(map.land(RecapMap.coasts)), with: .color(RecapInk.land))
        let away = recap.places.filter { !$0.isSamePlace(as: recap.home) }, home = recap.home.map { map.point($0) }
        if let home {
          for place in away { context.stroke(Path(RecapMap.way(from: home, to: map.point(place))), with: .color(RecapInk.yellow), style: StrokeStyle(lineWidth: 2, lineCap: .round)) }
        }
        for place in away {
          let at = map.point(place)
          context.fill(Path(ellipseIn: CGRect(x: at.x - 4.5, y: at.y - 4.5, width: 9, height: 9)), with: .color(RecapInk.yellow))
        }
        let named = away.prefix(Self.labels).compactMap { place in place.city.map { (name: $0, at: map.point(place)) } }
        for ((city, at), side) in zip(named, RecapMap.labels(named, home: home, width: room.width)) {
          guard let side else { continue }
          let isLeft = side == .left
          var label = context
          label.addFilter(.shadow(color: RecapInk.night, radius: 2))
          label.draw(Text(city).font(.system(size: 13, weight: .bold)).foregroundStyle(.white), at: CGPoint(x: at.x + (isLeft ? -9 : 9), y: at.y), anchor: isLeft ? .trailing : .leading)
        }
        if let home { context.fill(Path(ellipseIn: CGRect(x: home.x - 6, y: home.y - 6, width: 12, height: 12)), with: .color(.white)) }
      }
      .ignoresSafeArea(edges: .vertical)
    }
  }
}

// MARK: How things come in

/// From a little below, or above, once the page is there.
private struct Arrives: ViewModifier {
  var after = 0.0, from = 24.0
  @State private var isThere = false
  @Environment(\.motionPolicy) private var motion

  func body(content: Content) -> some View {
    content.opacity(isThere || motion.reduced ? 1 : 0).offset(y: isThere || motion.reduced ? 0 : from)
      .onAppear { withAnimation(RecapMotion.arrive.delay(after)) { isThere = true } }
  }
}

private struct Grows: ViewModifier {
  let anchor: UnitPoint
  var after = 0.0
  @State private var isThere = false
  @Environment(\.motionPolicy) private var motion

  func body(content: Content) -> some View {
    let isUp = isThere || motion.reduced
    content.scaleEffect(x: anchor == .leading && !isUp ? 0 : 1, y: anchor == .bottom && !isUp ? 0 : 1, anchor: anchor)
      .onAppear { withAnimation(RecapMotion.grow.delay(after)) { isThere = true } }
  }
}

/// Slowly, for as long as the page is up.
private struct Zooms: ViewModifier {
  @State private var isThere = false
  @Environment(\.motionPolicy) private var motion

  func body(content: Content) -> some View {
    content.scaleEffect(motion.reduced ? 1 : isThere ? 1.12 : 1.02)
      .onAppear { withAnimation(RecapMotion.drift) { isThere = true } }
  }
}
