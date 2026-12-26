import { EMOJI_GROUPS, emojiOf, findEmoji, withTone } from '#lib/gallery/edit/emoji.ts';
import { MarkupTools, type MarkupTarget } from '#lib/gallery/edit/markup-tools.svelte.ts';
import { TEXT_SIZE, appFont, boxOf, drawMarks, isSticker } from '#lib/gallery/edit/markup.ts';
import { MarkupKind, type MarkupMark } from '@immich/sdk';

const text = (value: string): MarkupMark => ({
  kind: MarkupKind.Text,
  color: '#ffffff',
  width: 100,
  opacity: 100,
  points: [0.5, 0.5],
  text: value,
});

describe('emoji', () => {
  it('knows every one of them as a sticker', () => {
    const all = EMOJI_GROUPS.flatMap((group) => emojiOf(group));
    expect(all.length).toBeGreaterThan(1500);
    const missed = all.flatMap((each) =>
      [0, 5].map((tone) => withTone(each, tone)).filter((emoji) => !isSticker(text(emoji))),
    );
    expect(missed).toEqual([]);
  });

  it.each(['5', '#', 'Hi', 'Hi 🎉', '🎉🎉', '', ' '])('takes "%s" for words', (value) => {
    expect(isSticker(text(value))).toBe(false);
  });

  it('finds one by all the words of its name', () => {
    expect(findEmoji('party POPPER').map(({ emoji }) => emoji)).toEqual(['🎉']);
    expect(findEmoji('🎉').map(({ name }) => name)).toEqual(['party popper']);
    expect(findEmoji('no such thing')).toEqual([]);
  });

  it('gives only hands and people a skin tone', () => {
    const [wave] = findEmoji('waving hand');
    const [point] = findEmoji('☝️');
    const [cat] = findEmoji('cat face');
    expect(withTone(wave, 0)).toBe('👋');
    expect(withTone(wave, 1)).toBe('👋🏻');
    expect(withTone(point, 5)).toBe('☝🏿');
    expect(withTone(cat, 5)).toBe('🐱');
    const hands = findEmoji('people holding hands')[0];
    expect(withTone(hands, 1)).toBe('🧑🏻\u{200D}🤝\u{200D}🧑🏻');
  });
});

describe('stickers in Markup', () => {
  let tools: MarkupTools;
  let target: MarkupTarget;
  const commitMarks = vi.fn();

  beforeEach(() => {
    commitMarks.mockClear();
    target = {
      marks: [],
      selectedMark: -1,
      commitMarks,
      view: { width: 400, height: 300, degrees: 0, mirrorHorizontal: false, mirrorVertical: false, rotation: 0 },
      region: { x: 0, y: 0, width: 400, height: 300 },
    };
    tools = new MarkupTools(target);
  });

  it('puts one in the middle and closes the list', () => {
    tools.toggleStickers();
    expect(tools.isPickingSticker).toBe(true);
    tools.addSticker('🎉');

    expect(tools.isPickingSticker).toBe(false);
    expect(target.selectedMark).toBe(0);
    expect(target.marks).toMatchObject([{ kind: 'text', text: '🎉', points: [0.5, 0.5] }]);
    expect(commitMarks).toHaveBeenCalledExactlyOnceWith('sticker');
  });

  it('draws one in the middle of its box, and fills it', () => {
    const view = { ...target.view };
    for (const emoji of ['🎉', '👋🏿', '⭐', '🇩🇪']) {
      const mark = { ...text(emoji), width: 500 };
      const context = new OffscreenCanvas(400, 300).getContext('2d')!;
      drawMarks(context, [mark], view, 'ink', appFont());
      const { data } = context.getImageData(0, 0, 400, 300);
      const [xs, ys]: [number[], number[]] = [[], []];
      for (let i = 3; i < data.length; i += 4) {
        if (!(data[i] > 60)) {
          continue;
        }

        xs.push(((i - 3) / 4) % 400);
        ys.push(Math.floor((i - 3) / 4 / 400));
      }
      const [left, right] = [Math.min(...xs), Math.max(...xs)];
      const [top, bottom] = [Math.min(...ys), Math.max(...ys)];
      const box = boxOf(mark, view, appFont());
      expect(Math.abs((left + right) / 2 - 200), `${emoji} across`).toBeLessThan(box.width * 0.08);
      expect(Math.abs((top + bottom) / 2 - 150), `${emoji} down`).toBeLessThan(box.height * 0.12);
      expect((right - left) / box.width, `${emoji} width`).toBeGreaterThan(0.75);
      expect((right - left) / box.width, `${emoji} width`).toBeLessThan(1.05);
    }
  });

  it('closes the list for another tool', () => {
    tools.toggleStickers();
    tools.choose(MarkupKind.Pen);
    expect(tools.isPickingSticker).toBe(false);
  });
});

describe('the corner of a text', () => {
  it('makes it larger and smaller around its middle, within its limits', () => {
    const marks = $state([text('🎉')]);
    const target: MarkupTarget = $state({
      marks,
      selectedMark: 0,
      commitMarks: vi.fn(),
      view: { width: 400, height: 300, degrees: 0, mirrorHorizontal: false, mirrorVertical: false, rotation: 0 },
      region: { x: 0, y: 0, width: 400, height: 300 },
    });
    const tools = new MarkupTools(target);
    tools.tool = 'select';
    const pull = (share: number) => {
      const [{ x, y }] = tools.handles;
      tools.press(x, y, 8, 1);
      tools.drag(200 + (x - 200) * share, 150 + (y - 150) * share, 8);
      tools.release();
    };

    pull(2);
    expect(target.marks[0].width).toBe(200);
    expect(target.marks[0].points).toEqual([0.5, 0.5]);
    const box = boxOf(target.marks[0], target.view, appFont());
    expect(box.x + box.width / 2).toBeCloseTo(200);
    pull(0.01);
    expect(target.marks[0].width).toBe(TEXT_SIZE.min);
    pull(500);
    expect(target.marks[0].width).toBe(TEXT_SIZE.max);
    expect(target.commitMarks).toHaveBeenLastCalledWith('changed');
  });
});
