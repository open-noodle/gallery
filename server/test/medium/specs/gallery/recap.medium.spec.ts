import { Kysely } from 'kysely';
import { AssetFileType, AssetType, AssetVisibility } from 'src/enum.js';
import { RecapRepository } from 'src/gallery/repositories/recap.repository.js';
import { RecapService } from 'src/gallery/services/recap.service.js';
import { RECAP_MIN_COUNT } from 'src/gallery/utils/recap.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const setup = () =>
  newMediumService(RecapService, {
    database: defaultDatabase,
    real: [RecapRepository, AssetFavoriteRepository, SharedSpaceRepository, FaceIdentityRepository],
    mock: [LoggingRepository],
  });
type Context = ReturnType<typeof setup>['ctx'];

const hamburg = { country: 'Germany', city: 'Hamburg', latitude: 53.55, longitude: 9.99 };
const lisbon = { country: 'Portugal', city: 'Lisbon', latitude: 38.72, longitude: -9.14 };

type Photo = {
  exif?: Partial<{ country: string; city: string; latitude: number; longitude: number; make: string; model: string }>;
  people?: string[];
  strangers?: number;
  preview?: boolean;
  visibility?: AssetVisibility;
  type?: AssetType;
  duration?: number;
  deletedAt?: Date;
};

const newPhoto = async (ctx: Context, ownerId: string, at: string, photo: Photo = {}) => {
  const { exif, people = [], strangers = 0, preview = true, ...rest } = photo;
  const localDateTime = new Date(`${at}Z`);
  const { asset } = await ctx.newAsset({ ownerId, localDateTime, fileCreatedAt: localDateTime, ...rest });
  if (preview) {
    await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: `/preview/${asset.id}.jpg` });
  }
  if (exif) {
    await ctx.newExif({ assetId: asset.id, ...exif });
  }
  for (const personGroupId of people) {
    await ctx.newAssetFace({ assetId: asset.id, personGroupId });
  }
  for (let index = 0; index < strangers; index++) {
    await ctx.newAssetFace({ assetId: asset.id });
  }
  return asset.id;
};

const at = (hour: number) => `2023-03-01T${String(hour).padStart(2, '0')}:00:00`;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const keepOffTimeline = async (ctx: Context, userId: string, assetId: string, way: string) => {
  const { space } = await ctx.newSharedSpace({ createdById: userId });
  const isSpaceShown = way !== 'space';
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId, role: 'owner', showInTimeline: isSpaceShown });
  if (way === 'space' || way === 'nothing') {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
    return;
  }
  const { album } = await ctx.newAlbum({ ownerId: userId });
  await ctx.newAlbumAsset({ albumId: album.id, assetId });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
  await ctx.newSharedSpaceAlbumHidden({ spaceId: space.id, albumId: album.id, userId });
};

const readBoth = async (ctx: Context, sut: RecapService, way: string) => {
  const { user } = await ctx.newUser();
  const auth = factory.auth({ user });
  const exif = { ...lisbon, make: 'Canon', model: 'Canon R6' };
  const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Ada' });
  const subject = await newPhoto(ctx, user.id, '2023-05-01T10:00:00', { exif, people: [person.personGroupId] });
  const kept = await newPhoto(ctx, user.id, '2023-05-02T11:00:00');
  await keepOffTimeline(ctx, user.id, subject, way);
  const all = [await sut.getYear(auth, 2023), await sut.getAllTime(auth)];
  return { subject, kept, all };
};

