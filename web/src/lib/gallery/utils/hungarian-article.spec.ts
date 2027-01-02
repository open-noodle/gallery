import { articleBefore, withArticle } from '#lib/gallery/utils/hungarian-article.ts';
import { commands } from 'vitest/browser';

type Fixture = { cases: { id: string; steps: { input: { next: string }; expected: string | null }[] }[] };

// The cases both apps replay too. Relative to web/.
const fixture = JSON.parse(
  await commands.readFile('../gallery-android/fixtures/hungarian_article/hungarian_article.json', 'utf8'),
) as Fixture;

describe('the Hungarian article', () => {
  it.each(fixture.cases)('$id', ({ steps }) => {
    for (const { input, expected } of steps) {
      expect(articleBefore(input.next) ?? null, input.next).toBe(expected);
    }
  });

  it('takes the place of a(z)', () => {
    expect(withArticle('Mind a(z) 5 megtekintése', 'hu')).toBe('Mind az 5 megtekintése');
    expect(withArticle('Mind a(z) 12 megtekintése', 'hu')).toBe('Mind a 12 megtekintése');
    expect(withArticle('A(z) „Erdély” album', 'hu')).toBe('Az „Erdély” album');
    expect(withArticle('Marad a(z) 🏖', 'hu')).toBe('Marad a(z) 🏖');
  });

  it('leaves alone what a name says, and other languages', () => {
    expect(withArticle('Mind a(z) 5 arc átkerül ide: a(z) Béla', 'hu')).toBe('Mind az 5 arc átkerül ide: a(z) Béla');
    expect(withArticle('Move to a(z) 5', 'en')).toBe('Move to a(z) 5');
    expect(withArticle('Nincs benne', 'hu')).toBe('Nincs benne');
  });
});
