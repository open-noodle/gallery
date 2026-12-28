import { ForbiddenException } from '@nestjs/common';
import { AssetType, AssetVisibility, SystemMetadataKey } from 'src/enum.js';
import { DescribeService } from 'src/gallery/services/describe.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { getForAsset } from 'test/mappers.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const anna = 'person:11111111-1111-4111-8111-111111111111';
const ben = 'person:22222222-2222-4222-8222-222222222222';

// The search repository's own type of a row says more than these reads need.
const photo = () => getForAsset(AssetFactory.create()) as never as { id: string };

describe(DescribeService.name, () => {
  let sut: DescribeService;
  let mocks: ServiceMocks;
  const auth = AuthFactory.create();
  const ask = (text: string) => sut.describe(auth, { text, language: 'en', size: 24 });
  const requests = () => mocks.search.searchRandom.mock.calls.map(([, options]) => options);

  beforeEach(() => {
    ({ sut, mocks } = newTestService(DescribeService));
    clearConfigCache();
    mocks.systemMetadata.get.mockResolvedValue(null);
    mocks.partner.getAll.mockResolvedValue([]);
    mocks.sharedSpace.getSpaceIdsForTimeline.mockResolvedValue([]);
    mocks.sharedSpace.getAllMemberSpaceIds.mockResolvedValue([]);
    mocks.filterSuggestion.getFilterSuggestions.mockResolvedValue({
      countries: [],
      cameraMakes: [],
      tags: [],
      people: [
        { id: anna, name: 'Anna Berg' },
        { id: ben, name: 'Ben Alder' },
        { id: 'person:33333333-3333-4333-8333-333333333333', name: 'Ben Birch' },
      ],
      ratings: [],
      mediaTypes: [],
      hasUnnamedPeople: false,
      hasFavorites: true,
      hasAssetsInAlbum: false,
      hasAssetsNotInAlbum: false,
    });
    mocks.filterSuggestion.getCities.mockResolvedValue(['Paris', 'London']);
    mocks.filterSuggestion.getStates.mockResolvedValue([]);
    mocks.filterSuggestion.getCountries.mockResolvedValue(['France']);
    mocks.faceIdentity.resolveScopedPersonTokens.mockImplementation(({ tokens }) =>
      Promise.resolve({
        identityIds: [],
        legacyPersonIds: tokens,
        legacySpacePersonIds: [],
        hasInaccessibleToken: false,
      }),
    );
    mocks.search.searchRandom.mockResolvedValue([]);
    mocks.search.searchSmart.mockResolvedValue({ hasNextPage: false, items: [] });
    mocks.machineLearning.encodeText.mockResolvedValue('[1, 2, 3]');
  });

  it('refuses a shared link', async () => {
    const visitor = AuthFactory.from().sharedLink().build();
    await expect(sut.describe(visitor, { text: 'Anna', size: 24 })).rejects.toBeInstanceOf(ForbiddenException);
    expect(mocks.search.searchRandom).not.toHaveBeenCalled();
  });

  it('asks for photos of the timeline that fit everything it understood', async () => {
    const one = photo();
    mocks.search.searchRandom.mockResolvedValue([one] as never);

    const result = await ask('Anna in Paris, June 2023, favorites');

    expect(requests()).toEqual([
      expect.objectContaining({
        personIds: [anna],
        city: 'Paris',
        takenAfter: new Date('2023-06-01'),
        takenBefore: new Date('2023-07-01'),
        isFavorite: true,
        type: AssetType.Image,
        visibility: AssetVisibility.Timeline,
        withSharedSpaces: true,
      }),
    ]);
    expect(mocks.search.searchSmart).not.toHaveBeenCalled();
    expect(result.title).toBe('Anna Berg, Paris, June 2023');
    expect(result.assets.map(({ id }) => id)).toEqual([one.id]);
    expect(result.parts.every(({ isUsed }) => isUsed)).toBe(true);
  });

  it('searches for what is left', async () => {
    const one = photo();
    mocks.search.searchSmart.mockResolvedValue({ hasNextPage: false, items: [one] as never });

    const result = await ask('sunsets in Paris');

    expect(mocks.machineLearning.encodeText).toHaveBeenCalledWith(
      'sunsets',
      expect.objectContaining({ language: 'en' }),
    );
    expect(mocks.search.searchSmart.mock.calls[0][1]).toMatchObject({ city: 'Paris', type: AssetType.Image });
    expect(result.assets).toHaveLength(1);
  });

  it('searches for the words that were picked, and only where something is left', async () => {
    mocks.search.searchSmart.mockResolvedValue({ hasNextPage: false, items: [photo()] as never });

    const text = 'it snowed the whole time in Paris';
    const result = await sut.describe(auth, { text, language: 'en', look: 'snowed', size: 24 });

    expect(mocks.machineLearning.encodeText).toHaveBeenCalledWith('snowed', expect.anything());
    expect(mocks.search.searchSmart.mock.calls[0][1]).toMatchObject({ city: 'Paris' });
    expect(result.title).toBe('Paris, snowed');
    const [left] = result.parts;
    expect(left).toMatchObject({ kind: 'search', label: 'snowed', isUsed: true });
    expect(text).toContain(left.text.split(' ', 1)[0]);
    expect(left.text).not.toBe('snowed');

    mocks.search.searchSmart.mockClear();
    mocks.search.searchRandom.mockResolvedValue([photo()] as never);
    const place = await sut.describe(auth, { text: 'Paris', language: 'en', look: 'snowed', size: 24 });
    expect(mocks.search.searchSmart).not.toHaveBeenCalled();
    expect(place.parts.map(({ kind }) => kind)).toEqual(['place']);
  });

  it('leaves out what it cannot search for without machine learning, and says so', async () => {
    mocks.systemMetadata.get.mockImplementation((key) =>
      Promise.resolve(
        key === SystemMetadataKey.SystemConfig ? ({ machineLearning: { enabled: false } } as never) : null,
      ),
    );
    mocks.search.searchRandom.mockResolvedValue([photo()] as never);

    const result = await ask('sunsets in Paris');

    expect(mocks.search.searchSmart).not.toHaveBeenCalled();
    expect(result.assets).toHaveLength(1);
    expect(result.parts).toEqual([
      expect.objectContaining({ kind: 'search', isUsed: false }),
      expect.objectContaining({ kind: 'place', isUsed: true }),
    ]);

    mocks.search.searchRandom.mockClear();
    await expect(ask('sunsets')).resolves.toMatchObject({ assets: [] });
    expect(mocks.search.searchRandom).not.toHaveBeenCalled();
  });

  it('asks who is meant instead of guessing', async () => {
    const result = await ask('Ben');
    expect(result.parts).toEqual([
      { kind: 'person', text: 'Ben', label: 'Ben', isUsed: false, options: ['Ben Alder', 'Ben Birch'] },
    ]);
    expect(mocks.search.searchRandom).not.toHaveBeenCalled();
  });

  describe('two people with the same full name', () => {
    const otherAnna = 'person:44444444-4444-4444-8444-444444444444';
    beforeEach(async () => {
      const known = await mocks.filterSuggestion.getFilterSuggestions([], {} as never);
      const people = [...known.people, { id: otherAnna, name: 'Anna Berg' }];
      mocks.filterSuggestion.getFilterSuggestions.mockResolvedValue({ ...known, people });
    });

    it.each(['Anna', 'Anna Berg'])('finds photos of either for "%s", and does not ask', async (text) => {
      const [first, second] = [photo(), photo()];
      mocks.search.searchRandom.mockImplementation((_, { personIds }) =>
        Promise.resolve([personIds?.[0] === anna ? first : second] as never),
      );

      const result = await ask(text);

      expect(result.parts).toEqual([{ kind: 'person', text, label: 'Anna Berg', isUsed: true }]);
      expect(requests().map(({ personIds }) => personIds)).toEqual([[anna], [otherAnna]]);
      expect(new Set(result.assets.map(({ id }) => id))).toEqual(new Set([first.id, second.id]));
    });

    it('finds either of them together with somebody else', async () => {
      mocks.search.searchRandom.mockResolvedValue([photo()] as never);
      await ask('Anna and Ben Alder');
      expect(requests().map(({ personIds }) => personIds)).toEqual([
        [anna, ben],
        [otherAnna, ben],
      ]);
    });
  });

  it('takes photos of each when nobody is on one together', async () => {
    const [first, second] = [photo(), photo()];
    mocks.search.searchRandom.mockImplementation((_, { personIds }) =>
      Promise.resolve((personIds?.length === 1 ? [personIds[0] === anna ? first : second] : []) as never),
    );

    const result = await ask('Anna and Ben Alder');

    expect(requests().map(({ personIds }) => personIds)).toEqual([[anna, ben], [anna, ben], [anna], [ben]]);
    expect(new Set(result.assets.map(({ id }) => id))).toEqual(new Set([first.id, second.id]));
  });

  it('takes a city and its country as one place, and two cities as two', async () => {
    mocks.search.searchRandom.mockResolvedValue([photo()] as never);
    await ask('Paris, France');
    expect(requests()).toEqual([expect.objectContaining({ city: 'Paris', country: 'France' })]);

    mocks.search.searchRandom.mockClear();
    await ask('Paris and London');
    expect(requests().map(({ city }) => city)).toEqual(['Paris', 'London']);
  });

  it('returns nothing when it understood nothing', async () => {
    await expect(ask('make a collage')).resolves.toEqual({ title: '', parts: [], assets: [] });
    expect(mocks.search.searchRandom).not.toHaveBeenCalled();
  });
});
