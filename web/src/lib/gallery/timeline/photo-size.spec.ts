import { PhotoSize, photoSize } from './photo-size.svelte';

describe('photoSize', () => {
  beforeEach(() => {
    photoSize.fit(1600, false);
    photoSize.reset();
  });

  it('starts at the row heights Immich uses', () => {
    expect(photoSize.rowHeight).toBe(235);
    photoSize.fit(390, true);
    expect(photoSize.rowHeight).toBe(100);
  });

  it('goes from the smallest to the largest and no further', () => {
    photoSize.set(-3);
    expect(photoSize.rowHeight).toBe(100);
    photoSize.set(99);
    expect(photoSize.rowHeight).toBe(420);
  });

  it('leaves out sizes that look the same in a narrow grid, and has the chosen one back in a wide one', () => {
    photoSize.set(4);
    photoSize.fit(676, false);
    expect(photoSize.largest).toBe(3);
    expect(photoSize.rowHeight).toBe(320);

    photoSize.fit(1600, false);
    expect(photoSize.rowHeight).toBe(420);
  });

  it('always has the default size', () => {
    photoSize.fit(200, false);
    expect(photoSize.rowHeight).toBe(235);
  });

  it('remembers the choice as a height, which still means the same when sizes are added', () => {
    photoSize.set(3);
    expect(localStorage.getItem('gallery-photo-size')).toBe('320');
  });

  it.each([
    { stored: '320', rowHeight: 320 },
    { stored: '300', rowHeight: 320 },
    { stored: '3', rowHeight: 235 },
    { stored: '"large"', rowHeight: 235 },
  ])('reads $stored as $rowHeight', ({ stored, rowHeight }) => {
    localStorage.setItem('gallery-photo-size', stored);
    const next = new PhotoSize();
    next.fit(1600, false);
    expect(next.rowHeight).toBe(rowHeight);
  });

  it('knows where a pinch was, and forgets it with the next change', () => {
    photoSize.set(3, { x: 10, y: 20 });
    expect(photoSize.at).toEqual({ x: 10, y: 20 });
    photoSize.set(2);
    expect(photoSize.at).toBeUndefined();
  });
});
