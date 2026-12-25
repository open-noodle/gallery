import { DateTime } from 'luxon';
import { SEASON_MONTHS, Season, seasonYearOf } from 'src/gallery/services/memory-rules/season.util.js';
import { DescribeRelative, DescribeWords, describeWords } from 'src/gallery/utils/describe-words.js';

// `POST /search/describe`: a sentence becomes search filters by comparing its words with what this viewer has: the names of
// people, the places photos were taken, and dates. No language model. What is left over is searched for as it is.
// Design: specs/2026-12-23-create-design.md.

export type DescribePlaceKind = 'city' | 'state' | 'country';
export type DescribeKnown = {
  people: Array<{ id: string; name: string }>;
  cities: string[];
  states: string[];
  countries: string[];
};

type Period = { after: Date; before: Date; label: string };

export type DescribePart = { text: string; label: string } &
  /** Everyone of that name: people who are called exactly the same cannot be told apart by asking. */
  (
    | { kind: 'person'; ids: string[] }
    /** People of different names share this first name, so nobody was chosen. */
    | { kind: 'unclear'; options: string[] }
    | { kind: 'place'; place: DescribePlaceKind }
    | { kind: 'time'; after: Date; before: Date }
    | { kind: 'favorite' }
    | { kind: 'search' }
  );

export type Description = { title: string; parts: DescribePart[] };

type Word = { text: string; folded: string; start: number; end: number; used: boolean };
type Found = DescribePart & { at: number };

const YEAR = /^(19|20)\d\d$/;
/** Between two years, besides a dash. */
const UNTIL = new Set([
  'to',
  'until',
  'till',
  'and',
  'bis',
  'und',
  'a',
  'au',
  'et',
  'al',
  'e',
  'tot',
  'en',
  'do',
  'i',
  'по',
  'до',
  'и',
  'y',
  '到',
  '至',
]);
/** Before a word that could be a month or a name, these make it a month. */
const DURING = new Set(['in', 'im', 'en', 'w', 'в', 'since', 'during', 'nel']);
/** Places that are everyday words too: they need their capital. */
const EVERYDAY = new Set([
  'bath',
  'bar',
  'best',
  'cork',
  'deal',
  'hull',
  'male',
  'man',
  'mobile',
  'nice',
  'orange',
  'reading',
  'sale',
  'sandwich',
  'split',
  'ware',
]);
/** English, and the only months that are other words too. */
const DOUBTFUL_MONTHS = new Set(['may', 'march']);
/** Their months change with the grammar in more ways than Intl knows. */
const INFLECTED = new Set(['ru', 'uk', 'be', 'pl', 'cs', 'sk', 'hr', 'sr', 'bg', 'sl']);

/** Without accents and case. The Polish ł is a letter of its own to Unicode, but people leave its stroke out too. */
export const fold = (text: string) =>
  text.normalize('NFKD').replaceAll(/\p{M}/gu, '').toLowerCase().replaceAll('ł', 'l');

/** Words, and every Chinese character as one: names and dates are then found the same way in every language. */
const split = (text: string): Word[] =>
  text
    .matchAll(/\p{Script=Han}|(?:(?!\p{Script=Han})[\p{L}\p{N}\p{M}])+/gu)
    .map((match) => ({
      text: match[0],
      folded: fold(match[0]),
      start: match.index,
      end: match.index + match[0].length,
      used: false,
    }))
    .toArray();

const upperFirst = (text: string, language: string) => {
  const [first = ''] = text;
  return first.toLocaleUpperCase(language) + text.slice(first.length);
};

/** A language Intl takes; the web's own names have an underscore (`zh_Hans`). */
const languageOf = (wanted = 'en') => {
  try {
    return Intl.getCanonicalLocales(wanted.replaceAll('_', '-'))[0] ?? 'en';
  } catch {
    return 'en';
  }
};

/** `zh` of `zh-Hans`. */
const baseOf = (language: string) => new Intl.Locale(language).language;

