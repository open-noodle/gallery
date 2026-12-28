import { BadRequestException, NotFoundException } from '@nestjs/common';
import {
  AssetType,
  CreationLook,
  CreationMake,
  CreationOften,
  CreationStatus,
  CreationWhen,
  JobStatus,
  UserMetadataKey,
} from 'src/enum.js';
import type { CreationPhoto, CreationPhotoFilter } from 'src/gallery/repositories/creation.repository.js';
import { CreationService } from 'src/gallery/services/creation.service.js';
import { FIXED_RULES, MAX_OPEN, MAX_OWN_RULES } from 'src/gallery/utils/creations.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { UserFactory } from 'test/factories/user.factory.js';
import { newUuid } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const DAY = 24 * 60 * 60 * 1000;
const now = new Date('2026-12-24T03:00:00.000Z');
const daysAgo = (days: number) => new Date(now.getTime() - days * DAY);

const photo = (localDateTime = now, more: Partial<CreationPhoto> = {}): CreationPhoto => ({
  id: newUuid(),
  localDateTime,
  thumbhash: null,
  country: null,
  city: null,
  latitude: null,
  longitude: null,
  make: 'Apple',
  model: 'iPhone 17',
  type: AssetType.Image,
  width: 4000,
  height: 3000,
  duration: null,
  ...more,
});

const rule = (more: object = {}) => ({
  id: newUuid(),
  ownerId: 'owner',
  fixedKey: null as string | null,
  name: 'Mine',
  when: CreationWhen.Favorite,
  personId: null,
  words: null,
  make: CreationMake.Styled,
  look: CreationLook.Candy,
  often: CreationOften.Week,
  isEnabled: true,
  createdAt: daysAgo(100),
  lastMadeAt: null as Date | null,
  ...more,
});
const fixed = (fixedKey: string, more: object = {}) => {
  const { isEnabled, ...recipe } = FIXED_RULES[fixedKey];
  return rule({ fixedKey, name: '', ...recipe, isEnabled, ...more });
};

const open = (more: object = {}) => ({
  id: newUuid(),
  ownerId: 'owner',
  ruleId: null as string | null,
  when: CreationWhen.Trip,
  make: CreationMake.Collage,
  look: CreationLook.None,
  place: 'Lisbon',
  status: CreationStatus.Open,
  savedAssetId: null,
  createdAt: daysAgo(1),
  assetIds: [] as string[],
  ...more,
});

const cluster = (city: string, days: [number, number], more: object = {}) => ({
  country: 'Portugal',
  city,
  assetCount: 40,
  dayCount: 5,
  firstDate: daysAgo(days[0]),
  lastDate: daysAgo(days[1]),
  ...more,
});

