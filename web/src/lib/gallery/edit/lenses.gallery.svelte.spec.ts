import { bend } from '#lib/gallery/edit/bend.ts';
import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
import { LensTools } from '#lib/gallery/edit/lens-tools.svelte.ts';
import { LENS_IDS, bendsOf, isBending, type LensId } from '#lib/gallery/edit/lens.ts';
import { addStickerPictures, lensArt, loadLensArt } from '#lib/gallery/edit/mark-pictures.ts';
import { MarkupTools, type MarkupTarget } from '#lib/gallery/edit/markup-tools.svelte.ts';
import {
  boxOf,
  drawMarks,
  isHighlight,
  isKnown,
  markAt,
  photoToFrame,
  toFrame,
  type View,
} from '#lib/gallery/edit/markup.ts';
import { MarkupKind, getAssetMarkupFaces, type MarkupMark } from '@immich/sdk';
import cases from '../../../../../native/crates/native_core/tests/fixtures/bend.csv?raw';

vi.mock('@immich/sdk', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@immich/sdk')>()),
  getAssetMarkupFaces: vi.fn(),
}));
// The managers import each other, and only load in the order of the app.
vi.mock('#lib/managers/edit/edit-manager.svelte.js', () => ({ editManager: {} }));
const findFaces = vi.mocked(getAssetMarkupFaces);

const view = (values: Partial<View> = {}): View => ({
  width: 600,
  height: 400,
  degrees: 0,
  mirrorHorizontal: false,
  mirrorVertical: false,
  rotation: 0,
  ...values,
});
const VIEWS = {
  plain: view(),
  straightened: view({ degrees: 8 }),
  mirrored: view({ mirrorHorizontal: true }),
  'straightened, mirrored both ways and turned': view({
    degrees: -11,
    mirrorHorizontal: true,
    mirrorVertical: true,
    rotation: 90,
  }),
};
const lens = (id: string, values: Partial<MarkupMark> = {}): MarkupMark => ({
  kind: MarkupKind.Lens,
  lens: id,
  color: '#ffffff',
  width: 1,
  opacity: 100,
  points: [0.45, 0.5, 0.55, 0.5],
  ...values,
});
const draw = (marks: MarkupMark[], view: View, layer: 'highlight' | 'ink' = 'ink') => {
  const context = new OffscreenCanvas(view.width, view.height).getContext('2d')!;
  drawMarks(context, marks, view, layer);
  return context.getImageData(0, 0, view.width, view.height);
};
/** The middle of what is drawn. */
const middleOf = ({ data, width }: ImageData) => {
  let [x, y, count] = [0, 0, 0];
  for (let i = 3; i < data.length; i += 4) {
    if (data[i] <= 100) {
      continue;
    }
    x += ((i - 3) / 4) % width;
    y += Math.floor((i - 3) / 4 / width);
    count++;
  }
  return { x: x / count, y: y / count, count };
};

beforeAll(() => loadLensArt());

describe('bend', () => {
  const rows = cases
    .split('\n')
    .filter((line) => line && !line.startsWith('#'))
    .map((line) => line.split(','));
  const pixels = (text: string) => {
    const bands = text.split(' ').map(Number);
    const data = new Uint8ClampedArray((bands.length / 3) * 4).fill(255);
    for (const [i, value] of bands.entries()) {
      data[Math.floor(i / 3) * 4 + (i % 3)] = value;
    }
    return data;
  };
  const [[, width, , photo], ...expected] = rows;

  it.each(expected)('draws "%s" as the server does', (_, degrees, places, result) => {
    const numbers = places ? places.split(' ').map(Number) : [];
    const bends = Array.from({ length: numbers.length / 6 }, (_, i) => ({
      points: numbers.slice(i * 6, i * 6 + 4),
      across: numbers[i * 6 + 4],
      down: numbers[i * 6 + 5],
    }));
    const data = pixels(photo);

    bend(data, Number(width), bends, Number(degrees));

    const wanted = pixels(result);
    expect(Math.max(...data.map((value, i) => Math.abs(value - wanted[i])))).toBeLessThanOrEqual(1);
  });
});

