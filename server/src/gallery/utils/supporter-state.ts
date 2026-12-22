// What the supporter corner shows (specs/2026-12-21-supporter-program-design.md, "Corner").
// Supporter status is per Gallery (all keys on the server); everything else is per person.
import { coverage, type SupporterDesign } from 'src/gallery/utils/supporter-key.js';

const DAY_MS = 86_400_000;
const FIRST_DAYS = 14;
const NOT_NOW_DAYS = 30;
const NUDGE_DAYS = 14;
/** After supporter time ends, the thank-you card shows this long, then the small card asks again. */
const QUIET_DAYS = 30;

export interface SupporterStateInput {
  now: Date;
  keys: Array<{ issuedDay: number; months: number; userId: string | null }>;
  me: {
    userId: string;
    firstSeenAt: Date;
    notNowAt: Date | null;
    design: SupporterDesign;
    flower: number;
    lastNudgeAt: Date | null;
    gaveSmall: boolean;
  };
  publicUsers: boolean;
  userNames: Record<string, string>;
}

export interface SupporterState {
  card: 'none' | 'big' | 'small' | 'thanks';
  badge: 'none' | 'supporter' | 'past';
  until: string | null;
  endedOn: string | null;
  supporters: string[];
  anonymousSupporter: boolean;
  design: SupporterDesign;
  flower: number;
  nudge: boolean;
  isMine: boolean;
  membersSeeEachOther: boolean;
}

const isoDay = (date: Date) => date.toISOString().slice(0, 10);
const daysSince = (now: Date, date: Date) => (now.getTime() - date.getTime()) / DAY_MS;

export const computeSupporterState = ({
  now,
  keys,
  me,
  publicUsers,
  userNames,
}: SupporterStateInput): SupporterState => {
  const full = keys.filter((key) => key.months > 0);
  const { end } = coverage(full);
  const base = {
    until: null,
    endedOn: null,
    supporters: [] as string[],
    anonymousSupporter: false,
    design: me.design,
    flower: me.flower,
    nudge: false,
    isMine: full.some((key) => key.userId === me.userId),
    membersSeeEachOther: publicUsers,
  };

  // `end` is the last covered day, covered to its end.
  if (end && now.getTime() < end.getTime() + DAY_MS) {
    const ids = [...new Set(full.map((key) => key.userId))];
    const named = publicUsers ? ids.filter((id): id is string => !!id && !!userNames[id]) : [];
    return {
      ...base,
      card: 'none',
      badge: 'supporter',
      until: isoDay(end),
      supporters: named.map((id) => userNames[id]),
      anonymousSupporter: named.length < ids.length,
    };
  }

  if (end) {
    const card = daysSince(now, end) < QUIET_DAYS ? 'thanks' : 'small';
    return { ...base, card, badge: 'past', endedOn: isoDay(end) };
  }

  if (daysSince(now, me.firstSeenAt) < FIRST_DAYS) {
    return { ...base, card: 'none', badge: 'none' };
  }
  if (me.notNowAt && daysSince(now, me.notNowAt) < NOT_NOW_DAYS) {
    return { ...base, card: 'small', badge: 'none' };
  }
  const nudge = !me.gaveSmall && (!me.lastNudgeAt || daysSince(now, me.lastNudgeAt) >= NUDGE_DAYS);
  return { ...base, card: 'big', badge: 'none', nudge };
};
