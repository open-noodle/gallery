import { Injectable, NotFoundException } from '@nestjs/common';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { RecapResponseDto, type RecapAssetDto, type RecapPlaceDto } from 'src/gallery/dtos/recap.dto.js';
import type {
  RecapAssetRow,
  RecapOwner,
  RecapPersonRow,
  RecapPickRow,
} from 'src/gallery/repositories/recap.repository.js';
import {
  PhotoPicker,
  RECAP_MILESTONES,
  averageColor,
  cameraName,
  distanceKm,
  findHome,
  findHomes,
  findNewPeople,
  groupPlaces,
  longestStreak,
  rankPlaces,
  recapPages,
  summarizeTravel,
  wholeLibrary,
  yearOf,
  yearRange,
  type RecapPlace,
} from 'src/gallery/utils/recap.js';
import { BaseService } from 'src/services/base.service.js';

const MAX_PEOPLE = 10;
const MAX_MAP_PLACES = 30;
const MAX_PLACE_PAGES = 6;
const MAX_CAMERAS = 5;
// a group photo is at least this many people; two is the pair's page
const MIN_GROUP = 3;
// together in fewer photos than this is chance
const MIN_PAIR = 3;

const mapAsset = (row: RecapAssetRow): RecapAssetDto => ({
  id: row.id,
  type: row.type,
  date: row.localDateTime.toISOString().slice(0, 10),
  thumbhash: row.thumbhash ? row.thumbhash.toString('base64') : null,
});
const mapOptional = (row?: RecapAssetRow) => (row ? mapAsset(row) : null);
const mapPerson = ({ id, name, isPet, count, days, firstDay }: RecapPersonRow) => ({
  id,
  name,
  isPet,
  count,
  days,
  firstDate: firstDay,
});

/** The photo of every month that has one, in order. */
const pickPerPeriod = (rows: (RecapPickRow & { period: number })[], picker: PhotoPicker) =>
  new Map(
    [...Map.groupBy(rows, ({ period }) => period)].map(([period, candidates]) => [period, picker.choose(candidates)!]),
  );

@Injectable()
export class RecapService extends BaseService {
  async getYear(auth: AuthDto, year: number): Promise<RecapResponseDto> {
    return this.build(await this.ownerOf(auth), year);
  }

  /** What somebody hides from their timeline is out of the recaps too, as it is out of the memories. */
  private async ownerOf(auth: AuthDto): Promise<RecapOwner> {
    const { hiddenScope, visibleSpaceIds } = await this.resolveViewerScope(auth, 'memories');
    return { id: auth.user.id, hiddenScope, visibleSpaceIds };
  }

