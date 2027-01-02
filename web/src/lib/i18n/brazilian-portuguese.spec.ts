import { IntlMessageFormat } from 'intl-messageformat';
import { describe, expect, it } from 'vitest';
import { commands } from 'vitest/browser';

// Gallery's own texts in Brazilian Portuguese (specs/2026-12-30-brazilian-portuguese-design.md).

type Texts = { [key: string]: string | Texts };

const flatten = (texts: Texts, prefix = ''): [string, string][] =>
  Object.entries(texts).flatMap(([key, value]) =>
    typeof value === 'string' ? [[prefix + key, value] as [string, string]] : flatten(value, `${prefix}${key}.`),
  );
// Relative to web/.
const read = async (file: string) => {
  const text = await commands.readFile(`../i18n/gallery/${file}.json`, 'utf8');
  return new Map(flatten(JSON.parse(text) as Texts));
};

const brazilian = await read('pt_BR');
const english = await read('merged/en');
const say = (key: string, values: Record<string, string | number>) =>
  new IntlMessageFormat(brazilian.get(key)!, 'pt-BR').format(values);

type Part = ReturnType<IntlMessageFormat['getAst']>[number];
/** The names of the values and tags of a message, wherever they stand in it. */
const namesOf = (parts: Part[]): string[] =>
  parts.flatMap((part) => [
    ...('value' in part && part.type !== 0 ? [part.value as string] : []),
    ...('options' in part ? Object.values(part.options).flatMap((option) => namesOf(option.value)) : []),
    ...('children' in part ? namesOf(part.children) : []),
  ]);
const names = (message: string) => [...new Set(namesOf(new IntlMessageFormat(message, 'en').getAst()))].sort();

describe('Brazilian Portuguese', () => {
  it('keeps every value and tag of the English', () => {
    const different = [...brazilian].filter(([key, text]) => String(names(text)) !== String(names(english.get(key)!)));
    expect(different.map(([key]) => key)).toEqual([]);
  });

  it('counts one photo and several, also where the English has only a number', () => {
    const lines = [1, 5].map((count) => say('spaces_activity_added_photos', { name: 'Ana', count }));
    expect(lines).toEqual(['Ana adicionou 1 foto', 'Ana adicionou 5 fotos']);
  });

  it('never says that a photo is safe when there is none, although "one" is also for 0 here', () => {
    expect(say('backup_verify_all', { count: 0 })).toBe('0 foto está no seu servidor');
  });
});
