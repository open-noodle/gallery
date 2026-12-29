import { keptPhotoShift } from './kept-photo';

/** Square photos of `size`, `columns` in a row. */
const grid = (columns: number, size: number) => ({
  getTop: (index: number) => Math.floor(index / columns) * size,
  getLeft: (index: number) => (index % columns) * size,
  getWidth: () => size,
  getHeight: () => size,
});

describe('keptPhotoShift', () => {
  it('follows the photo at the point', () => {
    // Photo 9 is the second in row 3 of 4 columns, and in row 5 of 2 columns.
    expect(keptPhotoShift(grid(4, 100), grid(2, 200), 20, { x: 150, y: 210 })).toBe(900 - 250);
  });

  it('takes the nearest photo when the point is beside them', () => {
    expect(keptPhotoShift(grid(4, 100), grid(2, 200), 10, { x: 230, y: 260 })).toBe(900 - 250);
  });

  it('stays where it is without photos', () => {
    expect(keptPhotoShift(grid(4, 100), grid(2, 200), 0, { x: 0, y: 0 })).toBe(0);
  });
});