describe('lenses', () => {
  it.each(Object.entries(VIEWS))('puts the photo where the frame shows it: %s', (_, view) => {
    const [a, b, c, d, e, f] = photoToFrame(view);
    const [x, y] = [0.3 * view.width, 0.7 * view.height];
    const [u, v] = toFrame(view, 0.3, 0.7);
    expect(a * x + c * y + e).toBeCloseTo(u, 3);
    expect(b * x + d * y + f).toBeCloseTo(v, 3);
  });

  it.each(LENS_IDS)('changes the photo: %s', (id) => {
    const mark = lens(id, { text: '10:05' });
    const { data } = draw([mark], view());
    const isDrawn = data.some((value, i) => i % 4 === 3 && value > 0);
    expect(isDrawn || bendsOf(mark, view()).length > 0).toBe(true);
    if (isHighlight(mark)) {
      expect(draw([mark], view(), 'highlight').data.some((value) => value > 0)).toBe(true);
    }
  });

  it('draws the same every time, for the screen and for the server', () => {
    const mark = lens('smileys');
    expect(draw([mark], view()).data).toEqual(draw([mark], view()).data);
  });

  it('stays on the face when the photo is turned and mirrored', () => {
    // A moustache is one drawing, a little under the eyes.
    const mark = lens('moustache', { points: [0.25, 0.3, 0.35, 0.36] });
    const at = [0.3 - (0.06 * 400) / 600, 0.33 + (0.1 * 600) / 400];
    for (const each of Object.values(VIEWS)) {
      const { x, y, count } = middleOf(draw([mark], each));
      const [u, v] = toFrame(each, at[0], at[1]);
      expect(count).toBeGreaterThan(50);
      expect(Math.abs(x - u)).toBeLessThan(4);
      expect(Math.abs(y - v)).toBeLessThan(4);
    }
  });

  it('darkens the photo once, however many faces have the lens', () => {
    const corner = (marks: MarkupMark[]) => draw(marks, view(), 'highlight').data.slice(0, 4);
    const faces = [lens('time', { points: [0.2, 0.5, 0.3, 0.5] }), lens('time', { points: [0.7, 0.5, 0.8, 0.5] })];
    expect(corner(faces)).toEqual(corner(faces.slice(0, 1)));
  });

  it('bends less at a lower strength, and only within what the server takes', () => {
    const [full] = bendsOf(lens('big_mouth'), view());
    const [half] = bendsOf(lens('big_mouth', { opacity: 50 }), view());
    expect(full.across).toBeCloseTo(0.42);
    expect(half.across).toBeCloseTo(0.71);
    expect(half.points).toEqual(full.points);
    const bending = LENS_IDS.filter((id) => isBending(id));
    for (const id of bending) {
      const bends = bendsOf(lens(id, { points: [-1, -1, 2, 2] }), view());
      expect(bends.length).toBeLessThanOrEqual(4);
      for (const { points, across, down } of bends) {
        expect(Math.min(across, down)).toBeGreaterThanOrEqual(0.2);
        expect(Math.max(across, down)).toBeLessThanOrEqual(4);
        expect(Math.min(...points)).toBeGreaterThanOrEqual(-4);
        expect(Math.max(...points)).toBeLessThanOrEqual(5);
      }
    }
  });

  it('knows which marks it cannot draw', () => {
    expect(isKnown(lens('cat'))).toBe(true);
    expect(isKnown(lens('from_a_newer_gallery'))).toBe(false);
    expect(isKnown({ ...lens('cat'), kind: 'newer' as MarkupKind })).toBe(false);
  });

  it('is touched in Lenses only', () => {
    const marks = [lens('cat')];
    expect(markAt(marks, 300, 200, view(), 4)).toBe(-1);
    expect(markAt(marks, 300, 200, view(), 4, { isLenses: true })).toBe(0);
  });

  it('has art for everything it puts on', () => {
    for (const id of ['daisy', 'smiley', 'drawnHeart', 'catEars', 'helmet'] as const) {
      expect(lensArt(id)?.naturalWidth).toBeGreaterThan(0);
    }
  });
});

