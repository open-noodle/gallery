import { describe, expect, it } from 'vitest';
import { dateToDay } from 'src/gallery/utils/supporter-key.js';
import { computeSupporterState, type SupporterStateInput } from 'src/gallery/utils/supporter-state.js';

const NOW = new Date('2027-06-01T12:00:00Z');
const daysAgo = (n: number) => new Date(NOW.getTime() - n * 86_400_000);
const keyDaysAgo = (n: number, months: number, userId: string | null = 'anna') => ({
  issuedDay: dateToDay(daysAgo(n)),
  months,
  userId,
});

const input = (overrides: Partial<SupporterStateInput> = {}, me: Partial<SupporterStateInput['me']> = {}) =>
  ({
    now: NOW,
    keys: [],
    publicUsers: true,
    userNames: { anna: 'Anna', bob: 'Bob' },
    ...overrides,
    me: {
      userId: 'bob',
      firstSeenAt: daysAgo(100),
      notNowAt: null,
      design: 'A',
      flower: 0,
      lastNudgeAt: null,
      gaveSmall: false,
      ...me,
    },
  }) as SupporterStateInput;

describe('computeSupporterState', () => {
  it.each([
    ['first 13 days: nothing', input({}, { firstSeenAt: daysAgo(13) }), 'none', 'none', false],
    ['day 14: big card with nudge', input({}, { firstSeenAt: daysAgo(14) }), 'big', 'none', true],
    ['nudged 13 days ago: no nudge', input({}, { lastNudgeAt: daysAgo(13) }), 'big', 'none', false],
    ['nudged 14 days ago: nudge', input({}, { lastNudgeAt: daysAgo(14) }), 'big', 'none', true],
    ['not now 10 days ago: small', input({}, { notNowAt: daysAgo(10) }), 'small', 'none', false],
    ['not now 31 days ago: big again', input({}, { notNowAt: daysAgo(31) }), 'big', 'none', true],
    [
      '€3 gift 10 days ago: small, no nudge',
      input({}, { notNowAt: daysAgo(10), gaveSmall: true }),
      'small',
      'none',
      false,
    ],
    ['€3 gift 31 days ago: big, no nudge', input({}, { notNowAt: daysAgo(31), gaveSmall: true }), 'big', 'none', false],
    ['active from anyone: pill only', input({ keys: [keyDaysAgo(10, 1)] }), 'none', 'supporter', false],
    [
      'active even in the first days',
      input({ keys: [keyDaysAgo(1, 1)] }, { firstSeenAt: daysAgo(1) }),
      'none',
      'supporter',
      false,
    ],
    ['ended 20 days after 1 month: thanks', input({ keys: [keyDaysAgo(51, 1)] }), 'thanks', 'past', false],
    ['ended 31 days after 1 month: small', input({ keys: [keyDaysAgo(62, 1)] }), 'small', 'past', false],
    ['ended about 3 weeks after 6 months: thanks', input({ keys: [keyDaysAgo(205, 6)] }), 'thanks', 'past', false],
    [
      'ended about 5 weeks after 6 months: small, one month whatever the pass',
      input({ keys: [keyDaysAgo(218, 6)] }),
      'small',
      'past',
      false,
    ],
    [
      'ended long ago: never the big card',
      input({ keys: [keyDaysAgo(900, 1)] }, { notNowAt: daysAgo(400) }),
      'small',
      'past',
      false,
    ],
  ])('%s', (_name, given, card, badge, nudge) => {
    const state = computeSupporterState(given);
    expect([state.card, state.badge, state.nudge]).toEqual([card, badge, nudge]);
  });

  it('gives the end date while active and the ended date after', () => {
    expect(computeSupporterState(input({ keys: [keyDaysAgo(10, 2)] })).until).toBe('2027-07-22');
    const ended = computeSupporterState(input({ keys: [keyDaysAgo(51, 1)] }));
    expect([ended.until, ended.endedOn]).toEqual([null, '2027-05-11']);
  });

  it('the until day is covered to its end, so "supporter until" means what people read', () => {
    // A 2-month key from 2027-01-10 shows "until 2027-03-10" and is still active all of that day.
    const keys = [{ issuedDay: dateToDay(new Date('2027-01-10T00:00:00Z')), months: 2, userId: 'bob' }];
    const at = (iso: string) => computeSupporterState(input({ keys, now: new Date(iso) }));
    expect([at('2027-03-10T23:59:00Z').badge, at('2027-03-10T23:59:00Z').until]).toEqual(['supporter', '2027-03-10']);
    expect([at('2027-03-11T00:00:00Z').badge, at('2027-03-11T00:00:00Z').endedOn]).toEqual(['past', '2027-03-10']);
  });

  it('names supporters only when members can see each other', () => {
    const keys = [keyDaysAgo(10, 1)];
    expect(computeSupporterState(input({ keys })).supporters).toEqual(['Anna']);
    expect(computeSupporterState(input({ keys })).anonymousSupporter).toBe(false);
    const hidden = computeSupporterState(input({ keys, publicUsers: false }));
    expect([hidden.supporters, hidden.anonymousSupporter, hidden.membersSeeEachOther]).toEqual([[], true, false]);
    expect(computeSupporterState(input({ keys })).membersSeeEachOther).toBe(true);
  });

  it('a key restored without a member is anonymous', () => {
    const state = computeSupporterState(input({ keys: [keyDaysAgo(10, 1, null)] }));
    expect([state.supporters, state.anonymousSupporter]).toEqual([[], true]);
  });

  it('isMine is true only for the member who gave', () => {
    expect(computeSupporterState(input({ keys: [keyDaysAgo(10, 1, 'bob')] })).isMine).toBe(true);
    expect(computeSupporterState(input({ keys: [keyDaysAgo(10, 1, 'anna')] })).isMine).toBe(false);
  });

  it('passes design and flower through', () => {
    const state = computeSupporterState(input({}, { design: 'C', flower: 3 }));
    expect([state.design, state.flower]).toEqual(['C', 3]);
  });
});
