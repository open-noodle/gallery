import { Injectable, NotFoundException } from '@nestjs/common';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import {
  RecapListResponseDto,
  RecapResponseDto,
  type RecapAssetDto,
  type RecapPlaceDto,
} from 'src/gallery/dtos/recap.dto.js';
import type {
  RecapAssetRow,
  RecapOwner,
  RecapPersonRow,
  RecapRange,
} from 'src/gallery/repositories/recap.repository.js';
import {
  RECAP_MILESTONES,
  RECAP_MIN_COUNT,
  averageColor,
  cameraName,
  distanceKm,
  findHome,
  findHomes,
  findNewPeople,
  groupPlaces,
  longestBreak,
  longestStreak,
  rankPlaces,
  recapPages,
  summarizeTravel,
  yearOf,
  type RecapPlace,
} from 'src/gallery/utils/recap.js';
import { BaseService } from 'src/services/base.service.js';

const DAY_MS = 86_400_000;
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

@Injectable()
export class RecapService extends BaseService {
  async getAll(auth: AuthDto): Promise<RecapListResponseDto> {
    const range = this.wholeLibrary();
    const owner = await this.ownerOf(auth);
    const [days, picks] = await Promise.all([
      this.recapRepository.getDays(owner, range),
      this.recapRepository.getPicks(owner, range, 'year'),
    ]);

    const counts = new Map<number, number>();
    for (const { day, count } of days) {
      counts.set(yearOf(day), (counts.get(yearOf(day)) ?? 0) + count);
    }
    const years = [...counts]
      .filter(([, count]) => count >= RECAP_MIN_COUNT)
      .toSorted(([a], [b]) => b - a)
      .map(([year, count]) => ({ year, count, asset: mapOptional(picks.find(({ period }) => period === year)) }));
    const total = days.reduce((sum, { count }) => sum + count, 0);

    return { years, allTimeCount: total >= RECAP_MIN_COUNT ? total : 0, since: days[0]?.day ?? null };
  }

  async getYear(auth: AuthDto, year: number): Promise<RecapResponseDto> {
    return this.build(await this.ownerOf(auth), year);
  }

  async getAllTime(auth: AuthDto): Promise<RecapResponseDto> {
    return this.build(await this.ownerOf(auth), null);
  }

  /** What somebody hides from their timeline is out of the recaps too, as it is out of the memories. */
  private async ownerOf(auth: AuthDto): Promise<RecapOwner> {
    const { hiddenScope, visibleSpaceIds } = await this.resolveViewerScope(auth, 'memories');
    return { id: auth.user.id, hiddenScope, visibleSpaceIds };
  }

