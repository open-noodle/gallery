import type { OnThisDayAsset } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { DAY_HIGHLIGHTS_CAP, pickDayHighlights } from 'src/gallery/services/memory-rules/day-highlights.util.js';

/** `time` is `HH:mm` or `HH:mm:ss`. Nothing is known about the photo unless `facts` says so. */
const photo = (id: string, time: string, facts: Partial<OnThisDayAsset> = {}): OnThisDayAsset => ({
  id,
  localDateTime: new Date(`2020-06-15T${time.padEnd(8, ':00')}Z`),
  isFavorite: false,
  hasNamedPerson: false,
  hasHiddenPerson: false,
  isScreenshot: false,
  sharpness: null,
  ...facts,
});

const clock = (minutes: number) =>
  `${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`;

/** `count` photos, five minutes apart from 08:00, named p0, p1, ... */
const spread = (count: number, facts: (index: number) => Partial<OnThisDayAsset> = () => ({})) =>
  Array.from({ length: count }, (_, index) => photo(`p${index}`, clock(480 + index * 5), facts(index)));

describe('pickDayHighlights', () => {
  it('keeps every photo of a small day, in time order', () => {
    expect(pickDayHighlights([photo('c', '18:00'), photo('a', '09:00'), photo('b', '12:00')])).toEqual(['a', 'b', 'c']);
  });

  it('has nothing to pick from an empty day', () => {
    expect(pickDayHighlights([])).toEqual([]);
  });

  it('spreads a big day that was never analysed over the whole day', () => {
    const picked = pickDayHighlights(spread(80)).map((id) => Number(id.slice(1)));
    expect(picked).toHaveLength(DAY_HIGHLIGHTS_CAP);
    for (const [index, value] of picked.entries()) {
      expect(Math.floor(value / 4)).toBe(index);
    }
  });

  it('takes favorites first, however blurry', () => {
    const favorites = new Set([4, 5, 6, 7]);
    const picked = pickDayHighlights(
      spread(40, (index) => ({ isFavorite: favorites.has(index), sharpness: favorites.has(index) ? 1 : 900 })),
    );
    expect(picked).toHaveLength(DAY_HIGHLIGHTS_CAP);
    expect(picked).toEqual(expect.arrayContaining(['p4', 'p5', 'p6', 'p7']));
  });

  it('spreads the favorites when there are more than fit', () => {
    const picked = pickDayHighlights(spread(80, (index) => ({ isFavorite: index % 2 === 0 })));
    expect(picked).toHaveLength(DAY_HIGHLIGHTS_CAP);
    expect(picked.every((id) => Number(id.slice(1)) % 2 === 0)).toBe(true);
    expect(picked).toContain('p0');
    expect(Number(picked.at(-1)!.slice(1))).toBeGreaterThanOrEqual(76);
  });

  it('prefers a named person, then the sharper photo, in each part of the day', () => {
    const facts: Partial<OnThisDayAsset>[] = [
      { sharpness: 900 },
      { sharpness: 100, hasNamedPerson: true },
      { sharpness: 200, hasNamedPerson: true },
    ];
    const picked = pickDayHighlights(spread(60, (index) => facts[index % 3]!));
    expect(picked).toEqual(Array.from({ length: DAY_HIGHLIGHTS_CAP }, (_, index) => `p${index * 3 + 2}`));
  });

  it('keeps the best of several shots of one moment, not the first', () => {
    const picked = pickDayHighlights([
      photo('blurry', '10:00:00', { sharpness: 50 }),
      photo('best', '10:00:20', { sharpness: 700 }),
      photo('good', '10:01:30', { sharpness: 400 }),
      photo('later', '12:00', { sharpness: 300 }),
      photo('evening', '19:00', { sharpness: 300 }),
    ]);
    expect(picked).toEqual(['best', 'later', 'evening']);
  });

  it('shows a pose that runs over the two minutes once', () => {
    const picked = pickDayHighlights([
      photo('start', '10:00:00', { sharpness: 100 }),
      photo('sharp', '10:01:55', { sharpness: 500 }),
      photo('sharper', '10:02:05', { sharpness: 600 }),
      photo('noon', '12:00', { sharpness: 100 }),
      photo('evening', '19:00', { sharpness: 100 }),
    ]);
    expect(picked).toEqual(['sharper', 'noon', 'evening']);
  });

  it('does not take an hour of steady shooting for one moment', () => {
    const steady = Array.from({ length: 60 }, (_, index) => photo(`s${index}`, clock(600 + index)));
    expect(pickDayHighlights(steady)).toHaveLength(DAY_HIGHLIGHTS_CAP);
  });

  it('leaves out screenshots, except a favorite', () => {
    const picked = pickDayHighlights([
      ...spread(4),
      photo('screenshot', '20:00', { isScreenshot: true, sharpness: 5000, hasNamedPerson: true }),
      photo('kept', '21:00', { isScreenshot: true, isFavorite: true }),
    ]);
    expect(picked).toEqual(['p0', 'p1', 'p2', 'p3', 'kept']);
  });

  // The overlap pass deletes an on-this-day card with fewer than 3 photos.
  it.each([
    ['taken within a minute', ['10:00:00', '10:00:10', '10:00:20', '10:00:30'], {}],
    ['of only screenshots', ['10:00', '12:00', '14:00', '16:00'], { isScreenshot: true }],
  ])('keeps the card of a day %s', (_, times, facts) => {
    expect(pickDayHighlights(times.map((time, index) => photo(`p${index}`, time, facts)))).toHaveLength(3);
  });

  it('gives a small day similar photos back before screenshots', () => {
    const picked = pickDayHighlights([
      photo('a', '10:00:00'),
      photo('b', '10:00:10'),
      photo('c', '10:00:20'),
      photo('screenshot', '12:00', { isScreenshot: true }),
    ]);
    expect(picked).toEqual(['a', 'b', 'c']);
  });

  it('takes a photo of a hidden person, which the card would not show, only when there is room', () => {
    const hidden = { hasHiddenPerson: true, hasNamedPerson: true, isFavorite: true, sharpness: 5000 };
    expect(pickDayHighlights(spread(40, (index) => (index % 2 ? hidden : {})))).toEqual(
      Array.from({ length: DAY_HIGHLIGHTS_CAP }, (_, index) => `p${index * 2}`),
    );
    expect(pickDayHighlights([...spread(3), photo('hidden', '20:00', hidden)])).toEqual(['p0', 'p1', 'p2', 'hidden']);
  });

  it('neither prefers nor drops videos, which have no sharpness', () => {
    // Every second one is a video; the photos around them are sharper or blurrier than the middle one.
    const picked = pickDayHighlights(
      spread(40, (index) => ({ sharpness: index % 2 ? null : index % 4 === 0 && index < 20 ? 100 : 900 })),
    );
    const videos = picked.filter((id) => Number(id.slice(1)) % 2 === 1);
    expect(videos.length).toBeGreaterThan(0);
    expect(videos.length).toBeLessThan(DAY_HIGHLIGHTS_CAP);
  });
});