const relativeFor = (own: DescribeRelative, en: DescribeRelative): DescribeRelative => {
  const both = (key: keyof Omit<DescribeRelative, 'counts'>) => [...(own[key] ?? []), ...(en[key] ?? [])];
  return {
    counts: en.counts.map((count, k) => [...(own.counts[k] ?? []), ...count]),
    years: both('years'),
    months: both('months'),
    weeks: both('weeks'),
    days: both('days'),
    agoBefore: both('agoBefore'),
    agoAfter: both('agoAfter'),
    lastFew: both('lastFew'),
    beforeLast: both('beforeLast'),
    yearBeforeLast: both('yearBeforeLast'),
    since: both('since'),
    tillNow: both('tillNow'),
    about: both('about'),
    or: both('or'),
  };
};

const wordsFor = (language: string): DescribeWords => {
  const own = describeWords[baseOf(language)];
  const en = describeWords.en;
  if (!own || own === en) {
    return en;
  }
  const both = <K extends keyof Omit<DescribeWords, 'seasons' | 'relative'>>(key: K) => [
    ...(own[key] ?? []),
    ...(en[key] ?? []),
  ];
  const season = (key: Season) => [...own.seasons[key], ...en.seasons[key]];
  return {
    now: both('now'),
    last: both('last'),
    year: both('year'),
    month: both('month'),
    week: both('week'),
    lastYear: both('lastYear'),
    thisYear: both('thisYear'),
    today: both('today'),
    yesterday: both('yesterday'),
    seasons: { spring: season('spring'), summer: season('summer'), autumn: season('autumn'), winter: season('winter') },
    favorites: both('favorites'),
    relative: relativeFor(own.relative, en.relative),
    noise: both('noise'),
  };
};

class Sentence {
  readonly words: Word[];
  readonly parts: Found[] = [];

  constructor(readonly text: string) {
    this.words = split(text);
  }

  /** Whether these words stand at `at`, and nothing has them yet. */
  has(at: number, phrase: string[]) {
    return phrase.length > 0 && phrase.every((word, k) => this.isFree(at + k) && this.words[at + k].folded === word);
  }

  isFree(at: number) {
    return at >= 0 && at < this.words.length && !this.words[at].used;
  }

  /** The longest of the phrases that stands at `at`: how many words it has, or 0. */
  longest(at: number, phrases: string[][]) {
    return Math.max(0, ...phrases.filter((phrase) => this.has(at, phrase)).map((phrase) => phrase.length));
  }

  /** How many words the longest of the phrases has that ends right before `at`, or 0. */
  longestBefore(at: number, phrases: string[][]) {
    return Math.max(
      0,
      ...phrases.filter((phrase) => this.has(at - phrase.length, phrase)).map((phrase) => phrase.length),
    );
  }

  /** The words `from` up to `to`, as they were typed. */
  slice(from: number, to: number) {
    return this.text.slice(this.words[from].start, this.words[to - 1].end);
  }

  take(from: number, to: number) {
    for (let k = from; k < to; k++) {
      this.words[k].used = true;
    }
  }

  add(from: number, to: number, part: DescribePart) {
    this.take(from, to);
    this.parts.push({ ...part, at: from });
  }
}

const phrasesOf = (texts: string[] = []) => texts.map((text) => split(text).map(({ folded }) => folded));

type Which = 'now' | 'last' | 'beforeLast';

/** What is given of a time, before it is put together. */
type Given = { year?: number; until?: number; month?: number; day?: number; season?: Season; which?: Which };

