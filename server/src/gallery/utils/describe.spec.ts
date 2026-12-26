import { DateTime } from 'luxon';
import { readFileSync } from 'node:fs';
import { DescribeKnown, describe as read } from 'src/gallery/utils/describe.js';

const known: DescribeKnown = {
  people: [
    { id: 'person:anna', name: 'Anna Berg' },
    { id: 'person:ben', name: 'Ben' },
    { id: 'person:biscuit', name: 'Biscuit' },
    { id: 'person:june', name: 'June' },
    { id: 'person:will', name: 'Will' },
    { id: 'person:li', name: '小明' },
    { id: 'person:max1', name: 'Max Alder' },
    { id: 'person:max2', name: 'Max Birch' },
    { id: 'person:none', name: '' },
  ],
  cities: ['Reykjavík', 'New York', 'Nice', 'Paris', 'Luxembourg'],
  states: ['California'],
  countries: ['Iceland', 'France', 'Luxembourg', 'United States of America'],
};
const now = DateTime.utc(2026, 12, 23, 15);
const parts = (text: string, language?: string) =>
  read(text, known, now, language).parts.map((part) =>
    part.kind === 'time'
      ? `time ${part.after.toISOString().slice(0, 10)} ${part.before.toISOString().slice(0, 10)}`
      : part.kind === 'person'
        ? part.ids.join('+')
        : part.kind === 'place'
          ? `${part.place} ${part.label}`
          : part.kind === 'unclear'
            ? `unclear ${part.options.join('/')}`
            : `${part.kind} ${part.text}`,
  );