  private async build(owner: RecapOwner, year: number | null): Promise<RecapResponseDto> {
    const whole = this.wholeLibrary();
    const range: RecapRange =
      year === null
        ? whole
        : {
            from: new Date(Date.UTC(year, 0, 1)),
            before: new Date(Math.min(Date.UTC(year + 1, 0, 1), whole.before.getTime())),
          };
    const inRange = ({ day }: { day: string }) => year === null || yearOf(day) === year;

    // The whole library, because "new", "the year before" and "back again" need the other years too.
    const allDays = await this.recapRepository.getDays(owner, whole);
    const days = allDays.filter((day) => inRange(day));
    const count = days.reduce((sum, day) => sum + day.count, 0);
    if (count === 0) {
      throw new NotFoundException('No photos for this recap');
    }

    const repository = this.recapRepository;
    const [allDayPlaces, hours, cameras, videos, people, pair, group, milestones, picks, first, last] =
      await Promise.all([
        repository.getDayPlaces(owner, whole),
        repository.getHours(owner, range),
        repository.getCameras(owner, range),
        repository.getVideos(owner, range),
        repository.getPeople(owner, range),
        repository.getPair(owner, range),
        repository.getBiggestGroup(owner, range),
        repository.getMilestones(owner, whole.before, RECAP_MILESTONES),
        repository.getPicks(owner, range, year === null ? 'year' : 'month'),
        repository.getEnd(owner, range, 'asc'),
        repository.getEnd(owner, range, 'desc'),
      ]);

    const firstYear = yearOf(allDays[0]!.day);
    const dayPlaces = allDayPlaces.filter((row) => inRange(row));
    const places = groupPlaces(dayPlaces);
    const homes = findHomes(dayPlaces);
    const travel = summarizeTravel(dayPlaces, homes);
    const named = places.filter(({ city }) => city);
    const cities = groupPlaces(allDayPlaces).filter(({ city }) => city);
    const newPlaces =
      year === null || year === firstYear
        ? []
        : rankPlaces(
            cities
              .filter(({ firstDay }) => yearOf(firstDay) === year)
              .map((place) => named.find(({ country, city }) => country === place.country && city === place.city)!),
            Infinity,
          );
    const returned =
      year === null
        ? named
            .filter((place) => place.years.length > 1 && !this.isSamePlace(findHome(places), place))
            .toSorted((a, b) => b.years.length - a.years.length || b.days - a.days)
        : [];
    const furthestPlace = travel.furthest && {
      ...places.find((place) => this.isSamePlace(place, travel.furthest!.row))!,
      latitude: travel.furthest.row.latitude,
      longitude: travel.furthest.row.longitude,
    };

    const busiest = days.toSorted((a, b) => b.count - a.count)[0]!;
    const humans = people.filter(({ isPet }) => !isPet);
    const newPeople = year === null ? [] : findNewPeople(people, year, firstYear);
    const pairPeople = pair && pair.count >= MIN_PAIR ? [pair.firstId, pair.secondId] : null;
    const countries = new Map<string, number>();
    for (const { country, count } of places) {
      if (country) {
        countries.set(country, (countries.get(country) ?? 0) + count);
      }
    }

    const home = findHome(places);
    const withAsset = async (place: RecapPlace): Promise<RecapPlaceDto> =>
      this.mapPlace(
        place,
        year === null ? null : home,
        await repository.getPick(owner, range, { country: place.country, city: place.city }),
      );
    const [busiestAsset, pairAsset, furthest, newPlacePages, returnedPages] = await Promise.all([
      repository.getPick(owner, range, { day: busiest.day }),
      pairPeople ? repository.getPick(owner, range, { personIds: pairPeople }) : undefined,
      furthestPlace ? withAsset(furthestPlace) : null,
      Promise.all(newPlaces.slice(0, MAX_PLACE_PAGES).map((place) => withAsset(place))),
      Promise.all(returned.slice(0, MAX_PLACE_PAGES).map((place) => withAsset(place))),
    ]);

    const countBy = Map.groupBy(days, ({ day }) => (year === null ? yearOf(day) : Number(day.slice(5, 7))));
    const periods = (
      year === null
        ? countBy
            .keys()
            .toArray()
            .toSorted((a, b) => a - b)
        : Array.from({ length: 12 }, (_, i) => i + 1)
    ).map((period) => ({
      period,
      count: (countBy.get(period) ?? []).reduce((sum, day) => sum + day.count, 0),
      asset: mapOptional(picks.find((pick) => pick.period === period)),
    }));
    const previousCount =
      year === null
        ? 0
        : allDays.filter(({ day }) => yearOf(day) === year - 1).reduce((sum, day) => sum + day.count, 0);

    const recap: Omit<RecapResponseDto, 'pages'> = {
      year,
      count,
      previousCount: previousCount || null,
      videoCount: videos.count,
      videoSeconds: Math.round(videos.duration / 1000),
      periods,
      dayCount: days.length,
      days: year === null ? [] : days.map(({ day }) => day),
      longestStreak: longestStreak(days),
      longestBreak: longestBreak(days),
      busiestDay: {
        date: busiest.day,
        count: busiest.count,
        city: dayPlaces.find(({ day, city }) => day === busiest.day && city)?.city ?? null,
        asset: mapOptional(busiestAsset),
      },
      hours: Array.from({ length: 24 }, (_, hour) => hours.find((row) => row.hour === hour)?.count ?? 0),
      countries: [...countries].toSorted(([, a], [, b]) => b - a).map(([country]) => country),
      cityCount: named.length,
      distanceKm: travel.km,
      tripCount: travel.trips,
      home: home && this.mapPlace(home, null),
      places: rankPlaces(named, MAX_MAP_PLACES).map((place) => this.mapPlace(place, year === null ? null : home)),
      furthest: furthest && { ...furthest, distanceKm: Math.round(travel.furthest!.km) },
      newPlaces: newPlacePages,
      newPlaceCount: newPlaces.length,
      returnedPlaces: returnedPages,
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
      colors: picks.map(({ thumbhash }) => averageColor(thumbhash)).filter((color) => color !== null),
    };
    return { ...recap, pages: recapPages(recap) };
  }

  // A photo dated later than tomorrow has a wrong clock; tomorrow covers a viewer ahead of the server.
  private wholeLibrary(): RecapRange {
    return { from: new Date(Date.UTC(1800, 0, 1)), before: new Date(Date.now() + DAY_MS) };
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
      years: place.years,
      distanceKm: home ? Math.round(distanceKm(home, place)) : null,
      asset: mapOptional(asset),
    };
  }
}