const periodOf = (
  given: Given,
  seasonWord: string | undefined,
  now: DateTime,
  language: string,
): Period | undefined => {
  const { month, day, season, until } = given;
  const label = (options: Intl.DateTimeFormatOptions, from: DateTime) =>
    new Intl.DateTimeFormat(language, { ...options, timeZone: 'UTC' }).format(from.toJSDate());
  const period = (from: DateTime, to: DateTime, text: string): Period => ({
    after: from.toJSDate(),
    before: to.toJSDate(),
    label: upperFirst(text, language),
  });

  if (until !== undefined && given.year !== undefined) {
    return period(DateTime.utc(given.year), DateTime.utc(until + 1), `${given.year} – ${until}`);
  }

  if (month === undefined && season === undefined) {
    const from = given.year === undefined ? undefined : DateTime.utc(given.year);
    return from && period(from, from.plus({ years: 1 }), String(given.year));
  }

  const startIn = (year: number) => DateTime.utc(year, month ?? SEASON_MONTHS[season!][0], 1);
  const length = { months: month === undefined ? 3 : 1 };
  let year = given.year;
  if (year === undefined) {
    // The last one that has begun; after "last", the last one that is over; "before last", the one before that.
    year = now.year;
    const isPast = (from: DateTime) => (given.which ? from.plus(length) <= now : from <= now);
    if (given.which === 'now' && season) {
      year = seasonYearOf(now.month, now.year);
    } else if (given.which !== 'now') {
      while (!isPast(startIn(year))) {
        year--;
      }
      year -= given.which === 'beforeLast' ? 1 : 0;
    }
  }

  if (month !== undefined && day !== undefined) {
    const date = DateTime.utc(year, month, day);
    return date.isValid
      ? period(date, date.plus({ days: 1 }), label({ year: 'numeric', month: 'long', day: 'numeric' }, date))
      : undefined;
  }

  const from = startIn(year);
  if (month !== undefined) {
    return period(from, from.plus(length), label({ year: 'numeric', month: 'long' }, from));
  }
  const name = season === 'winter' ? `${year}/${String((year + 1) % 100).padStart(2, '0')}` : String(year);
  return period(from, from.plus(length), `${seasonWord} ${name}`);
};

/** The months by their name, in English and in the language, as they stand alone and as they stand in a date. */
const monthPhrases = (language: string) => {
  const months: Array<{ month: number; phrase: string[] }> = [];
  for (let month = 1; month <= 12; month++) {
    const date = new Date(Date.UTC(2023, month - 1, 5));
    // Traditional Chinese has only "6月" in Intl, but people write "六月" too.
    for (const locale of new Set(['en', language, ...(language.startsWith('zh') ? ['zh-Hans'] : [])])) {
      const alone = new Intl.DateTimeFormat(locale, { month: 'long', timeZone: 'UTC' }).format(date);
      const inDate = new Intl.DateTimeFormat(locale, { month: 'long', day: 'numeric', timeZone: 'UTC' })
        .formatToParts(date)
        .find(({ type }) => type === 'month')?.value;
      for (const name of new Set([alone, inDate ?? alone])) {
        const phrase = split(name).map(({ folded }) => folded);
        // Chinese writes "6" and "月" in a date: that is read with the numbers.
        if (phrase.length > 0 && !/^\d+$/.test(phrase[0])) {
          months.push({ month, phrase });
        }
      }
    }
  }
  return months.toSorted((a, b) => b.phrase.length - a.phrase.length);
};

const isLatin = (word: string) => /^[a-z]+$/.test(word);

const stem = (word: string) => word.slice(0, Math.max(2, word.length - 1));

const findMonth = (sentence: Sentence, at: number, months: ReturnType<typeof monthPhrases>, language: string) => {
  const exact = months.find(({ phrase }) => sentence.has(at, phrase));
  if (exact) {
    return { month: exact.month, length: exact.phrase.length };
  }
  const { folded } = sentence.words[at];
  if (/^([1-9]|1[0-2])$/.test(folded) && sentence.has(at + 1, ['月'])) {
    return { month: Number(folded), length: 2 };
  }
  if (!INFLECTED.has(baseOf(language)) || folded.length < 3) {
    return;
  }
  const inflected = months.find(
    ({ phrase: [name] }) =>
      isLatin(name) === isLatin(folded) && Math.abs(name.length - folded.length) <= 1 && folded.startsWith(stem(name)),
  );
  return inflected && { month: inflected.month, length: 1 };
};