describe('describe', () => {
  it.each([
    [
      'A collage of Biscuit in Iceland last summer',
      ['person:biscuit', 'country Iceland', 'time 2026-06-01 2026-09-01'],
    ],
    ['anna and ben at the beach', ['person:anna', 'person:ben', 'search beach']],
    ['Anna’s birthday cake, June 2023', ['person:anna', 'search birthday cake', 'time 2023-06-01 2023-07-01']],
    ['sunsets', ['search sunsets']],
    ['sunset over the sea', ['search sunset over the sea']],
    ['photos of our dog on the beach with Ben', ['search dog on the beach', 'person:ben']],
    ['New York 2019-2021', ['city New York', 'time 2019-01-01 2022-01-01']],
    ['Reykjavik from 2019 to 2021', ['city Reykjavík', 'time 2019-01-01 2022-01-01']],
    ['my favourites this year', ['favorite favourites', 'time 2026-01-01 2027-01-01']],
    ['last year', ['time 2025-01-01 2026-01-01']],
    ['last month', ['time 2026-11-01 2026-12-01']],
    ['yesterday', ['time 2026-12-22 2026-12-23']],
    ['this week', ['time 2026-12-21 2026-12-28']],
    ['4 June 2023', ['time 2023-06-04 2023-06-05']],
    ['June 4', ['time 2026-06-04 2026-06-05']],
    ['winter 2023', ['time 2023-12-01 2024-03-01']],
    ['last winter', ['time 2025-12-01 2026-03-01']],
    ['this winter', ['time 2026-12-01 2027-03-01']],
    ['December', ['time 2026-12-01 2027-01-01']],
    ['last December', ['time 2025-12-01 2026-01-01']],
    ['summer of last year', ['time 2025-06-01 2025-09-01']],
    ['make a collage of my best photos', []],
    ['', []],
  ])('reads %j', (text, expected) => {
    expect(parts(text)).toEqual(expected);
  });

  it.each([
    ['photos of June', ['person:june']],
    ['photos from this June', ['time 2026-06-01 2026-07-01']],
    ['June in June 2024', ['person:june', 'time 2024-06-01 2024-07-01']],
    ['Will in Paris', ['person:will', 'city Paris']],
    ['photos that will be nice', []],
    ['a week in Nice', ['search week', 'city Nice']],
    ['we may march', ['search march']],
    ['May in our garden', ['time 2026-05-01 2026-06-01', 'search garden']],
    ['May 2020', ['time 2020-05-01 2020-06-01']],
    ['Max in the garden', ['unclear Max Alder/Max Birch', 'search garden']],
    ['Max Birch in the garden', ['person:max2', 'search garden']],
    ['Luxembourg', ['country Luxembourg']],
    ['ben and Ben', ['person:ben']],
    ['31 February 2024', ['search 31 February 2024']],
  ])('tells names, dates and words apart: %j', (text, expected) => {
    expect(parts(text)).toEqual(expected);
  });

  // Today is Wednesday, 23 December 2026.
  it.each([
    ['three years ago', ['time 2023-01-01 2024-01-01']],
    ['a year ago in Paris', ['time 2025-01-01 2026-01-01', 'city Paris']],
    ['Ben 5 years ago', ['person:ben', 'time 2021-01-01 2022-01-01']],
    ['two months ago', ['time 2026-10-01 2026-11-01']],
    ['two weeks ago', ['time 2026-12-07 2026-12-14']],
    ['ten days ago', ['time 2026-12-13 2026-12-14']],
    ['a couple of years ago', ['time 2024-01-01 2025-01-01']],
    ['in the spring two years ago', ['time 2024-03-01 2024-06-01']],
    ['April three years ago', ['time 2023-04-01 2023-05-01']],
    ['Anna in the last 5 years', ['person:anna', 'time 2021-12-23 2026-12-24']],
    ['the past six months', ['time 2026-06-23 2026-12-24']],
    ['the last two weeks', ['time 2026-12-09 2026-12-24']],
    ['the summer before last with Biscuit', ['time 2025-06-01 2025-09-01', 'person:biscuit']],
    ['the year before last', ['time 2024-01-01 2025-01-01']],
    ['the month before last', ['time 2026-10-01 2026-11-01']],
    ['Ben from 2015 till now', ['person:ben', 'time 2015-01-01 2026-12-24']],
    ['since 2015', ['time 2015-01-01 2026-12-24']],
    ['since June 2023', ['time 2023-06-01 2026-12-24']],
    ['since last summer', ['time 2026-06-01 2026-12-24']],
    ['puppy, around 2019 or 2020', ['search puppy', 'time 2019-01-01 2021-01-01']],
    ['around 2019', ['time 2019-01-01 2020-01-01']],
    // Not a time counted from today.
    ['June 4 last year', ['time 2025-06-04 2025-06-05']],
    ['two dogs', ['search two dogs']],
    ['5 years', ['search 5 years']],
    ['walk around the lake', ['search walk around the lake']],
    ['today', ['time 2026-12-23 2026-12-24']],
  ])('counts from today: %j', (text, expected) => {
    expect(parts(text)).toEqual(expected);
  });

  it.each([
    ['de', 'vor drei Jahren', 'in den letzten fünf Jahren', 'im vorletzten Sommer', 'seit 2015', '2019 oder 2020'],
    ['fr', 'il y a trois ans', 'les cinq dernières années', 'l’avant-dernier été', 'depuis 2015', '2019 ou 2020'],
    ['it', 'tre anni fa', 'negli ultimi cinque anni', 'la penultima estate', 'dal 2015 a oggi', '2019 o 2020'],
    ['nl', 'drie jaar geleden', 'de afgelopen vijf jaar', 'voorvorige zomer', 'sinds 2015', '2019 of 2020'],
    ['pl', 'trzy lata temu', 'ostatnie pięć lat', 'przedostatnie lato', 'od 2015', '2019 lub 2020'],
    ['es', 'hace tres años', 'los últimos cinco años', 'el verano antepasado', 'desde 2015', '2019 o 2020'],
    ['ru', 'три года назад', 'последние пять лет', 'позапрошлым летом', 'с 2015', '2019 или 2020'],
    ['zh_Hans', '三年前', '最近五年', '前年夏天', '2015年至今', '2019年或2020年'],
    ['zh_Hant', '三年前', '過去五年', '前年夏天', '2015年以來', '2019年或2020年'],
  ])('counts from today in %s', (language, ago, few, beforeLast, since, or) => {
    const summer = language.startsWith('zh') ? 'time 2024-06-01 2024-09-01' : 'time 2025-06-01 2025-09-01';
    expect([ago, few, beforeLast, since, or].map((text) => parts(text, language))).toEqual([
      ['time 2023-01-01 2024-01-01'],
      ['time 2021-12-23 2026-12-24'],
      [summer],
      ['time 2015-01-01 2026-12-24'],
      ['time 2019-01-01 2021-01-01'],
    ]);
  });

  it.each([
    ['ru', 'год назад', ['time 2025-01-01 2026-01-01']],
    ['pl', 'rok temu', ['time 2025-01-01 2026-01-01']],
    ['pl', 'zeszłego lata', ['time 2026-06-01 2026-09-01']],
    ['zh_Hans', '两个月前', ['time 2026-10-01 2026-11-01']],
    ['es', 'desde hace dos años', ['time 2024-01-01 2026-12-24']],
  ])('knows how %s says it: %j', (language, text, expected) => {
    expect(parts(text, language)).toEqual(expected);
  });

  it.each([
    ['de', 'Biscuit in Island letzten Sommer', ['person:biscuit', 'country Iceland', 'time 2026-06-01 2026-09-01']],
    ['de', 'Anna im März 2024 am Strand', ['person:anna', 'time 2024-03-01 2024-04-01', 'search Strand']],
    ['fr', 'Biscuit en Islande l’été dernier', ['person:biscuit', 'country Iceland', 'time 2026-06-01 2026-09-01']],
    ['fr', 'l’année dernière à Paris', ['time 2025-01-01 2026-01-01', 'city Paris']],
    ['it', 'Ben in Islanda, giugno 2023', ['person:ben', 'country Iceland', 'time 2023-06-01 2023-07-01']],
    ['nl', 'Ben vorig jaar in IJsland', ['person:ben', 'time 2025-01-01 2026-01-01', 'country Iceland']],
    ['pl', 'Ben w czerwcu 2023', ['person:ben', 'time 2023-06-01 2023-07-01']],
    ['es', '4 de junio de 2023 con Anna', ['time 2023-06-04 2023-06-05', 'person:anna']],
    ['es', 'el verano pasado', ['time 2026-06-01 2026-09-01']],
    ['ru', 'Ben в мае 2023', ['person:ben', 'time 2023-05-01 2023-06-01']],
    ['ru', 'прошлой зимой', ['time 2025-12-01 2026-03-01']],
    ['zh_Hans', '小明2023年6月在冰岛的照片', ['person:li', 'time 2023-06-01 2023-07-01', 'country Iceland']],
    ['zh_Hans', '去年夏天的海滩', ['time 2025-06-01 2025-09-01', 'search 海滩']],
    ['zh_Hant', '去年十二月', ['time 2025-12-01 2026-01-01']],
    // A language without a list of its own: names, months and English still work.
    [
      'pt',
      'Biscuit na Islândia, junho 2023',
      ['person:biscuit', 'search na', 'country Iceland', 'time 2023-06-01 2023-07-01'],
    ],
    ['not a language', 'Ben last year', ['person:ben', 'time 2025-01-01 2026-01-01']],
  ])('reads %s: %j', (language, text, expected) => {
    expect(parts(text, language)).toEqual(expected);
  });

  it.each([
    ['biscuit in iceland last summer', 'en', 'Biscuit, Iceland, Summer 2026'],
    ['anna and ben, june 2023', 'en', 'Anna Berg and Ben, June 2023'],
    ['sunsets', 'en', 'Sunsets'],
    ['last winter', 'en', 'Winter 2025/26'],
    ['Ben in the last 5 years', 'en', 'Ben, Dec 2021\u{2009}–\u{2009}Dec 2026'],
    ['Ben since 2015', 'en', 'Ben, 2015 – 2026'],
    ['Anna und Ben im März 2024', 'de', 'Anna Berg und Ben, März 2024'],
    ['make a collage', 'en', ''],
  ])('names it: %j', (text, language, expected) => {
    expect(read(text, known, now, language).title).toBe(expected);
  });
});

// The example shown in the empty box is the first thing people copy: it has to work in the language it is shown in.
describe('the example in each language', () => {
  it.each(['en', 'de', 'fr', 'it', 'nl', 'pl', 'es', 'ru', 'zh_Hans', 'zh_Hant'])('%s is understood', (language) => {
    const strings = JSON.parse(readFileSync(`../i18n/gallery/${language}.json`, 'utf8'));
    const people = [{ id: 'person:ben', name: language === 'ru' ? 'Бен' : 'Ben' }];
    const { parts } = read(strings.create_describe_example, { ...known, people }, now, language);

    expect(parts.map(({ kind }) => kind).toSorted()).toEqual(['person', 'search', 'time']);
  });
});
