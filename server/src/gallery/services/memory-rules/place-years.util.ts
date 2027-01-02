import { MemoryLocationCluster, MemoryPlaceYear } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { inferHome, isAwayFromHome, placeKeyOf } from 'src/gallery/services/memory-rules/trip.util.js';

/** More days a year than this and a place is everyday life (work, the next town), not somewhere to remember. */
export const EVERYDAY_DAYS_PER_YEAR = 20;

export interface MemoryPlace {
  key: string;
  country: string;
  city: string;
  years: MemoryPlaceYear[];
  cluster: MemoryLocationCluster;
}

/** The places that are neither home nor everyday, by `placeKeyOf`. Empty when it is unclear where home is. */
export const placesWorthRemembering = (rows: MemoryPlaceYear[]): MemoryPlace[] => {
  const places = new Map<string, MemoryPlace>();
  for (const row of rows) {
    const key = placeKeyOf(row.country, row.city);
    const place = places.get(key);
    if (!place) {
      const { country, city, assetCount, dayCount, firstDate, lastDate } = row;
      const cluster = { country, city, assetCount, dayCount, firstDate, lastDate };
      places.set(key, { key, country, city, years: [row], cluster });
      continue;
    }

    place.years.push(row);
    place.cluster.assetCount += row.assetCount;
    place.cluster.dayCount += row.dayCount;
    if (row.firstDate < place.cluster.firstDate) {
      place.cluster.firstDate = row.firstDate;
    }
    if (row.lastDate > place.cluster.lastDate) {
      place.cluster.lastDate = row.lastDate;
    }
  }

  const all = places
    .values()
    .toArray()
    .toSorted((left, right) => right.cluster.assetCount - left.cluster.assetCount || (left.key < right.key ? -1 : 1));
  const home = inferHome(all.map(({ cluster }) => cluster));
  if (!home) {
    return [];
  }

  return all.filter(
    ({ cluster, years }) => isAwayFromHome(cluster, home) && cluster.dayCount / years.length <= EVERYDAY_DAYS_PER_YEAR,
  );
};