/** "three years ago", "the last five years": how many of what, and from where to where it stands. */
const findAmount = (sentence: Sentence, at: number, { relative, ...words }: DescribeWords) => {
  const word = sentence.words[at].folded;
  let count = /^[1-9]\d?$/.test(word) ? Number(word) : 0;
  let length = count > 0 ? 1 : 0;
  for (const [k, names] of relative.counts.entries()) {
    const longest = sentence.longest(at, phrasesOf(names));
    if (longest > length) {
      [count, length] = [k + 1, longest];
    }
  }

  const lastFew = phrasesOf(relative.lastFew);
  // French has it in between: "les cinq dernières années".
  const between = count > 1 ? sentence.longest(at + length, lastFew) : 0;
  const start = at + length + between;
  const alone = { year: words.year, month: words.month, week: words.week, day: [] };
  const units = { year: relative.years, month: relative.months, week: relative.weeks, day: relative.days };
  for (const unit of ['year', 'month', 'week', 'day'] as const) {
    const isOne = count === 0 || between > 0;
    const single = sentence.longest(start, phrasesOf(alone[unit]));
    const size = count === 0 ? single : sentence.longest(start, phrasesOf(units[unit]));
    // "4 last year" are two things.
    if (size === 0 || (isOne && between > 0 && single > 0)) {
      continue;
    }
    const end = start + size;
    const agoAfter = sentence.longest(end, phrasesOf(relative.agoAfter));
    const agoBefore = sentence.longestBefore(at, phrasesOf(relative.agoBefore));
    if (agoAfter > 0 || agoBefore > 0) {
      return { unit, count: count || 1, isAgo: true, from: at - agoBefore, to: end + agoAfter };
    }
    const before = sentence.longestBefore(at, [...lastFew, ...phrasesOf(relative.since)]);
    if (count > 0 && (before > 0 || between > 0)) {
      return { unit, count, isAgo: false, from: at - before, to: end };
    }
  }
};

