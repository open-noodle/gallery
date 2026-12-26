// The stickers of the native apps: their lists of emoji, which are made of the web's, and the rules they share with it, by the
// names and in the shapes of gallery-android/fixtures/stickers/stickers.json.
import { EMOJI_ENTRIES, withTone, type EmojiGroup } from '#lib/gallery/edit/emoji.ts';
import { isSticker } from '#lib/gallery/edit/markup.ts';
import { MarkupKind } from '@immich/sdk';

type Input = { text: string; emoji: string; hasTone: boolean; tone: number };

export const run = (fn: string, input: unknown): unknown => {
  const { text, emoji, hasTone, tone } = input as Input;
  switch (fn) {
    case 'isSticker': {
      return isSticker({ kind: MarkupKind.Text, text, color: '#000000', width: 10, opacity: 100, points: [0.5, 0.5] });
    }
    case 'withTone': {
      return withTone({ emoji, hasTone, name: '' }, tone);
    }
    default: {
      throw new Error(`Unknown function: ${fn}`);
    }
  }
};

/** The first and last code point of each run that has a property. */
const rangesOf = (has: (character: string) => boolean) => {
  // Digits, # and * can be the start of a key, but are no picture.
  const codes = Array.from({ length: 0x2_00_00 - 0xa0 }, (_, i) => i + 0xa0).filter((code) =>
    has(String.fromCodePoint(code)),
  );
  const starts = codes.filter((code, i) => codes[i - 1] !== code - 1);
  const ends = codes.filter((code, i) => codes[i + 1] !== code + 1);
  return starts.map((start, i) => [start, ends[i]] as const);
};

const hex = (code: number) => `0x${code.toString(16).toUpperCase()}`;
const rows = (all: string[]) =>
  Array.from({ length: Math.ceil(all.length / 6) }, (_, i) => `    ${all.slice(i * 6, (i + 1) * 6).join(', ')},`);
/** What starts an emoji of the list that can have a tone: the list can be newer than the Unicode of what runs this. */
const toned = new Set(
  Object.values(EMOJI_ENTRIES)
    .flatMap((entries) => entries.split('|'))
    .filter((entry) => /^\S+\+/.test(entry))
    .map((entry) => String.fromCodePoint(entry.codePointAt(0)!)),
);

const NOTE = [
  'Every emoji in Unicode 18, in the order of a keyboard, with its English name. `+` can have a skin tone, `*` is new enough that',
  'a device may lack it. Written by `web/src/lib/gallery/edit/export-stickers.ts` from the list of the web, which is made from',
  'https://unicode.org/Public/emoji/latest/emoji-test.txt, © Unicode, Inc., under the Unicode License',
  '(https://www.unicode.org/license.txt).',
];
const RANGES = [
  {
    name: 'pictures',
    note: 'Extended_Pictographic: what an emoji can start with.',
    has: (character: string) => /\p{ExtPict}/u.test(character),
  },
  {
    name: 'bases',
    note: 'Emoji_Modifier_Base: what a skin tone can follow.',
    has: (character: string) => toned.has(character) || /\p{Emoji_Modifier_Base}/u.test(character),
  },
];
const groups = () => Object.entries(EMOJI_ENTRIES) as [EmojiGroup, string][];

export const swiftList = () => {
  const lists = groups().map(([group, entries]) => `    .${group}: "${entries}",`);
  const ranges = RANGES.map(({ name, note, has }) => {
    const all = rangesOf(has).map(([from, to]) => `${hex(from)}...${hex(to)}`);
    return `  /// ${note}\n  static let ${name}: [ClosedRange<UInt32>] = [\n${rows(all).join('\n')}\n  ]`;
  });
  return `${NOTE.map((line) => `/// ${line}`).join('\n')}\nenum EmojiList {\n  static let entries: [EmojiGroup: String] = [\n${lists.join('\n')}\n  ]\n\n${ranges.join('\n\n')}\n}\n`;
};

export const kotlinList = () => {
  const lists = groups().map(
    ([group, entries]) => `    EmojiGroup.${group[0].toUpperCase()}${group.slice(1)} to "${entries}",`,
  );
  const ranges = RANGES.map(({ name, note, has }) => {
    const all = rangesOf(has).map(([from, to]) => `${hex(from)}..${hex(to)}`);
    return `  /** ${note} */\n  val ${name}: List<IntRange> = listOf(\n${rows(all).join('\n')}\n  )`;
  });
  return `package de.opennoodle.gallery.core.rest.editor\n\n/**\n${NOTE.map((line) => ` * ${line}`).join('\n')}\n */\ninternal object EmojiList {\n  val entries: Map<EmojiGroup, String> = mapOf(\n${lists.join('\n')}\n  )\n\n${ranges.join('\n\n')}\n}\n`;
};