describe(RecapService.name, () => {
  it('counts a year by month, day and hour in the photo’s own time', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const auth = factory.auth({ user });
    await newPhoto(ctx, user.id, '2022-12-31T23:59:00');
    await newPhoto(ctx, user.id, '2023-01-01T00:00:00');
    await newPhoto(ctx, user.id, '2023-01-02T18:30:00');
    await newPhoto(ctx, user.id, '2023-12-31T23:59:00');
    await newPhoto(ctx, user.id, '2024-01-01T00:00:00');

    const recap = await sut.getYear(auth, 2023);

    expect(recap).toMatchObject({ count: 3, previousCount: 1, dayCount: 3 });
    expect(recap.days).toEqual(['2023-01-01', '2023-01-02', '2023-12-31']);
    expect(recap.periods.filter(({ count }) => count > 0).map(({ period, count }) => [period, count])).toEqual([
      [1, 2],
      [12, 1],
    ]);
    expect(recap.longestStreak?.days).toBe(2);
    expect([recap.hours[0], recap.hours[18], recap.hours[23]]).toEqual([1, 1, 1]);
    expect(recap.firstAsset?.date).toBe('2023-01-01');
    expect(recap.lastAsset?.date).toBe('2023-12-31');
  });

  it('leaves out other people’s, archived, locked, hidden and trashed photos and those without a real date', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const { user: other } = await ctx.newUser();
    const auth = factory.auth({ user });
    const kept = await newPhoto(ctx, user.id, '2023-05-01T10:00:00');
    await newPhoto(ctx, other.id, '2023-05-01T10:00:00');
    await newPhoto(ctx, user.id, '2023-05-02T10:00:00', { visibility: AssetVisibility.Archive });
    await newPhoto(ctx, user.id, '2023-05-03T10:00:00', { visibility: AssetVisibility.Locked });
    await newPhoto(ctx, user.id, '2023-05-04T10:00:00', { visibility: AssetVisibility.Hidden });
    await newPhoto(ctx, user.id, '2023-05-05T10:00:00', { deletedAt: new Date() });
    await newPhoto(ctx, user.id, '1970-01-01T00:00:00');
    await newPhoto(ctx, user.id, '2999-01-01T00:00:00');

    const recap = await sut.getAllTime(auth);

    expect(recap).toMatchObject({ count: 1, dayCount: 1 });
    expect(recap.firstAsset?.id).toBe(kept);
    expect(recap.lastAsset?.id).toBe(kept);
  });

  // The same rule as the timeline and the memories: whoever hides a space or an album does not meet it here again.
  describe('photos kept off the own timeline', () => {
    it.each(['space', 'album'])('leaves them out of every number and picture: %s', async (way) => {
      const { ctx, sut } = setup();
      const { subject, kept, all } = await readBoth(ctx, sut, way);
      for (const recap of all) {
        expect(recap).toMatchObject({ count: 1, dayCount: 1, cameras: [], people: [] });
        expect(recap.firstAsset?.id).toBe(kept);
        expect(JSON.stringify(recap)).not.toContain(subject);
        expect(JSON.stringify(recap)).not.toContain('Lisbon');
      }
    });

    it('keeps those of a space that shows in the timeline', async () => {
      const { ctx, sut } = setup();
      const { subject, all } = await readBoth(ctx, sut, 'nothing');
      for (const recap of all) {
        expect(recap).toMatchObject({ count: 2, cameras: [{ name: 'Canon R6', count: 1 }] });
        expect(recap.firstAsset?.id).toBe(subject);
      }
    });

    it('leaves them out of the list of years', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: 'owner', showInTimeline: false });
      for (let k = 0; k < RECAP_MIN_COUNT; k++) {
        const id = await newPhoto(ctx, user.id, `2023-05-01T10:${String(k % 60).padStart(2, '0')}:00`);
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: id });
      }
      expect(await sut.getAll(factory.auth({ user }))).toEqual({ years: [], allTimeCount: 0, since: null });
    });
  });

  it('counts photos of a hidden person but never shows one', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Ada', isHidden: true });
    await newPhoto(ctx, user.id, '2023-05-01T10:00:00', { people: [person.personGroupId] });
    const shown = await newPhoto(ctx, user.id, '2023-05-02T10:00:00');

    const recap = await sut.getYear(factory.auth({ user }), 2023);

    expect(recap.count).toBe(2);
    expect(recap.firstAsset?.id).toBe(shown);
  });

  it('counts photos without a preview but never shows one', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await newPhoto(ctx, user.id, '2023-05-01T10:00:00', { preview: false, exif: { model: 'Canon R6' } });

    const recap = await sut.getYear(factory.auth({ user }), 2023);

    expect(recap.count).toBe(1);
    expect(recap.firstAsset).toBeNull();
    expect(recap.busiestDay).toMatchObject({ count: 1, asset: null });
  });

  it('picks a favourite for a month, else a photo a camera took', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    for (let day = 1; day <= 5; day++) {
      await newPhoto(ctx, user.id, `2023-03-0${day}T10:00:00`);
      await newPhoto(ctx, user.id, `2023-04-0${day}T10:00:00`);
    }
    const favorite = await newPhoto(ctx, user.id, '2023-03-10T10:00:00');
    await ctx.database.insertInto('asset_favorite').values({ assetId: favorite, userId: user.id }).execute();
    const camera = await newPhoto(ctx, user.id, '2023-04-10T10:00:00', { exif: { make: 'Canon', model: 'Canon R6' } });

    const { periods, cameras } = await sut.getYear(factory.auth({ user }), 2023);

    expect(periods[2]!.asset?.id).toBe(favorite);
    expect(periods[3]!.asset?.id).toBe(camera);
    expect(cameras).toEqual([{ name: 'Canon R6', count: 1 }]);
  });

  it('does not take an import for the busiest day', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    for (let minute = 10; minute < 20; minute++) {
      await newPhoto(ctx, user.id, `2023-10-13T10:${minute}:00`);
      await newPhoto(ctx, user.id, `2023-10-13T11:${minute}:00`, { exif: { model: '' } });
    }
    await newPhoto(ctx, user.id, '2023-06-01T10:00:00', { exif: { model: 'Canon R6' } });
    const place = await newPhoto(ctx, user.id, '2023-06-01T12:00:00', { exif: lisbon });
    await newPhoto(ctx, user.id, '2023-06-01T14:00:00');
    await newPhoto(ctx, user.id, '2023-07-01T10:00:00', { exif: hamburg });

    const { busiestDay, count } = await sut.getYear(factory.auth({ user }), 2023);

    expect(count).toBe(24);
    expect(busiestDay).toMatchObject({ date: '2023-06-01', count: 2, city: 'Lisbon' });
    // June already shows the photo with a camera; the one with neither is not of this day
    expect(busiestDay!.asset!.id).toBe(place);
  });

  it('has no busiest day without a camera or a place', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await newPhoto(ctx, user.id, '2023-10-13T10:00:00');
    await expect(sut.getYear(factory.auth({ user }), 2023)).resolves.toMatchObject({ count: 1, busiestDay: null });
  });

  // Each photo is better than all before it, whatever their ids.
  it('ranks what it knows about a photo', async () => {
    const { ctx } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Ada' });
    const exif = { model: 'Canon R6' };
    const quality = (assetId: string, sharpness: number, isScreenshot = false) =>
      ctx.database
        .insertInto('asset_quality')
        .values({ assetId, ownerId: user.id, sharpness, isScreenshot, version: 1, screenshotVersion: 1 })
        .execute();
    const people = [person.personGroupId];

    const screenshot = await newPhoto(ctx, user.id, at(1), { exif, people });
    await quality(screenshot, 900, true);
    const noCamera = await newPhoto(ctx, user.id, at(2));
    const video = await newPhoto(ctx, user.id, at(3), { exif, type: AssetType.Video, people });
    const nobody = await newPhoto(ctx, user.id, at(4), { exif });
    const blurry = await newPhoto(ctx, user.id, at(5), { exif });
    await quality(blurry, 5);
    const sharp = await newPhoto(ctx, user.id, at(6), { exif });
    await quality(sharp, 500);
    const stranger = await newPhoto(ctx, user.id, at(7), { exif, strangers: 1 });
    const named = await newPhoto(ctx, user.id, at(8), { exif, people });
    const starred = await newPhoto(ctx, user.id, at(9));
    await ctx.newExif({ assetId: starred, rating: 5 });
    const favorite = await newPhoto(ctx, user.id, at(10));
    await ctx.database.insertInto('asset_favorite').values({ assetId: favorite, userId: user.id }).execute();

    const range = { from: new Date('2023-01-01Z'), before: new Date('2024-01-01Z') };
    const picks = await ctx.get(RecapRepository).getPicks({ id: user.id }, range, 'month');

    expect(picks.map(({ id }) => id)).toEqual(
      [screenshot, noCamera, video, nobody, blurry, sharp, stranger, named, starred, favorite].toReversed(),
    );
  });

  it('shows another photo on the next page, not one of the same moment', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const exif = { ...lisbon, model: 'Canon R6' };
    const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Ada' });
    const one = await newPhoto(ctx, user.id, '2023-06-01T10:00:00', { exif, people: [person.personGroupId] });
    const two = await newPhoto(ctx, user.id, '2023-06-01T10:00:20', { exif, people: [person.personGroupId] });
    const other = await newPhoto(ctx, user.id, '2023-06-01T15:00:00', { exif });
    // so that neither end of the year is one of them
    await newPhoto(ctx, user.id, '2023-01-01T10:00:00');
    await newPhoto(ctx, user.id, '2023-12-01T10:00:00');

    const { periods, busiestDay } = await sut.getYear(factory.auth({ user }), 2023);

    expect([one, two]).toContain(periods[5]!.asset?.id);
    expect(busiestDay!.asset?.id).toBe(other);
  });

  it('finds the trip, the new place and a photo from there', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await newPhoto(ctx, user.id, '2022-01-01T10:00:00', { exif: hamburg });
    await newPhoto(ctx, user.id, '2023-01-01T10:00:00', { exif: hamburg });
    await newPhoto(ctx, user.id, '2023-01-02T10:00:00', { exif: hamburg });
    const trip = await newPhoto(ctx, user.id, '2023-06-01T10:00:00', { exif: lisbon });

    const recap = await sut.getYear(factory.auth({ user }), 2023);

    expect(recap).toMatchObject({ tripCount: 1, cityCount: 2, home: { city: 'Hamburg' } });
    expect(recap.furthest).toMatchObject({ city: 'Lisbon', asset: { id: trip } });
    expect(recap.newPlaces.map(({ city, asset }) => [city, asset?.id])).toEqual([['Lisbon', trip]]);
  });

  it('ranks named people, tells who is new, and leaves hidden and unnamed ones out', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const { person: ada } = await ctx.newPerson({ ownerId: user.id, name: 'Ada' });
    const { person: ben } = await ctx.newPerson({ ownerId: user.id, name: 'Ben' });
    const { person: hidden } = await ctx.newPerson({ ownerId: user.id, name: 'Eve', isHidden: true });
    const { person: unnamed } = await ctx.newPerson({ ownerId: user.id, name: '' });
    const [a, b] = [ada.personGroupId, ben.personGroupId];
    await newPhoto(ctx, user.id, '2022-01-01T10:00:00', { people: [a] });
    for (const day of [1, 2]) {
      await newPhoto(ctx, user.id, `2023-02-0${day}T10:00:00`, {
        people: [a, b, hidden.personGroupId, unnamed.personGroupId],
      });
    }
    const together = await newPhoto(ctx, user.id, '2023-02-03T10:00:00', { people: [a, b, unnamed.personGroupId] });
    await newPhoto(ctx, user.id, '2023-02-03T11:00:00', { people: [a] });
    const party = await newPhoto(ctx, user.id, '2023-07-01T11:00:00', { strangers: 7 });

    const recap = await sut.getYear(factory.auth({ user }), 2023);

    expect(recap.people).toEqual([
      { id: a, name: 'Ada', isPet: false, count: 4, days: 3, firstDate: '2022-01-01' },
      { id: b, name: 'Ben', isPet: false, count: 3, days: 3, firstDate: '2023-02-01' },
    ]);
    expect(recap.newPeople.map(({ name }) => name)).toEqual(['Ben']);
    expect(recap.pair).toMatchObject({ count: 3 });
    expect(recap.pair!.people.map(({ name }) => name).toSorted()).toEqual(['Ada', 'Ben']);
    // The only photo of the two without the hidden person.
    expect(recap.pair!.asset?.id).toBe(together);
    expect(recap.biggestGroup).toMatchObject({ people: 7, asset: { id: party } });
  });

  it('adds up the length of the videos', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await newPhoto(ctx, user.id, '2023-02-01T10:00:00', { type: AssetType.Video, duration: 90_000 });
    await newPhoto(ctx, user.id, '2023-02-01T11:00:00', { type: AssetType.Video, duration: 30_000 });
    await newPhoto(ctx, user.id, '2023-02-01T12:00:00');

    await expect(sut.getYear(factory.auth({ user }), 2023)).resolves.toMatchObject({
      count: 3,
      videoCount: 2,
      videoSeconds: 120,
    });
  });

  it('numbers photos over the whole library in the order they were taken', async () => {
    const { ctx } = setup();
    const { user } = await ctx.newUser();
    await newPhoto(ctx, user.id, '2023-02-01T10:00:00');
    const second = await newPhoto(ctx, user.id, '2023-03-01T10:00:00');
    await newPhoto(ctx, user.id, '2024-02-01T10:00:00');

    const rows = await ctx
      .get(RecapRepository)
      .getMilestones({ id: user.id }, new Date('2025-01-01T00:00:00Z'), [2, 9]);

    expect(rows.map(({ number, id }) => [number, id])).toEqual([[2, second]]);
  });

  it('lists only the years with enough photos', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await newPhoto(ctx, user.id, '2021-02-01T10:00:00');
    for (let day = 10; day < 20; day++) {
      await newPhoto(ctx, user.id, `2023-02-${day}T10:00:00`);
    }

    const { years, allTimeCount, since } = await sut.getAll(factory.auth({ user }));

    expect(years.map(({ year, count }) => [year, count])).toEqual([[2023, 10]]);
    expect(years[0]!.asset).not.toBeNull();
    expect({ allTimeCount, since }).toEqual({ allTimeCount: 11, since: '2021-02-01' });
  });
});
