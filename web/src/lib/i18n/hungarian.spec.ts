import { IntlMessageFormat } from 'intl-messageformat';
import { describe, expect, it } from 'vitest';
import { commands } from 'vitest/browser';

// Gallery's own texts in Hungarian (specs/2026-12-30-hungarian-web-design.md).

type Texts = { [key: string]: string | Texts };

// Relative to web/.
const read = async (file: string) =>
  JSON.parse(await commands.readFile(`../i18n/gallery/${file}.json`, 'utf8')) as Texts;
const flatten = (texts: Texts, prefix = ''): [string, string][] =>
  Object.entries(texts).flatMap(([key, value]) =>
    typeof value === 'string' ? [[prefix + key, value] as [string, string]] : flatten(value, `${prefix}${key}.`),
  );

const hungarian = new Map(flatten(await read('hu')));
const english = new Map(flatten(await read('merged/en')));
const say = (key: string, values: Record<string, string | number | null>) =>
  new IntlMessageFormat(hungarian.get(key)!, 'hu').format(values);

type Part = ReturnType<IntlMessageFormat['getAst']>[number];
/** The names of the values and tags of a message, wherever they stand in it. */
const namesOf = (parts: Part[]): string[] =>
  parts.flatMap((part) => [
    ...('value' in part && part.type !== 0 ? [part.value] : []),
    ...('options' in part ? Object.values(part.options).flatMap((option) => namesOf(option.value)) : []),
    ...('children' in part ? namesOf(part.children) : []),
  ]);
const names = (message: string) => [...new Set(namesOf(new IntlMessageFormat(message, 'en').getAst()))].sort();

describe('Hungarian', () => {
  it('keeps every value and tag of the English', () => {
    const different = [...hungarian].filter(([key, text]) => String(names(text)) !== String(names(english.get(key)!)));
    expect(different.map(([key]) => key)).toEqual([]);
  });

  it('leaves a noun after a number in the singular', () => {
    expect([1, 5].map((count) => say('spaces_search_result_count', { count }))).toEqual(['1 találat', '5 találat']);
  });

  it('says whose role changed, also when that member is gone', () => {
    const values = { name: 'Anna', role: 'Szerkesztő' };
    expect(say('spaces_activity_changed_member_role', { ...values, member: 'Béla' })).toBe(
      'Anna módosította Béla jogkörét: Szerkesztő',
    );
    expect(say('spaces_activity_changed_member_role', { ...values, member: 'null' })).toBe(
      'Anna módosította egy tag jogkörét: Szerkesztő',
    );
  });
});
