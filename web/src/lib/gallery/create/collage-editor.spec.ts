import { CollageEditor } from '#lib/gallery/create/collage-editor.svelte.ts';
import { MAX_PHOTOS, MIN_PHOTOS, START_VIEW } from '#lib/gallery/create/collage.ts';
import { startCount } from '#lib/gallery/create/create-photos.ts';
import { CreateRoute } from '#lib/gallery/create/create-route.ts';
import { factory } from '#test/unit/factories.ts';

const make = (available: number, count: number) => {
  const photos = Array.from({ length: available }, (_, index) =>
    factory.asset({ id: `photo-${index}`, width: 3000, height: 4000 }),
  );
  return new CollageEditor(photos, count);
};

describe('CollageEditor', () => {
  it('starts with the first photos and leaves the others to choose from', () => {
    const editor = make(10, 4);

    expect(editor.chosen.toSorted()).toEqual(['photo-0', 'photo-1', 'photo-2', 'photo-3']);
    expect(editor.frames).toHaveLength(4);
    expect(editor.photos).toHaveLength(10);
  });

  it('adds and removes photos within the limits', () => {
    const editor = make(8, 5);
    editor.choose('photo-6');
    expect(editor.chosen).toContain('photo-6');
    expect(editor.chosen).toHaveLength(MAX_PHOTOS);

    editor.choose('photo-7');
    expect(editor.chosen).not.toContain('photo-7');

    for (const id of editor.chosen) {
      editor.choose(id);
    }
    expect(editor.chosen).toHaveLength(MIN_PHOTOS);
    expect(editor.frames).toHaveLength(MIN_PHOTOS);
  });

  it('puts a new photo in the selected frame and leaves the others where they are', () => {
    const editor = make(6, 3);
    const before = [...editor.chosen];
    editor.select(1);
    editor.choose('photo-5');

    expect(editor.chosen).toEqual([before[0], 'photo-5', before[2]]);
    expect(editor.selected).toBeUndefined();
  });

  it('swaps two photos that are both on the page', () => {
    const editor = make(3, 3);
    const [first, second, third] = editor.chosen;
    editor.select(0);
    editor.choose(third);

    expect(editor.chosen).toEqual([third, second, first]);
  });

  it('keeps the zoom with the photo, not the frame', () => {
    const editor = make(3, 3);
    const [first, , third] = editor.chosen;
    editor.zoom(0, 99);
    editor.select(0);
    editor.choose(third);

    expect(editor.viewOf(first).zoom).toBe(4);
    expect(editor.viewOf(third)).toEqual(START_VIEW);
  });

  it('works with photos whose size is not known', () => {
    const photos = ['a', 'b'].map((id) => factory.asset({ id, width: null, height: null }));

    expect(new CollageEditor(photos, 2).chosen).toEqual(['a', 'b']);
  });
});

describe('opening the collage maker', () => {
  it.each([
    { available: 24, wanted: 4, count: 4 },
    { available: 24, wanted: undefined, count: MAX_PHOTOS },
    { available: 3, wanted: NaN, count: 3 },
    { available: 24, wanted: 99, count: MAX_PHOTOS },
    { available: 24, wanted: 1, count: MIN_PHOTOS },
  ])('starts with $count of $available photos when asked for $wanted', ({ available, wanted, count }) => {
    expect(startCount(available, wanted)).toBe(count);
  });

  it('puts everything in the URL, and leaves out what there is none of', () => {
    expect(CreateRoute.create()).toBe('/create');
    expect(CreateRoute.create({ describe: 'Ben & Anna' })).toBe('/create?describe=Ben+%26+Anna');
    expect(CreateRoute.collage({ ids: ['a', 'b'], title: '' })).toBe('/create/collage?ids=a%2Cb');
  });
});