const findTime = (sentence: Sentence, words: DescribeWords, now: DateTime, language: string, names: Set<string>) => {
  const { relative } = words;
  const lists = {
    now: phrasesOf(words.now),
    last: phrasesOf(words.last),
    beforeLast: phrasesOf(relative.beforeLast),
    year: phrasesOf(words.year),
    month: phrasesOf(words.month),
    week: phrasesOf(words.week),
  };
  const taken = new Set<number>();
  const given: Given = {};
  let whole: Period | undefined;
  let isTillNow = false;
  let seasonWord: string | undefined;
  const mark = (from: number, to: number) => {
    for (let k = from; k < to; k++) {
      taken.add(k);
    }
  };

  /** "last", "before last" or "this" beside `from` up to `to`, on either side. */
  const whichBeside = (from: number, to: number) => {
    for (const which of ['beforeLast', 'last', 'now'] as const) {
      const after = sentence.longest(to, lists[which]);
      if (after > 0) {
        mark(to, to + after);
        return which;
      }
      const before = lists[which].find((phrase) => sentence.has(from - phrase.length, phrase));
      if (before) {
        mark(from - before.length, from);
        return which;
      }
    }
  };

  const months = monthPhrases(language);
  const single = (from: DateTime, unit: 'day' | 'week'): Period => {
    const format = new Intl.DateTimeFormat(language, { dateStyle: 'medium', timeZone: 'UTC' });
    const to = from.plus({ [unit]: 1 });
    const label =
      unit === 'day'
        ? format.format(from.toJSDate())
        : format.formatRange(from.toJSDate(), to.minus({ days: 1 }).toJSDate());
    return { after: from.toJSDate(), before: to.toJSDate(), label };
  };

  const day = now.startOf('day');
  const tomorrow = day.plus({ days: 1 });
  const orWords = phrasesOf(relative.or);

  for (let at = 0; at < sentence.words.length; at++) {
    if (!sentence.isFree(at) || taken.has(at)) {
      continue;
    }
    const word = sentence.words[at];

    const amount = findAmount(sentence, at, words);
    if (amount) {
      const { unit, count, isAgo, from, to } = amount;
      mark(from, to);
      const start = now.startOf(unit).minus({ [unit]: count });
      if (!isAgo) {
        const first = day.minus({ [unit]: count });
        const format = new Intl.DateTimeFormat(language, {
          ...(unit === 'year' || unit === 'month' ? { year: 'numeric', month: 'short' } : { dateStyle: 'medium' }),
          timeZone: 'UTC',
        });
        const label = format.formatRange(first.toJSDate(), day.toJSDate());
        whole ??= { after: first.toJSDate(), before: tomorrow.toJSDate(), label };
      } else if (unit === 'year') {
        given.year ??= start.year;
      } else if (unit === 'month') {
        given.month ??= start.month;
        given.year ??= start.year;
      } else {
        whole ??= single(start, unit);
      }
      at = to - 1;
      continue;
    }

    const tillNow = taken.size > 0 ? sentence.longest(at, phrasesOf(relative.tillNow)) : 0;
    if (tillNow > 0) {
      isTillNow = true;
      mark(at, at + tillNow);
      at += tillNow - 1;
      continue;
    }

    if (YEAR.test(word.folded) && given.year === undefined) {
      given.year = Number(word.folded);
      mark(at, at + 1);
      if (sentence.has(at + 1, ['年'])) {
        mark(at + 1, at + 2);
      }
      const isBeside = /^\s*[-–—]\s*$/.test(sentence.text.slice(word.end, sentence.words[at + 1]?.start ?? word.end));
      const next = taken.has(at + 1) ? at + 2 : at + 1;
      const or = sentence.longest(next, orWords);
      const end = isBeside ? at + 1 : UNTIL.has(sentence.words[next]?.folded) ? next + 1 : or > 0 ? next + or : 0;
      const until = end > 0 && sentence.isFree(end) ? Number(sentence.words[end].folded) : 0;
      // "2019 or 2020" is a time; "2015 or 2020" is two.
      if (YEAR.test(String(until)) && until > given.year && (or === 0 || until === given.year + 1)) {
        given.until = until;
        mark(end + 1, end + 1 + sentence.longest(end + 1, [['年']]));
        mark(at, end + 1);
      }
      continue;
    }

    const month = given.month === undefined ? findMonth(sentence, at, months, language) : undefined;
    if (month) {
      const end = at + month.length;
      const which = whichBeside(at, end);
      // "4 June", "June 4", "4 de junio", "6月4日".
      const day = [at - 1, end, at - 2].find(
        (k) =>
          sentence.isFree(k) &&
          /^([1-9]|[12]\d|3[01])$/.test(sentence.words[k].folded) &&
          (k !== at - 2 || sentence.words[at - 1].folded === 'de'),
      );
      const hasYear = YEAR.test(sentence.words[end]?.folded ?? '') || YEAR.test(sentence.words[at - 1]?.folded ?? '');
      const isSaidSo = day !== undefined || hasYear || which || DURING.has(sentence.words[at - 1]?.folded ?? '');
      const isDoubtful = names.has(word.folded) || (DOUBTFUL_MONTHS.has(word.folded) && word.text === word.folded);
      if (isSaidSo || !isDoubtful) {
        given.month = month.month;
        given.which ??= which;
        mark(at, end);
        if (day !== undefined) {
          given.day = Number(sentence.words[day].folded);
          mark(Math.min(day, at), Math.max(day + 1, end));
          if (sentence.has(day + 1, ['日'])) {
            mark(day + 1, day + 2);
          }
        }
        at = Math.max(at, end - 1);
        continue;
      }
    }

    for (const season of Object.keys(SEASON_MONTHS) as Season[]) {
      const length = sentence.longest(at, phrasesOf(words.seasons[season]));
      if (!(length > 0 && given.season === undefined && given.month === undefined) || names.has(word.folded)) {
        continue;
      }

      given.season = season;
      seasonWord = sentence.slice(at, at + length);
      given.which ??= whichBeside(at, at + length);
      mark(at, at + length);
    }

    const found = (length: number, period: Period) => {
      if (!(length > 0)) {
        return;
      }

      mark(at, at + length);
      whole ??= period;
    };
    found(sentence.longest(at, phrasesOf(words.today)), single(day, 'day'));
    found(sentence.longest(at, phrasesOf(words.yesterday)), single(day.minus({ days: 1 }), 'day'));

    for (const [phrases, year] of [
      [words.thisYear, now.year],
      [words.lastYear, now.year - 1],
      [relative.yearBeforeLast, now.year - 2],
    ] as const) {
      const length = sentence.longest(at, phrasesOf(phrases));
      if (!(length > 0)) {
        continue;
      }

      given.year ??= year;
      mark(at, at + length);
    }

    for (const unit of ['year', 'month', 'week'] as const) {
      const length = sentence.longest(at, lists[unit]);
      const which = length > 0 && !taken.has(at) ? whichBeside(at, at + length) : undefined;
      if (!which) {
        continue;
      }
      mark(at, at + length);
      const start = now.startOf(unit).minus({ [unit]: { now: 0, last: 1, beforeLast: 2 }[which] });
      if (unit === 'year') {
        given.year ??= start.year;
      } else if (unit === 'week') {
        whole ??= single(start, 'week');
      } else {
        given.month ??= start.month;
        given.year ??= start.year;
      }
    }
  }

  let period = whole ?? periodOf(given, seasonWord, now, language);
  if (!period || taken.size === 0) {
    return;
  }

  // "around" and "since" stand in front of all of it.
  const start = Math.min(...taken);
  const since = given.until === undefined ? sentence.longestBefore(start, phrasesOf(relative.since)) : 0;
  const about = sentence.longestBefore(start - since, phrasesOf(relative.about));
  mark(start - since - about, start);
  if ((since > 0 || isTillNow) && given.until === undefined && period.after <= day.toJSDate()) {
    const isYear = given.month === undefined && given.season === undefined && !whole;
    const format = new Intl.DateTimeFormat(language, {
      year: 'numeric',
      ...(!isYear && { month: 'long' }),
      timeZone: 'UTC',
    });
    period = { ...period, before: tomorrow.toJSDate(), label: `${period.label} – ${format.format(day.toJSDate())}` };
  }
  const from = Math.min(...taken);
  const text = [...taken]
    .toSorted((a, b) => a - b)
    .map((k) => sentence.words[k])
    .reduce((all, { text, start }, k, list) => all + (k > 0 && list[k - 1].end < start ? ' ' : '') + text, '');
  for (const k of taken) {
    sentence.take(k, k + 1);
  }
  sentence.parts.push({ kind: 'time', text, ...period, at: from });
};