  private async build(owner: RecapOwner, year: number): Promise<RecapResponseDto> {
    const whole = wholeLibrary();
    const range = yearRange(year);
    const inRange = ({ day }: { day: string }) => yearOf(day) === year;

    // The whole library, because "new" and "the year before" need the other years too.
    const allDays = await this.recapRepository.getDays(owner, whole);
    const days = allDays.filter((day) => inRange(day));
    const count = days.reduce((sum, day) => sum + day.count, 0);
    if (count === 0) {
      throw new NotFoundException('No photos for this recap');
    }

    const repository = this.recapRepository;
    const [allDayPlaces, hours, cameras, people, pair, group, milestones, periodCandidates, first, last, busiest] =
      await Promise.all([
        repository.getDayPlaces(owner, whole),
        repository.getHours(owner, range),
        repository.getCameras(owner, range),

        repository.getPeople(owner, range),
        repository.getPair(owner, range),
        repository.getBiggestGroup(owner, range),
        repository.getMilestones(owner, whole.before, RECAP_MILESTONES),
        repository.getPicks(owner, range),
        repository.getEnd(owner, range, 'asc'),
        repository.getEnd(owner, range, 'desc'),
        repository.getBusiestDay(owner, range),
      ]);

    const firstYear = yearOf(allDays[0]!.day);
    const dayPlaces = allDayPlaces.filter((row) => inRange(row));
    const places = groupPlaces(dayPlaces);
    const homes = findHomes(dayPlaces);
    const travel = summarizeTravel(dayPlaces, homes);
    const named = places.filter(({ city }) => city);
    const cities = groupPlaces(allDayPlaces).filter(({ city }) => city);
    const newPlaces =
      year === firstYear
        ? []
        : rankPlaces(
            cities
              .filter(({ firstDay }) => yearOf(firstDay) === year)
              .map((place) => named.find(({ country, city }) => country === place.country && city === place.city)!),
            Infinity,
          );
    const furthestPlace = travel.furthest && {
      ...places.find((place) => this.isSamePlace(place, travel.furthest!.row))!,
      latitude: travel.furthest.row.latitude,
      longitude: travel.furthest.row.longitude,
    };

    const humans = people.filter(({ isPet }) => !isPet);
    const newPeople = findNewPeople(people, year, firstYear);
    const pairPeople = pair && pair.count >= MIN_PAIR ? [pair.firstId, pair.secondId] : null;
    const countries = new Map<string, number>();
    for (const { country, count } of places) {
      if (country) {
        countries.set(country, (countries.get(country) ?? 0) + count);
      }
    }

    const home = findHome(places);
    const candidatesAt = ({ country, city }: RecapPlace) => repository.getPick(owner, range, { country, city });
    const newPlacesShown = newPlaces.slice(0, MAX_PLACE_PAGES);
    const [ofBusiest, ofPair, ofFurthest, ofNewPlaces] = await Promise.all([
      busiest ? repository.getPick(owner, range, { day: busiest.day }) : [],
      pairPeople ? repository.getPick(owner, range, { personIds: pairPeople }) : [],
      furthestPlace ? candidatesAt(furthestPlace) : [],
      Promise.all(newPlacesShown.map((place) => candidatesAt(place))),
    ]);

    // One picker for all pages, the full-screen photos after the months the cover is made of.
    const picker = new PhotoPicker();
    const picks = pickPerPeriod(periodCandidates, picker);
    const busiestAsset = picker.choose(ofBusiest);
    const pairAsset = picker.choose(ofPair);
    const withAsset = (place: RecapPlace, candidates: RecapPickRow[]): RecapPlaceDto =>
      this.mapPlace(place, home, picker.choose(candidates));
    const furthest = furthestPlace && withAsset(furthestPlace, ofFurthest);
    const newPlacePages = newPlacesShown.map((place, index) => withAsset(place, ofNewPlaces[index]!));

    const countBy = Map.groupBy(days, ({ day }) => Number(day.slice(5, 7)));
    const periods = Array.from({ length: 12 }, (_, i) => i + 1).map((period) => ({
      period,
      count: (countBy.get(period) ?? []).reduce((sum, day) => sum + day.count, 0),
      asset: mapOptional(picks.get(period)),
    }));
    const previousCount = allDays
      .filter(({ day }) => yearOf(day) === year - 1)
      .reduce((sum, { count }) => sum + count, 0);

    const recap: Omit<RecapResponseDto, 'pages'> = {
      year,
      count,
      previousCount: previousCount || null,
      periods,
      dayCount: days.length,
      days: days.map(({ day }) => day),
      longestStreak: longestStreak(days),
      busiestDay: busiest
        ? {
            date: busiest.day,
            count: busiest.count,
            city: dayPlaces.find(({ day, city }) => day === busiest.day && city)?.city ?? null,
            asset: mapOptional(busiestAsset),
          }
        : null,
      hours: Array.from({ length: 24 }, (_, hour) => hours.find((row) => row.hour === hour)?.count ?? 0),
      countries: [...countries].toSorted(([, a], [, b]) => b - a).map(([country]) => country),
      cityCount: named.length,
      distanceKm: travel.km,
      tripCount: travel.trips,
      home: home && this.mapPlace(home, null),
      places: rankPlaces(named, MAX_MAP_PLACES).map((place) => this.mapPlace(place, home)),
      furthest: furthest && { ...furthest, distanceKm: Math.round(travel.furthest!.km) },
      newPlaces: newPlacePages,
      newPlaceCount: newPlaces.length,
      people: humans.slice(0, MAX_PEOPLE).map((person) => mapPerson(person)),
      peopleCount: humans.length,
      pets: people
        .filter(({ isPet }) => isPet)
        .slice(0, MAX_PEOPLE)
        .map((pet) => mapPerson(pet)),
      newPeople: newPeople.slice(0, MAX_PEOPLE).map((person) => mapPerson(person)),
      newPeopleCount: newPeople.length,
      pair: pairPeople
        ? {
            people: pairPeople.map((personId) => mapPerson(people.find(({ id }) => id === personId)!)),
            count: pair!.count,
            asset: mapOptional(pairAsset),
          }
        : null,
      biggestGroup: group && group.people >= MIN_GROUP ? { people: group.people, asset: mapAsset(group) } : null,
      cameras: cameras
        .slice(0, MAX_CAMERAS)
        .map(({ make, model, count }) => ({ name: cameraName(make, model!), count })),
      milestones: milestones
        .map((row) => ({ number: row.number, asset: mapAsset(row) }))
        .filter(({ asset }) => inRange({ day: asset.date })),
      firstAsset: mapOptional(first),
      lastAsset: mapOptional(last),
      colors: picks
        .values()
        .map(({ thumbhash }) => averageColor(thumbhash))
        .filter((color) => color !== null)
        .toArray(),
    };
    return { ...recap, pages: recapPages(recap) };
  }

  private isSamePlace(
    a: Pick<RecapPlace, 'country' | 'city'> | null,
    b: Pick<RecapPlace, 'country' | 'city'>,
  ): boolean {
    return !!a && a.country === b.country && a.city === b.city;
  }

  private mapPlace(place: RecapPlace, home: RecapPlace | null, asset?: RecapAssetRow): RecapPlaceDto {
    return {
      country: place.country,
      city: place.city,
      latitude: place.latitude,
      longitude: place.longitude,
      count: place.count,
      days: place.days,
      firstDate: place.firstDay,
      distanceKm: home ? Math.round(distanceKm(home, place)) : null,
      asset: mapOptional(asset),
    };
  }
}
