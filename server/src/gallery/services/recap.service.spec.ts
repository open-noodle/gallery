import { NotFoundException } from '@nestjs/common';
import { AssetType } from 'src/enum.js';
import type { RecapDayPlace } from 'src/gallery/repositories/recap.repository.js';
import { RecapService } from 'src/gallery/services/recap.service.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const photo = (id: string, date = '2025-01-01') => ({
  id,
  type: AssetType.Image,
  localDateTime: new Date(`${date}T12:00:00Z`),
  thumbhash: Buffer.from('1QcSHQRnh493V4dIh4eXh1h4kJUI', 'base64'),
  duplicateId: null,
});
const person = (id: string, firstDay: string) => ({ id, name: id, isPet: false, count: 5, days: 4, firstDay });
const hamburg = { country: 'Germany', city: 'Hamburg', latitude: 53.55, longitude: 9.99 };
const lisbon = { country: 'Portugal', city: 'Lisbon', latitude: 38.72, longitude: -9.14 };
const at = (day: string, place: typeof hamburg): RecapDayPlace => ({ day, count: 1, ...place });

describe(RecapService.name, () => {
  let sut: RecapService;
  let mocks: ServiceMocks;
  const auth = AuthFactory.create();
  const owner = {
    id: auth.user.id,
    hiddenScope: { hiddenSpaceIds: ['hidden'], hiddenAlbumIds: [], hiddenAlbumSpacePairs: [], hiddenLibraryIds: [] },
    visibleSpaceIds: ['visible'],
  };

  beforeEach(() => {
    vi.useFakeTimers({ now: new Date('2025-12-20T10:00:00Z') });
    ({ sut, mocks } = newTestService(RecapService));
    mocks.sharedSpace.getTimelineHiddenScope.mockResolvedValue(owner.hiddenScope);
    mocks.sharedSpace.getSpaceIdsForTimeline.mockResolvedValue([{ spaceId: 'visible' }]);
    mocks.recap.getDays.mockResolvedValue([
      { day: '2024-05-01', count: 40 },
      { day: '2025-02-01', count: 5 },
      { day: '2025-02-02', count: 60 },
      { day: '2025-08-01', count: 5 },
    ]);
    mocks.recap.getDayPlaces.mockResolvedValue([]);
    mocks.recap.getHours.mockResolvedValue([{ hour: 18, count: 70 }]);
    mocks.recap.getCameras.mockResolvedValue([]);
    mocks.recap.getVideos.mockResolvedValue({ count: 0, duration: 0 });
    mocks.recap.getPeople.mockResolvedValue([]);
    mocks.recap.getPair.mockResolvedValue(void 0);
    mocks.recap.getBiggestGroup.mockResolvedValue(void 0);
    mocks.recap.getMilestones.mockResolvedValue([]);
    mocks.recap.getPicks.mockResolvedValue([]);
    mocks.recap.getPick.mockResolvedValue([]);
    mocks.recap.getBusiestDay.mockResolvedValue({ day: '2025-02-02', count: 60 });
    mocks.recap.getEnd.mockResolvedValue(void 0);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('getAll', () => {
    it('lists the years newest first with their cover', async () => {
      mocks.recap.getPicks.mockResolvedValue([{ ...photo('cover'), period: 2025 }]);
      await expect(sut.getAll(auth)).resolves.toEqual({
        years: [
          { year: 2025, count: 70, asset: expect.objectContaining({ id: 'cover' }) },
          { year: 2024, count: 40, asset: null },
        ],
        allTimeCount: 110,
        since: '2024-05-01',
      });
    });

    it('leaves out a year with a handful of photos, but counts them in the all-time recap', async () => {
      mocks.recap.getDays.mockResolvedValue([
        { day: '1987-05-01', count: 2 },
        { day: '2025-02-01', count: 20 },
      ]);
      const { years, allTimeCount, since } = await sut.getAll(auth);
      expect(years.map(({ year }) => year)).toEqual([2025]);
      expect(allTimeCount).toBe(22);
      expect(since).toBe('1987-05-01');
    });

    it('has nothing for an empty library', async () => {
      mocks.recap.getDays.mockResolvedValue([]);
      await expect(sut.getAll(auth)).resolves.toEqual({ years: [], allTimeCount: 0, since: null });
    });
  });

  describe('getYear', () => {
    it('reads only the caller’s photos', async () => {
      await sut.getYear(auth, 2025);
      for (const [name, method] of Object.entries(mocks.recap)) {
        for (const call of method.mock?.calls ?? []) {
          expect(call[0], name).toEqual(owner);
        }
      }
    });

    it('stops at the end of the year, or tomorrow in the current one', async () => {
      await sut.getYear(auth, 2024);
      expect(mocks.recap.getHours).toHaveBeenLastCalledWith(owner, {
        from: new Date('2024-01-01T00:00:00Z'),
        before: new Date('2025-01-01T00:00:00Z'),
      });
      await sut.getYear(auth, 2025);
      expect(mocks.recap.getHours).toHaveBeenLastCalledWith(owner, {
        from: new Date('2025-01-01T00:00:00Z'),
        before: new Date('2025-12-21T10:00:00Z'),
      });
    });

    it('answers a year without photos with not found', async () => {
      await expect(sut.getYear(auth, 2001)).rejects.toBeInstanceOf(NotFoundException);
      expect(mocks.recap.getHours).not.toHaveBeenCalled();
    });

    it('counts the year, its months and the year before', async () => {
      const recap = await sut.getYear(auth, 2025);
      expect(recap).toMatchObject({ year: 2025, count: 70, previousCount: 40, dayCount: 3 });
      expect(recap.periods).toHaveLength(12);
      expect(recap.periods[1]).toEqual({ period: 2, count: 65, asset: null });
      expect(recap.longestStreak).toEqual({ start: '2025-02-01', end: '2025-02-02', days: 2 });
      expect(recap.busiestDay).toMatchObject({ date: '2025-02-02', count: 60 });
      expect(recap.hours).toHaveLength(24);
      expect(recap.hours[18]).toBe(70);
    });

    it('has no busiest day when nothing tells when the photos were taken', async () => {
      mocks.recap.getDays.mockResolvedValue([{ day: '2025-02-01', count: 500 }]);
      mocks.recap.getBusiestDay.mockResolvedValue(void 0);
      const recap = await sut.getYear(auth, 2025);
      expect(recap.busiestDay).toBeNull();
      expect(recap.pages).not.toContain('busiest_day');
    });

    it('does not show the photo of a month again on another page', async () => {
      const best = photo('best', '2025-02-02');
      mocks.recap.getPicks.mockResolvedValue([{ ...best, period: 2 }]);
      mocks.recap.getPick.mockResolvedValue([best, photo('next', '2025-02-03')]);
      const recap = await sut.getYear(auth, 2025);
      expect(recap.periods[1]!.asset?.id).toBe('best');
      expect(recap.busiestDay?.asset?.id).toBe('next');
    });

    it('says nothing about places, people, pairs, groups or cameras it knows nothing about', async () => {
      const recap = await sut.getYear(auth, 2025);
      expect(recap).toMatchObject({
        countries: [],
        places: [],
        furthest: null,
        newPlaces: [],
        people: [],
        newPeople: [],
        pair: null,
        biggestGroup: null,
        cameras: [],
        milestones: [],
        colors: [],
      });
    });

    it('finds the furthest and the new places', async () => {
      mocks.recap.getDayPlaces.mockResolvedValue([
        at('2024-05-01', hamburg),
        at('2025-02-01', hamburg),
        at('2025-02-02', hamburg),
        at('2025-08-01', lisbon),
      ]);
      mocks.recap.getPick.mockResolvedValue([photo('there')]);
      const recap = await sut.getYear(auth, 2025);
      expect(recap.home?.city).toBe('Hamburg');
      expect(recap.tripCount).toBe(1);
      expect(recap.furthest).toMatchObject({ city: 'Lisbon', days: 1, asset: { id: 'there' } });
      expect(recap.furthest!.distanceKm).toBeGreaterThan(2150);
      expect(recap.newPlaces.map(({ city }) => city)).toEqual(['Lisbon']);
      expect(recap.countries).toEqual(['Germany', 'Portugal']);
      expect(recap.returnedPlaces).toEqual([]);
    });

    it('calls nothing new in the first year of the library', async () => {
      mocks.recap.getDayPlaces.mockResolvedValue([at('2024-05-01', hamburg)]);
      mocks.recap.getPeople.mockResolvedValue([person('Ada', '2024-05-01')]);
      const recap = await sut.getYear(auth, 2024);
      expect(recap.newPlaces).toEqual([]);
      expect(recap.newPeople).toEqual([]);
      expect(recap.people).toHaveLength(1);
    });

    it('names the pair, unless they were together only once or twice', async () => {
      mocks.recap.getPeople.mockResolvedValue([person('Ada', '2024-05-01'), person('Ben', '2025-02-01')]);
      mocks.recap.getPair.mockResolvedValue({ firstId: 'Ada', secondId: 'Ben', count: 12 });
      const recap = await sut.getYear(auth, 2025);
      expect(recap.pair).toMatchObject({ people: [{ name: 'Ada' }, { name: 'Ben' }], count: 12 });
      expect(recap.newPeople.map(({ name }) => name)).toEqual(['Ben']);

      mocks.recap.getPair.mockResolvedValue({ firstId: 'Ada', secondId: 'Ben', count: 2 });
      await expect(sut.getYear(auth, 2025)).resolves.toMatchObject({ pair: null });
    });

    it('does not call two people a group', async () => {
      mocks.recap.getBiggestGroup.mockResolvedValue({ ...photo('two'), people: 2 });
      await expect(sut.getYear(auth, 2025)).resolves.toMatchObject({ biggestGroup: null });
      mocks.recap.getBiggestGroup.mockResolvedValue({ ...photo('party'), people: 11 });
      await expect(sut.getYear(auth, 2025)).resolves.toMatchObject({ biggestGroup: { people: 11 } });
    });

    it('shows only the milestones reached in that year', async () => {
      mocks.recap.getMilestones.mockResolvedValue([
        { ...photo('a', '2024-05-01'), number: 1000 },
        { ...photo('b', '2025-02-01'), number: 5000 },
      ]);
      const { milestones } = await sut.getYear(auth, 2025);
      expect(milestones.map(({ number }) => number)).toEqual([5000]);
    });
  });

  describe('pages', () => {
    const asset = photo('any');

    it('plays a short recap for a year with few photos', async () => {
      mocks.recap.getEnd.mockResolvedValueOnce(photo('first')).mockResolvedValueOnce(photo('last'));
      mocks.recap.getPeople.mockResolvedValue([person('Ada', '2024-05-01')]);
      const { pages } = await sut.getYear(auth, 2025);
      expect(pages).toEqual(['cover', 'count', 'ends', 'poster']);
    });

    it('plays everything when there is something to say about everything', async () => {
      const rows = Array.from({ length: 10 }, (_, i) => ({ day: `2025-02-${10 + i}`, count: 100 }));
      mocks.recap.getDays.mockResolvedValue([{ day: '2024-05-01', count: 40 }, ...rows]);
      mocks.recap.getDayPlaces.mockResolvedValue([
        at('2025-02-10', hamburg),
        at('2025-02-11', hamburg),
        at('2025-02-12', lisbon),
      ]);
      mocks.recap.getPeople.mockResolvedValue([
        person('Ada', '2024-05-01'),
        person('Ben', '2025-02-10'),
        { ...person('Rex', '2024-05-01'), isPet: true },
      ]);
      mocks.recap.getPair.mockResolvedValue({ firstId: 'Ada', secondId: 'Ben', count: 12 });
      mocks.recap.getBiggestGroup.mockResolvedValue({ ...asset, people: 11 });
      mocks.recap.getCameras.mockResolvedValue([{ make: 'Apple', model: 'iPhone 17', count: 900 }]);
      mocks.recap.getMilestones.mockResolvedValue([{ ...asset, number: 1000 }]);
      mocks.recap.getPicks.mockResolvedValue([1, 2, 3, 4].map((period) => ({ ...asset, period })));
      mocks.recap.getPick.mockResolvedValue([asset]);
      mocks.recap.getEnd.mockResolvedValueOnce(photo('first')).mockResolvedValueOnce(photo('last'));

      const recap = await sut.getYear(auth, 2025);

      expect(recap.pages).toEqual([
        'cover',
        'count',
        'days',
        'busiest_day',
        'map',
        'furthest',
        'new_places',
        'people',
        'pets',
        'new_people',
        'pair',
        'group',
        'hours',
        'cameras',
        'milestones',
        'ends',
        'periods',
        'colors',
        'poster',
      ]);
      expect(recap.people.map(({ name }) => name)).toEqual(['Ada', 'Ben']);
      expect(recap.pets.map(({ name }) => name)).toEqual(['Rex']);
    });

    it('has records and the first photo ever only in the all-time recap', async () => {
      mocks.recap.getDays.mockResolvedValue([{ day: '2025-02-01', count: 500 }]);
      mocks.recap.getEnd.mockResolvedValue(asset);
      const all = await sut.getAllTime(auth);
      const year = await sut.getYear(auth, 2025);
      expect(all.pages).toEqual(['cover', 'count', 'first', 'hours', 'records', 'poster']);
      expect(year.pages).toEqual(['cover', 'count', 'hours', 'poster']);
    });
  });

  describe('getAllTime', () => {
    it('counts per year and finds the longest break', async () => {
      const recap = await sut.getAllTime(auth);
      expect(recap).toMatchObject({ year: null, count: 110, previousCount: null, days: [], dayCount: 4 });
      expect(recap.periods.map(({ period, count }) => [period, count])).toEqual([
        [2024, 40],
        [2025, 70],
      ]);
      expect(recap.longestBreak?.days).toBe(275);
    });

    it('lists the places it came back to, without home', async () => {
      mocks.recap.getDayPlaces.mockResolvedValue([
        at('2023-05-01', hamburg),
        at('2023-06-01', lisbon),
        at('2024-05-01', hamburg),
        at('2025-02-01', hamburg),
        at('2025-08-01', lisbon),
      ]);
      const { returnedPlaces } = await sut.getAllTime(auth);
      expect(returnedPlaces.map(({ city, years }) => [city, years])).toEqual([['Lisbon', [2023, 2025]]]);
    });
  });
});
