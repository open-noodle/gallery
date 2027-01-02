import { MemoryPlaceYear } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { EVERYDAY_DAYS_PER_YEAR, placesWorthRemembering } from 'src/gallery/services/memory-rules/place-years.util.js';

const row = (city: string, country: string, year: number, assetCount: number, dayCount = 3): MemoryPlaceYear => ({
  city,
  country,
  year,
  assetCount,
  dayCount,
  firstDate: new Date(Date.UTC(year, 5, 1)),
  lastDate: new Date(Date.UTC(year, 5, 10)),
});

/** Home, and a town next to it with this many days of photos in each of two years. */
const bonnFor = (days: number) => [
  row('Cologne', 'Germany', 2024, 900, 200),
  row('Bonn', 'Germany', 2023, 100, days),
  row('Bonn', 'Germany', 2024, 100, days),
];

describe(placesWorthRemembering.name, () => {
  it('leaves out home and sums the years of the others', () => {
    const places = placesWorthRemembering([
      row('Cologne', 'Germany', 2024, 900, 200),
      row('Lisbon', 'Portugal', 2023, 30),
      row('Lisbon', 'Portugal', 2019, 20),
    ]);

    expect(places).toHaveLength(1);
    expect(places[0]).toMatchObject({
      key: 'portugal:lisbon',
      cluster: {
        assetCount: 50,
        dayCount: 6,
        firstDate: new Date(Date.UTC(2019, 5, 1)),
        lastDate: new Date(Date.UTC(2023, 5, 10)),
      },
    });
  });

  it('leaves out a place of everyday life, by its days a year', () => {
    expect(placesWorthRemembering(bonnFor(EVERYDAY_DAYS_PER_YEAR))).toHaveLength(1);
    expect(placesWorthRemembering(bonnFor(EVERYDAY_DAYS_PER_YEAR + 1))).toEqual([]);
  });

  it('gives nothing when it is unclear where home is, or there is no place at all', () => {
    expect(placesWorthRemembering([row('Cologne', 'Germany', 2024, 100), row('Lisbon', 'Portugal', 2024, 95)])).toEqual(
      [],
    );
    expect(placesWorthRemembering([])).toEqual([]);
  });
});