/** What a word of the sentence can name, by its words. */
type Named = { phrase: string[]; part: (text: string) => DescribePart };

const peopleNames = (people: DescribeKnown['people']): Named[] => {
  const byName = new Map<string, { phrase: string[]; name: string; ids: string[] }>();
  for (const { id, name } of people) {
    const phrase = split(name).map(({ folded }) => folded);
    const key = phrase.join(' ');
    if (key === '') {
      continue;
    }
    const same = byName.get(key);
    byName.set(key, same ? { ...same, ids: [...same.ids, id] } : { phrase, name, ids: [id] });
  }
  const names: Named[] = byName
    .values()
    .map(({ phrase, name, ids }): Named => ({
      phrase,
      part: (text) => ({ kind: 'person', text, label: name, ids }),
    }))
    .toArray();
  const byFirst = new Map<string, { name: string; ids: string[] }[]>();
  for (const { phrase, name, ids } of byName.values()) {
    const [first, ...rest] = phrase;
    // Two letters could be an initial or a word.
    if (rest.length > 0 && first.length > 2 && !byName.has(first)) {
      byFirst.set(first, [...(byFirst.get(first) ?? []), { name, ids }]);
    }
  }
  for (const [first, list] of byFirst) {
    const [{ name, ids }] = list;
    names.push({
      phrase: [first],
      part: (text) =>
        list.length === 1
          ? { kind: 'person', text, label: name, ids }
          : { kind: 'unclear', text, label: text, options: list.map(({ name }) => name) },
    });
  }
  return names;
};

const placeNames = ({ cities, states, countries }: DescribeKnown, language: string): Named[] => {
  const named = (names: string[], place: DescribePlaceKind): Named[] =>
    names.map((name) => ({
      phrase: split(name).map(({ folded }) => folded),
      part: (text) => ({ kind: 'place', text, label: name, place }),
    }));
  // Countries are kept in English. Intl knows them in the viewer's language, by their code.
  const english = new Map(countries.map((name) => [fold(name), name]));
  const translated: Named[] = [];
  if (!language.startsWith('en')) {
    const [own, en] = [language, 'en'].map(
      (locale) => new Intl.DisplayNames(locale, { type: 'region', fallback: 'none' }),
    );
    const letters = [...'ABCDEFGHIJKLMNOPQRSTUVWXYZ'];
    for (const code of letters.flatMap((first) => letters.map((second) => first + second))) {
      const name = english.get(fold(en.of(code) ?? ''));
      const theirs = own.of(code);
      if (name && theirs) {
        translated.push(
          ...named([name], 'country').map((one) => ({ ...one, phrase: split(theirs).map(({ folded }) => folded) })),
        );
      }
    }
  }
  // A city that is named like its country or state is meant less often than it.
  return [...named(countries, 'country'), ...translated, ...named(cities, 'city'), ...named(states, 'state')];
};

