import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { TimeBucketSize, type TimeBucketAssetResponseDto } from '@immich/sdk';
import { dropEarly, getOpeningMonths, requestEarly, takeEarly } from './early-months';
import { toTimeBucketRequest } from './request-options';

// Hoisted so the module gets sdk.mock.ts's spied SDK; see timeline-manager-grouping.svelte.spec.ts.
vi.mock('@immich/sdk', async (importOriginal) => {
  const module = await importOriginal<typeof import('@immich/sdk')>();
  const mocked = Object.fromEntries(
    Object.entries(module).map(([key, value]) => [key, typeof value === 'function' ? vi.fn() : value]),
  );
  return { ...mocked, default: mocked };
});

const months = [
  { timeBucket: '2024-05-01', count: 80 },
  { timeBucket: '2024-03-01', count: 4 },
  { timeBucket: '2023-12-01', count: 10 },
  { timeBucket: '2023-11-01', count: 10 },
];

describe('getOpeningMonths', () => {
  it('takes the first month at the top', () => {
    expect(getOpeningMonths({ timelineBuckets: months })).toEqual(['2024-05-01']);
  });

  it('takes the months after a small one as well, up to three', () => {
    expect(getOpeningMonths({ timelineBuckets: months }, { year: 2024, month: 3 })).toEqual([
      '2024-03-01',
      '2023-12-01',
      '2023-11-01',
    ]);
  });

  it('finds the first month of a year, also when coming from years', () => {
    const years = [{ timeBucket: '2023-01-01', count: 90, months: [{ month: 12, count: 90 }] }];
    expect(getOpeningMonths({ timelineBuckets: years }, { year: 2023 })).toEqual(['2023-12-01']);
  });

  it('takes nothing for a period that is not there', () => {
    expect(getOpeningMonths({ timelineBuckets: months }, { year: 1999 })).toEqual([]);
  });
});

describe('takeEarly', () => {
  const answer = { id: ['photo'] } as TimeBucketAssetResponseDto;
  const params = () => toTimeBucketRequest({}, '2024-05-01', TimeBucketSize.Month);

  beforeEach(() => {
    vi.clearAllMocks();
    sdkMock.getTimeBucket.mockResolvedValue(answer);
  });
  afterEach(() => vi.restoreAllMocks());

  it('gives the answer once', async () => {
    requestEarly({ grouping: 'month' }, ['2024-05-01']);
    expect(await takeEarly(params())).toBe(answer);
    expect(await takeEarly(params())).toBeUndefined();
    expect(sdkMock.getTimeBucket).toHaveBeenCalledOnce();
  });

  it('gives nothing for other filters', async () => {
    requestEarly({ isFavorite: true }, ['2024-05-01']);
    expect(await takeEarly(params())).toBeUndefined();
  });

  it('gives nothing once the timeline is open', async () => {
    requestEarly({}, ['2024-05-01']);
    dropEarly();
    expect(await takeEarly(params())).toBeUndefined();
  });

  it('gives nothing when the request failed', async () => {
    sdkMock.getTimeBucket.mockRejectedValue(new Error('offline'));
    requestEarly({}, ['2024-05-01']);
    expect(await takeEarly(params())).toBeUndefined();
  });

  it('gives nothing that is no longer fresh', async () => {
    requestEarly({}, ['2024-05-01']);
    const now = performance.now();
    vi.spyOn(performance, 'now').mockReturnValue(now + 6000);
    expect(await takeEarly(params())).toBeUndefined();
  });
});
