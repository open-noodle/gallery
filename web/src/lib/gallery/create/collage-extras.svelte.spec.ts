import { drawCollage } from '#lib/gallery/create/collage-draw.ts';
import { CollageEditor } from '#lib/gallery/create/collage-editor.svelte.ts';
import { CollageMarkup, drawOnCollage } from '#lib/gallery/create/collage-markup.svelte.ts';
import { factory } from '#test/common/factories.ts';
import { MarkupKind, type MarkupMark } from '@immich/sdk';

// Looks and drawing on a collage. The page itself is tested in test/medium/specs/gallery/create-collage.spec.ts.

const line = (y: number, kind = MarkupKind.Pen, color = '#ff0000'): MarkupMark => ({
  kind,
  color,
  width: 60,
  opacity: 100,
  points: [0, y, 1, y],
});
const pixel = (canvas: HTMLCanvasElement, x: number, y: number) =>
  [...canvas.getContext('2d')!.getImageData(x * canvas.width, y * canvas.height, 1, 1).data].slice(0, 3);

describe('CollageMarkup', () => {
  it('undoes and redoes, and forgets what a new line replaces', () => {
    const markup = new CollageMarkup(() => 1);
    const [first, second, third] = [[line(0.1)], [line(0.1), line(0.2)], [line(0.1), line(0.3)]];
    expect([markup.canUndo, markup.canRedo]).toEqual([false, false]);
    for (const marks of [first, second]) {
      markup.marks = marks;
      markup.commitMarks(MarkupKind.Pen);
    }
    markup.selectedMark = 1;
    markup.undo();
    expect(markup.marks).toBe(first);
    expect(markup.selectedMark).toBe(-1);
    markup.redo();
    expect(markup.marks).toBe(second);
    markup.undo();
    markup.marks = third;
    markup.commitMarks(MarkupKind.Pen);
    expect(markup.canRedo).toBe(false);
    markup.redo();
    expect(markup.marks).toBe(third);
    markup.undo();
    markup.undo();
    markup.undo();
    expect(markup.marks).toEqual([]);
  });

  it('takes changes of the same thing back at once', () => {
    const markup = new CollageMarkup(() => 1);
    markup.marks = [line(0.1)];
    markup.commitMarks(MarkupKind.Pen);
    for (const y of [0.2, 0.3, 0.4]) {
      markup.marks = [line(y)];
      markup.commitMarks('changed', '0:width');
    }
    markup.undo();
    expect(markup.marks).toEqual([line(0.1)]);
  });

  it('is as large as the page on screen', () => {
    let ratio = $state(2);
    const markup = new CollageMarkup(() => ratio);
    markup.width = 400;
    expect(markup.region).toEqual({ x: 0, y: 0, width: 400, height: 200 });
    ratio = 0.5;
    expect(markup.view).toMatchObject({ width: 400, height: 800, rotation: 0, degrees: 0 });
  });
});

describe('drawOnCollage', () => {
  it('draws over the page, and a highlighter leaves what is dark readable', () => {
    const canvas = document.createElement('canvas');
    canvas.width = 200;
    canvas.height = 100;
    const context = canvas.getContext('2d')!;
    context.scale(0.2, 0.2);
    context.fillStyle = '#808080';
    context.fillRect(0, 0, 1000, 500);

    drawOnCollage(canvas, [line(0.25), { ...line(0.75, MarkupKind.Highlighter, '#ffff00'), opacity: 50 }]);

    expect(pixel(canvas, 0.5, 0.25)).toEqual([255, 0, 0]);
    expect(pixel(canvas, 0.5, 0.5)).toEqual([128, 128, 128]);
    const [red, , blue] = pixel(canvas, 0.5, 0.75);
    expect(red).toBeGreaterThanOrEqual(128);
    expect(blue).toBeLessThan(80);
  });
});

describe('looks', () => {
  const photos = Array.from({ length: 4 }, () => factory.asset({ width: 400, height: 300 }));

  it('gives all photos a look, or one of its own to the selected one', () => {
    const editor = new CollageEditor(photos, 3);
    const looks = () => editor.drawn.map(({ look }) => look?.id);
    expect(looks()).toEqual([undefined, undefined, undefined]);
    editor.setLook({ id: 'mono', strength: 100 });
    expect(looks()).toEqual(['mono', 'mono', 'mono']);

    editor.select(1);
    editor.setLook();
    expect(looks()).toEqual(['mono', undefined, 'mono']);
    expect(editor.look).toBeUndefined();
    editor.selected = undefined;
    expect(editor.look?.id).toBe('mono');

    // A photo that comes later looks like the others.
    editor.choose(photos[3].id);
    expect(looks().filter((look) => look === 'mono')).toHaveLength(3);
    editor.setLook({ id: 'warm', strength: 50 });
    expect(looks()).toEqual(['warm', 'warm', 'warm', 'warm']);
  });

  it('draws only the photo that has one in other colors', async () => {
    const image = new Image();
    image.src = `data:image/svg+xml,${encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="400" height="300"><rect width="400" height="300" fill="#c02020"/></svg>')}`;
    await image.decode();
    const editor = new CollageEditor(photos, 2);
    for (const { id } of photos) {
      editor.images.set(id, image.cloneNode() as HTMLImageElement);
    }
    await Promise.all([...editor.images.values()].map((each) => each.decode()));
    editor.select(0);
    editor.setLook({ id: 'mono', strength: 100 });
    const canvas = document.createElement('canvas');
    drawCollage(canvas, editor.design, editor.drawn, { width: 500, font: 'sans-serif' });

    const colors = editor.frames.map(({ x, y, width, height }) => {
      const full = 1000 / editor.design.ratio;
      return pixel(canvas, (x + width / 2) / 1000, (y + height / 2) / full);
    });
    expect(new Set(colors[0]).size).toBe(1);
    expect(colors[1]).toEqual([192, 32, 32]);
  });
});