const findNames = (sentence: Sentence, names: Named[], accept: (word: Word, named: Named) => boolean) => {
  const known = names.filter(({ phrase }) => phrase.length > 0).toSorted((a, b) => b.phrase.length - a.phrase.length);
  for (let at = 0; at < sentence.words.length; at++) {
    const named = known.find((one) => sentence.has(at, one.phrase) && accept(sentence.words[at], one));
    if (!named) {
      continue;
    }
    const to = at + named.phrase.length;
    sentence.add(at, to, named.part(sentence.slice(at, to)));
  }
};

/** What is left. Small words go where something begins or ends, and stay in between: "dog on the beach". */
const leftOver = (sentence: Sentence, noise: string[][]) => {
  const { words } = sentence;
  const isSmall = words.map(() => false);
  for (let at = 0; at < words.length; at++) {
    isSmall.fill(true, at, at + sentence.longest(at, noise));
  }
  const runs: string[] = [];
  let first = -1;
  for (let from = 0; from < words.length; from++) {
    if (words[from].used || isSmall[from]) {
      continue;
    }
    let last = from;
    for (let k = from; k < words.length && !words[k].used; k++) {
      last = isSmall[k] ? last : k;
    }
    first = first === -1 ? from : first;
    runs.push(sentence.slice(from, last + 1));
    from = last;
  }
  return { text: runs.join(' '), from: first };
};

const isCapital = (word: Word) => word.text !== word.text.toLowerCase();
const isLong = (_: Word, { phrase }: Named) => phrase.length > 1;

/** `look`, when somebody picked the words that can be seen, is searched for in place of all that is left of the text. */
export const describe = (
  text: string,
  known: DescribeKnown,
  now: DateTime,
  wanted?: string,
  look?: string,
): Description => {
  const language = languageOf(wanted);
  const words = wordsFor(language);
  const sentence = new Sentence(text);
  const people = peopleNames(known.people);
  const places = placeNames(known, language);
  const noise = phrasesOf(words.noise).toSorted((a, b) => b.length - a.length);
  const small = new Set(noise.filter(({ length }) => length === 1).map(([word]) => word));

  // Whole names first, so "June Carter" is not a month. Then dates, then single words.
  findNames(sentence, people, isLong);
  findNames(sentence, places, isLong);
  const oneWord = new Set(people.filter(({ phrase }) => phrase.length === 1).map(({ phrase }) => phrase[0]));
  findTime(sentence, words, now, language, oneWord);
  const isMeant = (word: Word) => isCapital(word) || !(small.has(word.folded) || EVERYDAY.has(word.folded));
  findNames(sentence, people, isMeant);
  findNames(sentence, places, isMeant);

  const favorites = phrasesOf(words.favorites);
  for (let at = 0; at < sentence.words.length; at++) {
    const length = sentence.longest(at, favorites);
    if (length === 0) {
      continue;
    }
    const text = sentence.slice(at, at + length);
    sentence.add(at, at + length, { kind: 'favorite', text, label: text });
  }

  const rest = leftOver(sentence, noise);
  if (rest.text) {
    sentence.parts.push({ kind: 'search', text: rest.text, label: look ?? rest.text, at: rest.from });
  }

  const seen = new Set<string>();
  const parts = sentence.parts
    .toSorted((a, b) => a.at - b.at)
    .filter((part) => {
      const key = part.kind === 'favorite' ? part.kind : `${part.kind}:${part.label}`;
      return seen.has(key) ? false : seen.add(key);
    })
    .map(({ at: _, ...part }) => part as DescribePart);

  const labels = (kind: DescribePart['kind']) => parts.filter((part) => part.kind === kind).map(({ label }) => label);
  const all = new Intl.ListFormat(language, { type: 'conjunction' });
  const title = [
    all.format(labels('person')),
    all.format(labels('place')),
    ...labels('search'),
    ...labels('time'),
    // Alone it says enough; beside something else it would only make the title longer.
    ...(parts.length === 1 ? labels('favorite') : []),
  ]
    .filter(Boolean)
    .join(', ');
  return { title: upperFirst(title, language), parts };
};
