const SIGNS = '-\u{2212}+';

/** Whether a number is said with a vowel first: öt, ötven, ötszáz; egy, ezer, egymillió. */
const takesAz = (digits: string) => digits.startsWith('5') || (digits.startsWith('1') && digits.length % 3 === 1);

/**
The Hungarian article of what a text begins with, "a" or "az", or undefined when that cannot be told. Quotes, signs and pictures are passed over.
`gallery-android/fixtures/hungarian_article` holds what the web and both apps agree on.
*/
export function articleBefore(text: string): 'a' | 'az' | undefined {
  const start = text.search(/\d|\p{L}/u);
  if (start === -1) {
    return;
  }
  // The whole part of a number, with the spaces between its groups of three.
  const number = /^\d+(?:[ \u{A0}\u{202F}]\d{3}(?!\d))*/u.exec(text.slice(start))?.[0];
  if (number) {
    const isSigned = start > 0 && SIGNS.includes(text[start - 1]);
    return !isSigned && takesAz(number.replaceAll(/\D/g, '')) ? 'az' : 'a';
  }
  const letter = String.fromCodePoint(text.codePointAt(start)!);
  if (!/\p{Script=Latin}/u.test(letter)) {
    return;
  }
  return /^[aeiouæœø]/i.test(letter.normalize('NFD')) ? 'az' : 'a';
}

/**
Puts "a" or "az" for the `a(z)` of a translation that is filled in, which cannot know the number or name after it. Only the first: what follows may be
somebody's own words.
*/
export function withArticle(text: string, language: string | null | undefined): string {
  if (language !== 'hu') {
    return text;
  }
  return text.replace(/(a)\(z\) (.*)/is, (all, a: string, rest: string) => {
    const article = articleBefore(rest);
    return article ? `${a}${article.slice(1)} ${rest}` : all;
  });
}
