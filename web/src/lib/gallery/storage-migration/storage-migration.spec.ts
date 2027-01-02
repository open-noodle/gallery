import { stored } from '#lib/gallery/storage-migration/storage-migration.test-helpers.ts';
import {
  countFiles,
  getDefaultPlan,
  getPlannedFiles,
  subtractFiles,
} from '#lib/gallery/storage-migration/storage-migration.ts';

const own = stored({ originals: 100, sidecars: 10, thumbnails: 200 }, 5000);
const external = stored({ originals: 40, sidecars: 2 }, 700);

const planWith = (overrides: Partial<ReturnType<typeof getDefaultPlan>> = {}) => ({
  ...getDefaultPlan(),
  ...overrides,
});
const without = (...types: ('originals' | 'sidecars' | 'thumbnails')[]) => ({
  ...getDefaultPlan().fileTypes,
  ...Object.fromEntries(types.map((type) => [type, false])),
});

describe('getDefaultPlan', () => {
  it('moves every file type, deletes nothing and leaves external libraries alone', () => {
    const plan = getDefaultPlan();

    expect(Object.values(plan.fileTypes)).toEqual(Array.from({ length: 8 }, () => true));
    expect(plan).toMatchObject({ deleteSource: false, includeExternalLibraries: false, concurrency: 5 });
  });
});

describe('countFiles', () => {
  it('counts every type, or the chosen ones', () => {
    expect(countFiles(own)).toBe(310);
    expect(countFiles(own, without('thumbnails'))).toBe(110);
  });
});

describe('subtractFiles', () => {
  it('leaves what is only in the first count', () => {
    const all = stored({ originals: 140, sidecars: 12, thumbnails: 200 }, 5700);

    expect(subtractFiles(all, own)).toEqual(external);
  });

  it('does not go below zero when a file was added between the two counts', () => {
    expect(subtractFiles(stored({ originals: 99 }, 4900), own)).toEqual(stored({}));
  });
});

describe('getPlannedFiles', () => {
  it('names the files of external libraries that stay out, without counting them', () => {
    expect(getPlannedFiles(planWith(), own, external)).toEqual({
      moves: own,
      count: 310,
      external: 42,
      includesExternal: false,
    });
  });

  it('adds them once they are included', () => {
    expect(getPlannedFiles(planWith({ includeExternalLibraries: true }), own, external)).toEqual({
      moves: stored({ originals: 140, sidecars: 12, thumbnails: 200 }, 5700),
      count: 352,
      external: 42,
      includesExternal: true,
    });
  });

  it('applies the chosen types to them as well', () => {
    const plan = planWith({ includeExternalLibraries: true, fileTypes: without('originals') });
    expect(getPlannedFiles(plan, own, external)).toMatchObject({ count: 212, external: 2, includesExternal: true });

    plan.fileTypes = without('originals', 'sidecars');
    expect(getPlannedFiles(plan, own, external)).toMatchObject({ count: 200, external: 0, includesExternal: false });
  });
});
