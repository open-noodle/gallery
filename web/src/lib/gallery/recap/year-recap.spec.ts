import { insertLoadedMemory, memoryPagesQuery } from '#lib/gallery/queries/memory-pages.query.ts';
import { isNewYearRecap, laneOrder, memoryHref, playable, recapYear } from '#lib/gallery/recap/year-recap.ts';
import { queryClient } from '#lib/queries/client.ts';
import { factory } from '#test/common/factories.ts';
import { MemoryType, type MemoryResponseDto } from '@immich/sdk';
import { DateTime } from 'luxon';

const recap = (overrides: Partial<MemoryResponseDto> = {}) =>
  factory.memory({
    id: 'recap',
    type: MemoryType.Rule,
    data: { ruleId: 'year_recap', context: { year: 2025, count: 20 } },
    showAt: '2026-01-01T00:00:00.000Z',
    assets: [factory.asset({ id: 'photo' })],
    ...overrides,
  });
const other = (id: string, overrides: Partial<MemoryResponseDto> = {}) =>
  factory.memory({ id, assets: [factory.asset({ id: `${id}-photo` })], ...overrides });

it('recapYear knows a recap from every other memory', () => {
  expect(recapYear(recap())).toBe(2025);
  expect(recapYear(recap({ data: { ruleId: 'season_recap', context: { year: 2025 } } }))).toBeUndefined();
  expect(recapYear(recap({ data: { ruleId: 'year_recap' } }))).toBeUndefined();
  expect(recapYear(other('a'))).toBeUndefined();
});

it('opens the pages of a recap and the viewer for the others', () => {
  expect(memoryHref(recap(), { isSaved: true })).toBe('/recaps/recap');
  expect(memoryHref(other('a'), { isSaved: true })).toBe('/memories/a?assetId=a-photo&isSaved=true');
  expect(playable([other('a'), recap(), other('b')]).map(({ id }) => id)).toEqual(['a', 'b']);
});

describe('isNewYearRecap', () => {
  // `showAt` is a calendar date: the same moments of the wall clock count wherever the viewer is
  it.each(['Pacific/Auckland', 'UTC', 'America/Los_Angeles'])('lasts a week, or until it is opened, in %s', (zone) => {
    const at = (time: string) => DateTime.fromISO(time, { zone }) as DateTime<true>;
    expect(isNewYearRecap(recap(), at('2025-12-31T23:59'))).toBe(false);
    expect(isNewYearRecap(recap(), at('2026-01-01T00:01'))).toBe(true);
    expect(isNewYearRecap(recap(), at('2026-01-07T23:59'))).toBe(true);
    expect(isNewYearRecap(recap(), at('2026-01-08T00:01'))).toBe(false);
    expect(isNewYearRecap(recap({ seenAt: '2026-01-02T00:00:00.000Z' }), at('2026-01-03T00:00'))).toBe(false);
    expect(isNewYearRecap(other('a', { showAt: '2026-01-01T00:00:00.000Z' }), at('2026-01-03T00:00'))).toBe(false);
  });
});

describe('with a new recap', () => {
  const day = (offset: number) => DateTime.utc().startOf('day').plus({ days: offset }).toISO()!;
  const ids = (memories: MemoryResponseDto[]) => memories.map(({ id }) => id);

  it('today starts with it, then the birthdays, and only with the birthdays once it is opened', () => {
    const birthday = other('birthday', { type: MemoryType.Birthday });
    expect(ids(laneOrder([other('a'), birthday, recap({ showAt: day(-2) })]))).toEqual(['recap', 'birthday', 'a']);
    expect(ids(laneOrder([other('a'), birthday, recap({ showAt: day(-2), seenAt: day(-1) })]))).toEqual([
      'birthday',
      'a',
      'recap',
    ]);
  });

  it('a memory opened by link is placed after it, as the server would', () => {
    const query = memoryPagesQuery({ order: 'desc' as never });
    const memories = [
      other('upcoming', { showAt: day(2) }),
      recap({ showAt: day(-3) }),
      other('today', { showAt: day(0) }),
      other('old', { showAt: day(-9) }),
    ];
    queryClient.setQueryData(query.queryKey, { pages: [{ memories, total: 5 }], pageParams: [1] });
    insertLoadedMemory({ order: 'desc' as never }, other('yesterday', { showAt: day(-1) }));
    const { pages } = queryClient.getQueryData(query.queryKey)!;
    expect(ids(pages[0].memories)).toEqual(['upcoming', 'recap', 'today', 'yesterday', 'old']);
  });
});
