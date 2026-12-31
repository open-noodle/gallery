import { findAnchor, type Sighting } from './zoom-anchor';

const rect = (left: number, top: number, width = 100, height = 100) => ({ left, top, width, height });
const sighting = (values: Partial<Sighting>): Sighting => ({
  view: { width: 600, height: 800 },
  contentTop: 0,
  photos: new Map(),
  periods: [],
  ...values,
});

describe('findAnchor', () => {
  const months = sighting({
    photos: new Map([
      ['a', rect(0, 100)],
      ['b', rect(100, 100)],
    ]),
    periods: [
      { year: 2026, month: 7, rect: rect(0, 100, 600, 200) },
      { year: 2026, month: 6, rect: rect(0, 320, 600, 200) },
    ],
  });
  const all = sighting({
    photos: new Map([
      ['a', rect(200, 300, 200, 200)],
      ['b', rect(400, 0, 200, 200)],
    ]),
    date: { year: 2026, month: 6 },
  });

  it('zooms from the clicked photo', () => {
    expect(findAnchor(months, all, { x: 150, y: 150 })).toEqual({
      near: rect(100, 100),
      deep: rect(400, 0, 200, 200),
      photo: true,
    });
  });

  it('zooms from the clicked card when no shared photo was clicked', () => {
    expect(findAnchor(months, all, { x: 300, y: 400 })).toMatchObject({ near: months.periods[1].rect, photo: false });
  });

  it('uses the shared photo nearest to the middle without a click', () => {
    expect(findAnchor(months, all)).toMatchObject({ near: rect(0, 100), photo: true });
  });

  it('uses the card of the period the nearer view shows when they share no photo', () => {
    expect(findAnchor(months, { ...all, photos: new Map() })).toMatchObject({
      near: months.periods[1].rect,
      photo: false,
    });
  });

  it('still finds a place to zoom from when nothing is on screen', () => {
    const { near, deep } = findAnchor(sighting({ contentTop: 200 }), sighting({ contentTop: 200 }));

    expect(near.width * near.height).toBeGreaterThan(0);
    expect(deep.top).toBe(200);
  });
});