describe('the Lenses tab', () => {
  const pen: MarkupMark = { ...lens('cat'), kind: MarkupKind.Pen, lens: undefined };
  let tools: LensTools;
  const chosen = () => imageAdjustManager.marks.filter(({ kind }) => kind === MarkupKind.Lens);

  beforeEach(() => {
    imageAdjustManager.reset();
    imageAdjustManager.assetId = 'asset';
    imageAdjustManager.marks = [pen];
    tools = new LensTools();
  });

  it('puts a lens on every face, over what is drawn', async () => {
    findFaces.mockResolvedValue({
      faces: [{ eyes: [0.2, 0.4, 0.3, 0.4] }, { eyes: [0.6, 0.5, 0.7, 0.5] }],
    });
    void tools.open();
    await tools.choose('cat');
    expect(chosen().map(({ points }) => points)).toEqual([
      [0.2, 0.4, 0.3, 0.4],
      [0.6, 0.5, 0.7, 0.5],
    ]);
    expect(imageAdjustManager.marks[0]).toEqual(pen);
    expect(tools.current).toBe('cat');
  });

  it('keeps the place and the strength for the next lens, and takes it off', async () => {
    findFaces.mockResolvedValue({ faces: [{ eyes: [0.2, 0.4, 0.3, 0.4] }] });
    await tools.open();
    await tools.choose('cat');
    tools.setStrength(40);
    imageAdjustManager.marks = imageAdjustManager.marks.map((mark) =>
      mark.kind === MarkupKind.Lens ? { ...mark, points: [0.1, 0.1, 0.2, 0.1] } : mark,
    );
    await tools.choose('bunny');
    expect(chosen()).toMatchObject([{ lens: 'bunny', opacity: 40, points: [0.1, 0.1, 0.2, 0.1] }]);
    await tools.choose();
    expect(imageAdjustManager.marks).toEqual([pen]);
  });

  it('goes in the middle when no face is found, or looking fails', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    findFaces.mockRejectedValue(new Error('offline'));
    await tools.open();
    expect(tools.status).toBe('failed');
    await tools.choose('time' satisfies LensId);
    expect(chosen()).toHaveLength(1);
    expect(chosen()[0].text).toBe('');
  });
});

describe('uploaded stickers', () => {
  const id = '00000000-0000-4000-8000-000000000001';
  let target: MarkupTarget;
  let tools: MarkupTools;

  beforeEach(async () => {
    // Twice as wide as it is high.
    const canvas = new OffscreenCanvas(40, 20);
    const context = canvas.getContext('2d')!;
    context.fillStyle = '#ff0000';
    context.fillRect(0, 0, 40, 20);
    const file = await canvas.convertToBlob();
    const bytes = new Uint8Array(await file.arrayBuffer());
    await addStickerPictures([{ id, data: btoa(String.fromCodePoint(...bytes)) }]);
    target = {
      marks: [],
      selectedMark: -1,
      commitMarks: vi.fn(),
      view: view(),
      region: { x: 0, y: 0, width: 600, height: 400 },
    };
    tools = new MarkupTools(target);
  });

  it('puts one in the middle in its own shape, and draws it there', () => {
    tools.addPicture(id);
    const [mark] = target.marks;
    expect(mark).toMatchObject({ kind: 'picture', picture: id, points: [0.5, 0.5] });
    expect(target.commitMarks).toHaveBeenCalledExactlyOnceWith('sticker');
    const box = boxOf(mark, view());
    expect(box.width / box.height).toBeCloseTo(2);
    const { x, y, count } = middleOf(draw([mark], view()));
    expect(Math.abs(x - 300)).toBeLessThan(2);
    expect(Math.abs(y - 200)).toBeLessThan(2);
    expect(count / (box.width * box.height)).toBeCloseTo(1, 1);
  });
});
