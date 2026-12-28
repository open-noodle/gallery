// Writes the lists of emoji of the two native apps and gallery-android/fixtures/stickers/stickers.json, which the web and both
// apps replay. `node src/lib/gallery/edit/export-stickers.ts` from web/, then review the diff.
import { kotlinList, run, swiftList } from '#lib/gallery/edit/stickers-fixture.ts';
import { mkdirSync, writeFileSync } from 'node:fs';

const root = new URL('../../../../../', import.meta.url);
const step = (fn: string, input: object) => ({ fn, input, expected: run(fn, input) });

const stickers = ['🐶', '❤️', '❤', '👍🏽', '👩‍❤️‍💋‍👨', '👩🏽‍🚀', '🏴󠁧󠁢󠁳󠁣󠁴󠁿', '🇵🇱', '1️⃣', '#⃣', '🕵🏿‍♂️', '🐻‍❄️', '©️', '🫪'];
const texts = ['', ' ', 'Hi', 'Hi 🐶', '🐶🐶', '🐶 ', '1', '#', '🇵', '🇵🇱🇵🇱', '🏽', '‍', '🐶‍', '\u{FE0F}', '🐶\n'];
const toned = ['👍', '🕵️‍♂️', '👩‍🚀', '🧑‍🤝‍🧑', '✌️', '👨‍👩‍👧'];

const cases = [
  { id: 'one emoji is a sticker', steps: stickers.map((text) => step('isSticker', { text })) },
  { id: 'any other text is none', steps: texts.map((text) => step('isSticker', { text })) },
  {
    id: 'a skin tone goes to everyone who can have one',
    steps: toned.flatMap((emoji) => [0, 1, 5].map((tone) => step('withTone', { emoji, hasTone: true, tone }))),
  },
  { id: 'an emoji without tones stays as it is', steps: [step('withTone', { emoji: '👪', hasTone: false, tone: 3 })] },
];

const lines = cases.map(
  ({ id, steps }) =>
    `    {\n      "id": ${JSON.stringify(id)},\n      "tags": ["fork"],\n      "steps": [\n${steps
      .map((each) => `        ${JSON.stringify(each)}`)
      .join(',\n')}\n      ]\n    }`,
);
const notes =
  'Written by web/src/lib/gallery/edit/export-stickers.ts. A tone is 0 for the yellow an emoji has, or 1 to 5 from light to dark.';
mkdirSync(new URL('gallery-android/fixtures/stickers/', root), { recursive: true });
writeFileSync(
  new URL('gallery-android/fixtures/stickers/stickers.json', root),
  `{\n  "format": 1,\n  "suite": "stickers",\n  "source": "web/src/lib/gallery/edit/emoji.ts",\n  "notes": ${JSON.stringify(notes)},\n  "datasets": {},\n  "cases": [\n${lines.join(',\n')}\n  ]\n}\n`,
);
writeFileSync(new URL('gallery-ios/Sources/CoreModel/Editor/EmojiList.swift', root), swiftList());
writeFileSync(
  new URL('gallery-android/core/rest/src/main/kotlin/de/opennoodle/gallery/core/rest/editor/EmojiList.kt', root),
  kotlinList(),
);
