import CoreModel

// A year of photos, or all of them, in numbers and pictures. The server counts them when they are asked for, from the viewer's
// own timeline, and says which pages are worth showing. Nothing of it is kept here.

public struct RecapPhoto: Hashable, Sendable {
  public let photo: MemoryPhoto
  /// The day it was taken, there.
  public let day: CalendarDay

  public init(_ photo: MemoryPhoto, day: CalendarDay) {
    self.photo = photo
    self.day = day
  }
}

public struct RecapPlace: Hashable, Sendable {
  public var country: String?
  public var city: String?
  public var latitude: Double
  public var longitude: Double
  public var count: Int
  public var firstDay: CalendarDay?
  /// Years with a photo there.
  public var years: [Int]
  /// From that year's home, where that is known.
  public var kilometers: Int?
  public var photo: RecapPhoto?

  public init(
    country: String? = nil, city: String? = nil, latitude: Double, longitude: Double, count: Int = 0, firstDay: CalendarDay? = nil,
    years: [Int] = [], kilometers: Int? = nil, photo: RecapPhoto? = nil
  ) {
    self.country = country
    self.city = city
    self.latitude = latitude
    self.longitude = longitude
    self.count = count
    self.firstDay = firstDay
    self.years = years
    self.kilometers = kilometers
    self.photo = photo
  }

  public func isSamePlace(as other: RecapPlace?) -> Bool { city == other?.city && country == other?.country }
}

/// A person or a pet of the viewer's own, with a name.
public struct RecapPerson: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  public var name: String
  public var count: Int
  public var days: Int
  /// Of the first photo of them in the whole library.
  public var firstDay: CalendarDay?

  public init(id: RemoteId, name: String, count: Int = 0, days: Int = 0, firstDay: CalendarDay? = nil) {
    self.id = id
    self.name = name
    self.count = count
    self.days = days
    self.firstDay = firstDay
  }
}

/// A month (1 to 12) of a year, or a year of all time.
public struct RecapPeriod: Hashable, Sendable {
  public let period: Int
  public let count: Int
  public let photo: RecapPhoto?

  public init(_ period: Int, count: Int, photo: RecapPhoto? = nil) {
    self.period = period
    self.count = count
    self.photo = photo
  }
}

/// The pages this app can draw. The server names those worth showing; one it adds later is left out.
public enum RecapPage: String, CaseIterable, Sendable {
  case cover, count, first, days
  case busiestDay = "busiest_day"
  case map, furthest
  case newPlaces = "new_places"
  case returnedPlaces = "returned_places"
  case people, pets
  case newPeople = "new_people"
  case pair, group, hours, records, cameras, milestones, ends, periods, colors, poster
}

public struct Recap: Hashable, Sendable {
  public struct BusiestDay: Hashable, Sendable {
    public var day: CalendarDay
    public var count: Int
    public var city: String?
    public var photo: RecapPhoto?

    public init(day: CalendarDay, count: Int, city: String? = nil, photo: RecapPhoto? = nil) {
      self.day = day
      self.count = count
      self.city = city
      self.photo = photo
    }
  }

  public struct Pair: Hashable, Sendable {
    public var people: [RecapPerson]
    public var count: Int
    public var photo: RecapPhoto?

    public init(people: [RecapPerson], count: Int, photo: RecapPhoto? = nil) {
      self.people = people
      self.count = count
      self.photo = photo
    }
  }

  public struct Group: Hashable, Sendable {
    public var people: Int
    public var photo: RecapPhoto

    public init(people: Int, photo: RecapPhoto) {
      self.people = people
      self.photo = photo
    }
  }

  public struct Camera: Hashable, Sendable {
    public var name: String
    public var count: Int

    public init(name: String, count: Int) {
      self.name = name
      self.count = count
    }
  }

  public struct Milestone: Hashable, Sendable {
    public var number: Int
    public var photo: RecapPhoto

    public init(number: Int, photo: RecapPhoto) {
      self.number = number
      self.photo = photo
    }
  }

  /// Nil: all time.
  public var year: Int?
  public var pages: [RecapPage] = []
  public var count = 0
  /// Of the year before.
  public var previousCount: Int?
  public var videoSeconds = 0.0
  public var periods: [RecapPeriod] = []
  public var dayCount = 0
  /// Those with a photo. Empty for all time.
  public var days: [CalendarDay] = []
  /// In days.
  public var longestStreak: Int?
  public var longestBreak: Int?
  public var busiestDay: BusiestDay?
  /// Photos of each hour, 24 of them or none.
  public var hours: [Int] = []
  public var countryCount = 0
  public var cityCount = 0
  public var kilometers = 0
  public var tripCount = 0
  public var home: RecapPlace?
  public var places: [RecapPlace] = []
  public var furthest: RecapPlace?
  public var newPlaces: [RecapPlace] = []
  public var newPlaceCount = 0
  public var returnedPlaces: [RecapPlace] = []
  public var people: [RecapPerson] = []
  public var pets: [RecapPerson] = []
  public var newPeople: [RecapPerson] = []
  public var newPeopleCount = 0
  public var pair: Pair?
  public var biggestGroup: Group?
  public var cameras: [Camera] = []
  public var milestones: [Milestone] = []
  public var firstPhoto: RecapPhoto?
  public var lastPhoto: RecapPhoto?
  /// 0xRRGGBB.
  public var colors: [UInt32] = []

  public init(year: Int?) { self.year = year }
}

/// The recaps there are.
public struct RecapList: Hashable, Sendable {
  public struct Year: Hashable, Sendable, Identifiable {
    public let year: Int
    public let count: Int
    public let cover: RecapPhoto?
    public var id: Int { year }

    public init(_ year: Int, count: Int, cover: RecapPhoto? = nil) {
      self.year = year
      self.count = count
      self.cover = cover
    }
  }

  /// The newest first.
  public let years: [Year]
  public let allTimeCount: Int

  public init(years: [Year], allTimeCount: Int) {
    self.years = years
    self.allTimeCount = allTimeCount
  }
}

public protocol Recaps: Sendable {
  /// Empty where the server has none, which an older one and stock Immich never have.
  func list() async throws -> RecapList
  /// Nil: all time.
  func recap(_ year: Int?) async throws -> Recap
}