describe(CreationService.name, () => {
  let sut: CreationService;
  let mocks: ServiceMocks;
  const made = () => mocks.creation.create.mock.calls.map(([creation]) => creation.ruleId);
  const auth = AuthFactory.create();

  beforeEach(() => {
    vi.useFakeTimers({ now, toFake: ['Date'] });
    ({ sut, mocks } = newTestService(CreationService));
    mocks.sharedSpace.getAllMemberSpaceIds.mockResolvedValue([]);
    mocks.sharedSpace.getSpaceIdsForTimeline.mockResolvedValue([]);
    mocks.sharedSpace.getTimelineHiddenScope.mockResolvedValue({
      hiddenSpaceIds: [],
      hiddenAlbumIds: [],
      hiddenAlbumSpacePairs: [],
      hiddenLibraryIds: [],
    });
    mocks.user.getList.mockResolvedValue([UserFactory.create()] as never);
    mocks.creation.getOpen.mockResolvedValue([]);
    mocks.creation.getRules.mockResolvedValue([]);
    mocks.creation.getPhotos.mockResolvedValue([]);
    mocks.memoryRuleAsset.getMemoryLocationClusters.mockResolvedValue([]);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  describe('the nightly job', () => {
    it('stores a recipe with its photos', async () => {
      const favorite = photo();
      const mine = rule();
      mocks.creation.getRules.mockResolvedValue([mine]);
      mocks.creation.getPhotos.mockResolvedValue([photo(daysAgo(2)), favorite]);

      await expect(sut.handleGenerate()).resolves.toBe(JobStatus.Success);

      const { when, make, look } = mine;
      expect(mocks.creation.create).toHaveBeenCalledExactlyOnceWith(
        { ownerId: expect.any(String), ruleId: mine.id, when, make, look, place: null },
        [favorite.id],
      );
      expect(mocks.creation.getPhotos).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ isFavorite: true, unusedBy: mine.id, from: daysAgo(30) }),
      );
    });

    it('skips somebody who turned the memories off', async () => {
      const user = UserFactory.create();
      const metadata = [{ key: UserMetadataKey.Preferences, value: { memories: { enabled: false } } }];
      mocks.user.getList.mockResolvedValue([{ ...user, metadata }] as never);
      await sut.handleGenerate();
      expect(mocks.creation.getOpen).not.toHaveBeenCalled();
      expect(mocks.creation.addFixedRules).not.toHaveBeenCalled();
    });

    it('waits while enough suggestions are open', async () => {
      mocks.creation.getOpen.mockResolvedValue(Array.from({ length: MAX_OPEN }, () => open()));
      mocks.creation.getRules.mockResolvedValue([rule()]);
      mocks.creation.getPhotos.mockResolvedValue([photo()]);
      await sut.handleGenerate();
      expect(made()).toEqual([]);
    });

    it.each([
      [CreationOften.Day, 0, false],
      [CreationOften.Day, 1, true],
      [CreationOften.Week, 6, false],
      [CreationOften.Week, 7, true],
      [CreationOften.Month, 29, false],
      [CreationOften.Month, 30, true],
    ])('at most once a %s: %i days later', async (often, days, isMade) => {
      const mine = rule({ often, lastMadeAt: daysAgo(days) });
      mocks.creation.getRules.mockResolvedValue([mine]);
      mocks.creation.getPhotos.mockResolvedValue([photo()]);
      await sut.handleGenerate();
      expect(made()).toEqual(isMade ? [mine.id] : []);
    });

    it('is not skipped a day when it runs a little earlier than last time', async () => {
      const mine = rule({ often: CreationOften.Week, lastMadeAt: new Date(daysAgo(7).getTime() + 60_000) });
      mocks.creation.getRules.mockResolvedValue([mine]);
      mocks.creation.getPhotos.mockResolvedValue([photo()]);
      await sut.handleGenerate();
      expect(made()).toEqual([mine.id]);
    });

    it('makes one a day: own rules first, then the one that waited longest', async () => {
      const recent = fixed('favorite_noir', { lastMadeAt: daysAgo(10) });
      const never = fixed('photo_booth');
      const own = rule({ lastMadeAt: daysAgo(8) });
      const off = rule({ isEnabled: false });
      const burst = Array.from({ length: 5 }, (_, index) => photo(new Date(now.getTime() + index * 1000)));
      mocks.creation.getPhotos.mockResolvedValue(burst);

      mocks.creation.getRules.mockResolvedValue([off, recent, never, own]);
      await sut.handleGenerate();
      mocks.creation.getRules.mockResolvedValue([off, recent, never]);
      await sut.handleGenerate();
      expect(made()).toEqual([own.id, never.id]);

      mocks.creation.getRules.mockResolvedValue([{ ...own, lastMadeAt: now }, never]);
      await sut.handleGenerate();
      expect(made()).toHaveLength(2);
    });

    it('goes on to the next rule when one finds too little, and to the next user when one fails', async () => {
      mocks.user.getList.mockResolvedValue([UserFactory.create(), UserFactory.create()] as never);
      mocks.creation.getOpen.mockRejectedValueOnce(new Error('broken')).mockResolvedValue([]);
      const collage = rule({ make: CreationMake.Collage });
      const styled = rule();
      mocks.creation.getRules.mockResolvedValue([collage, styled]);
      mocks.creation.getPhotos.mockResolvedValue([photo(daysAgo(2)), photo()]);
      await sut.handleGenerate();
      expect(made()).toEqual([styled.id]);
    });

    it('takes what a fixed rule does from the code, and ignores a rule of a newer version', async () => {
      const old = fixed('favorite_noir', { look: CreationLook.Candy });
      const newer = rule({ fixedKey: 'from_the_future' });
      mocks.creation.getRules.mockResolvedValue([newer, old]);
      mocks.creation.getPhotos.mockResolvedValue([photo()]);
      await sut.handleGenerate();
      expect(mocks.creation.create).toHaveBeenCalledExactlyOnceWith(
        expect.objectContaining({ ruleId: old.id, look: CreationLook.Noir }),
        expect.anything(),
      );
      const listed = await sut.getRules(auth);
      expect(listed.map(({ id }) => id)).toEqual([old.id]);
    });

    it('leaves a kind of a newer version alone', async () => {
      const newer = rule({ make: 'hologram' as CreationMake });
      const known = rule();
      mocks.creation.getRules.mockResolvedValue([newer, known]);
      mocks.creation.getPhotos.mockResolvedValue([photo()]);
      await sut.handleGenerate();
      expect(made()).toEqual([known.id]);
      const listed = await sut.getRules(auth);
      expect(listed.map(({ id }) => id)).toEqual([known.id]);
    });

    it('makes nothing of words without machine learning', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ machineLearning: { enabled: false } });
      mocks.creation.getRules.mockResolvedValue([rule({ when: CreationWhen.Words, words: 'snow' })]);
      mocks.creation.getPhotos.mockResolvedValue([photo()]);
      await sut.handleGenerate();
      expect(made()).toEqual([]);
    });
  });

  describe('trips', () => {
    const home = cluster('Porto', [120, 31], { assetCount: 400, dayCount: 60 });
    const trip = rule({ when: CreationWhen.Trip, make: CreationMake.Collage });
    const photos = Array.from({ length: 9 }, (_, index) => photo(new Date(daysAgo(10).getTime() + index * 3_600_000)));

    const run = async (clusters: object[], unused = photos, { all = photos, rule = trip } = {}) => {
      mocks.memoryRuleAsset.getMemoryLocationClusters.mockImplementation((_, { takenBefore }) =>
        Promise.resolve((takenBefore < daysAgo(20) ? [home] : clusters) as never),
      );
      mocks.creation.getRules.mockResolvedValue([rule]);
      mocks.creation.getPhotos.mockImplementation((_, { unusedBy }: CreationPhotoFilter) =>
        Promise.resolve(unusedBy ? unused : all),
      );
      await sut.handleGenerate();
      return mocks.creation.create.mock.calls.map(([{ place }, ids]) => [place, ids.length]);
    };

    it('suggests one that is over', async () => {
      await expect(run([home, cluster('Lisbon', [12, 8])])).resolves.toEqual([['Lisbon', 5]]);
    });
    it('waits until it is over', async () => {
      await expect(run([cluster('Lisbon', [4, 0])])).resolves.toEqual([]);
    });
    it('is not home, nor an afternoon', async () => {
      await expect(run([home, cluster('Lisbon', [9, 9], { dayCount: 1 })])).resolves.toEqual([]);
    });
    it('makes a film of more of it, with the videos', async () => {
      const longer = Array.from({ length: 30 }, (_, index) =>
        photo(new Date(daysAgo(12).getTime() + index * 3_600_000), index % 5 === 0 ? { type: AssetType.Video } : {}),
      );
      const film = rule({ when: CreationWhen.Trip, make: CreationMake.Film });
      const found = await run([cluster('Lisbon', [12, 8])], longer, { all: longer, rule: film });
      expect(found).toEqual([['Lisbon', 20]]);
      for (const [, filter] of mocks.creation.getPhotos.mock.calls) {
        expect(filter).toMatchObject({ withVideos: true });
      }
    });
    it('makes no film of too few moments', async () => {
      const film = rule({ when: CreationWhen.Trip, make: CreationMake.Film });
      const all = Array.from({ length: 12 }, (_, index) => photo(new Date(daysAgo(10).getTime() + index * 1000)));
      await expect(run([cluster('Lisbon', [12, 8])], all, { all, rule: film })).resolves.toEqual([]);
    });
    it('suggests a trip once', async () => {
      await expect(run([cluster('Lisbon', [12, 8])], photos.slice(1))).resolves.toEqual([]);
    });
  });

  describe('getAll', () => {
    it('leaves out photos that cannot be seen anymore, and a creation left with too few', async () => {
      const [a, b, c, d] = Array.from({ length: 4 }, () => photo());
      const enough = open({ assetIds: [a.id, d.id, b.id, c.id] });
      const tooFew = open({ assetIds: [a.id, b.id, d.id] });
      mocks.creation.getOpen.mockResolvedValue([enough, tooFew]);
      mocks.creation.getPhotos.mockResolvedValue([c, b, a]);
      const all = await sut.getAll(auth);
      expect(all.map(({ id, photos }) => [id, photos.map((photo) => photo.id)])).toEqual([
        [enough.id, [a.id, b.id, c.id]],
      ]);
    });

    it('shows videos in a film only, and says how long they are', async () => {
      const video = photo(now, { type: AssetType.Video, duration: 9500 });
      // Its length is not known yet.
      const other = photo(now, { type: AssetType.Video });
      const gif = photo(now, { duration: 1200 });
      const photos = Array.from({ length: 6 }, () => photo());
      const assetIds = [video, other, gif, ...photos].map(({ id }) => id);
      mocks.creation.getOpen.mockResolvedValue([open({ assetIds }), open({ assetIds, make: CreationMake.Film })]);
      mocks.creation.getPhotos.mockResolvedValue([video, other, gif, ...photos]);
      const [collage, film] = await sut.getAll(auth);
      expect(collage.photos.map(({ id }) => id)).toEqual(assetIds.slice(2));
      expect(film.photos.map(({ duration }) => duration)).toEqual([9500, 0, null, ...photos.map(() => null)]);
      expect(film.photos[0]).toMatchObject({ width: 4000, height: 3000 });
    });

    it('asks for no photos when there is nothing', async () => {
      await expect(sut.getAll(auth)).resolves.toEqual([]);
      expect(mocks.creation.getPhotos).not.toHaveBeenCalled();
    });
  });

  describe('rules', () => {
    const dto = {
      name: 'Snow days',
      when: CreationWhen.Words,
      words: 'snow',
      make: CreationMake.Collage,
      look: CreationLook.Film,
      often: CreationOften.Month,
    };

    it('writes one, without the parts it has no use for', async () => {
      mocks.creation.createRule.mockImplementation((value) => Promise.resolve(rule(value) as never));
      const created = await sut.createRule(auth, { ...dto, personId: newUuid() });
      expect(created).toMatchObject({ ...dto, personId: null, isEnabled: true, fixedKey: null });
      expect(mocks.creation.getPerson).not.toHaveBeenCalled();
    });

    it('gives a film no look', async () => {
      mocks.creation.createRule.mockImplementation((value) => Promise.resolve(rule(value) as never));
      const film = await sut.createRule(auth, { ...dto, make: CreationMake.Film });
      expect(film).toMatchObject({ make: CreationMake.Film, look: CreationLook.None });
      const mine = rule({ when: CreationWhen.Pet, look: CreationLook.Candy });
      mocks.creation.getRules.mockResolvedValue([mine]);
      mocks.creation.updateRule.mockResolvedValue(mine);
      await sut.updateRule(auth, mine.id, { make: CreationMake.Film });
      const values = expect.objectContaining({ make: CreationMake.Film, look: CreationLook.None });
      expect(mocks.creation.updateRule).toHaveBeenCalledWith(auth.user.id, mine.id, values);
    });

    it('has an end', async () => {
      const own = Array.from({ length: MAX_OWN_RULES }, () => rule());
      mocks.creation.getRules.mockResolvedValue(own);
      await expect(sut.createRule(auth, dto)).rejects.toBeInstanceOf(BadRequestException);
      mocks.creation.getRules.mockResolvedValue([fixed('golden_hour'), ...own.slice(1)]);
      mocks.creation.createRule.mockResolvedValue(rule());
      await expect(sut.createRule(auth, dto)).resolves.toBeDefined();
    });

    it('needs a person of your own', async () => {
      const about = { ...dto, when: CreationWhen.Person, personId: newUuid() };
      await expect(sut.createRule(auth, about)).rejects.toThrow('Person not found');
      await expect(sut.preview(auth, about)).rejects.toThrow('Person not found');
      expect(mocks.creation.createRule).not.toHaveBeenCalled();
    });

    it('changes only the switch of a fixed rule, and never deletes one', async () => {
      const golden = fixed('golden_hour');
      mocks.creation.getRules.mockResolvedValue([golden]);
      mocks.creation.updateRule.mockResolvedValue({ ...golden, isEnabled: false });
      await expect(sut.updateRule(auth, golden.id, { name: 'Mine' })).rejects.toBeInstanceOf(BadRequestException);
      await expect(sut.updateRule(auth, golden.id, { isEnabled: false, often: CreationOften.Day })).rejects.toThrow();
      await expect(sut.deleteRule(auth, golden.id)).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.creation.updateRule).not.toHaveBeenCalled();
      await expect(sut.updateRule(auth, golden.id, { isEnabled: false })).resolves.toMatchObject({ isEnabled: false });
    });

    it('checks the whole rule when a part of it changes', async () => {
      const mine = rule();
      mocks.creation.getRules.mockResolvedValue([mine]);
      await expect(sut.updateRule(auth, mine.id, { make: CreationMake.ThenAndNow })).rejects.toThrow('then and now');
      await expect(sut.updateRule(auth, mine.id, { when: CreationWhen.Words })).rejects.toThrow('what the photos');
    });

    it('can be turned off when its person is gone', async () => {
      const mine = rule({ when: CreationWhen.Person, personId: newUuid() });
      mocks.creation.getRules.mockResolvedValue([mine]);
      mocks.creation.updateRule.mockResolvedValue({ ...mine, isEnabled: false });
      await expect(sut.updateRule(auth, mine.id, { isEnabled: false })).resolves.toMatchObject({ isEnabled: false });
    });
  });

  describe('update', () => {
    it('refuses a photo of somebody else, and a creation that is not there', async () => {
      const saved = { status: CreationStatus.Saved, assetId: newUuid() } as const;
      await expect(sut.update(auth, newUuid(), saved)).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.creation.answer).not.toHaveBeenCalled();
      await expect(sut.update(auth, newUuid(), { status: CreationStatus.Dismissed })).rejects.toBeInstanceOf(
        NotFoundException,
      );
    });
  });
});
