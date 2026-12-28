import { Expression, Kysely, SelectQueryBuilder, SqlBool, expressionBuilder, sql } from 'kysely';
import type { AssetAspectClass } from 'src/enum.js';
import { isAiStarredCondition } from 'src/gallery/utils/ai-star.js';
import { ASPECT_CLASS_QUALIFIED_SQL } from 'src/gallery/utils/aspect-class-sql.js';
import { withLibraryView } from 'src/gallery/utils/library-view.js';
import { hasUnidentifiedPeople, type UnidentifiedPeopleViewer } from 'src/gallery/utils/unidentified-people.js';
import type { AssetSearchBuilderOptions } from 'src/repositories/search.repository.js';
import { DB } from 'src/schema/index.js';
import { searchAssetBuilderLegacy } from 'src/utils/database.js';
import { without } from 'src/utils/filter-suggestions.js';
import type { ViewerScope } from 'src/utils/viewer-scope.js';

/**
The filter panel's shared vocabulary, defined once for every fork surface that answers it: the
timeline buckets, filter suggestions, smart-search facets, the filtered map, the space people
lists, and the taken range of search results (searchAssetBuilderWithLocalTaken below). Viewer
scope (owner / space / visibility) is NOT part of it; each caller keeps its own.

- taken: `asset.localDateTime`, the wall-clock time the timeline groups its buckets by, so a month
  a client sends is the same month the grid shows. `takenAfter` is inclusive, `takenBefore`
  exclusive. Clients send wall-clock ranges as UTC: the start of the first day and the start of
  the day after the last one (web filter-panel.ts, mobile search_api.repository.dart).
- place/camera: `null` means "has no value" (IS NULL), `undefined` and `''` mean "no filter".
- rating: a minimum (`>=`); `null` means unrated.
- aspectClasses: any of the classes; an empty list means "no filter". An asset without dimensions has no class.
- isAiStarred: true for the assets a model picked, false for the rest.
- hasUnidentifiedPeople: a face the viewer has no name for; only `true` filters. The one filter whose answer depends on
  who asks, so the caller's `authUserId`, spaces and albums come with it (`UnidentifiedPeopleViewer`).

`searchAssetBuilderLegacy` itself is upstream and untouched (fileCreatedAt, inclusive bound, exact
rating unless `ratingIsMinimum`); see specs/2026-07-23-search-v3-coexistence-design.md.
*/
export interface AssetFilter {
  takenAfter?: Date | string;
  takenBefore?: Date | string;
  country?: string | null;
  state?: string | null;
  city?: string | null;
  make?: string | null;
  model?: string | null;
  lensModel?: string | null;
  rating?: number | null;
  aspectClasses?: AssetAspectClass[];
  isAiStarred?: boolean;
  hasUnidentifiedPeople?: boolean;
}

export const assetFilterKeys = [
  'takenAfter',
  'takenBefore',
  'country',
  'state',
  'city',
  'make',
  'model',
  'lensModel',
  'rating',
  'aspectClasses',
  'isAiStarred',
  'hasUnidentifiedPeople',
] as const satisfies (keyof AssetFilter)[];

/**
Whether a query without a date window or an early stop reads most of its scope. Not when the chosen people or the caller's
favorites leave a few assets: testing those costs milliseconds, collecting a large space's assets over 100 ms.
*/
export const readsWholeScope = (options: {
  personIds?: string[];
  identityIds?: string[];
  spacePersonIds?: string[];
  isFavorite?: boolean | null;
}) =>
  !options.personIds?.length &&
  !options.identityIds?.length &&
  !options.spacePersonIds?.length &&
  options.isFavorite !== true;

/** Whether a place, camera, date, rating, shape or tag filter leaves part of a scope, which is quicker to test than to collect. */
export const isNarrowed = (options: AssetFilter & { tagIds?: string[] | null }) =>
  options.tagIds !== undefined || assetFilterKeys.some((key) => options[key] !== undefined);

const exifColumns = ['country', 'state', 'city', 'make', 'model', 'lensModel'] as const;

/**
The class condition, in the exact form asset_aspectClass_idx needs. The values are literals so the index is used
regardless of plan caching; they are validated against the enum before they get here.
*/
export const aspectClassCondition = (classes: readonly AssetAspectClass[]) =>
  sql<SqlBool>`${sql.raw(ASPECT_CLASS_QUALIFIED_SQL)} in (${sql.join(classes.map((value) => sql.lit(value)))})`;

/** One condition per active filter, minus the `exclude`d keys (a facet listing its own values). */
export function assetFilterConditions(
  filter: AssetFilter & UnidentifiedPeopleViewer,
  exclude: readonly (keyof AssetFilter)[] = [],
): Expression<SqlBool>[] {
  const f = without(filter, ...exclude);
  const eb = expressionBuilder<DB, 'asset'>();
  const conditions: Expression<SqlBool>[] = [];
  if (f.takenAfter) {
    conditions.push(eb('asset.localDateTime', '>=', new Date(f.takenAfter)));
  }
  if (f.takenBefore) {
    conditions.push(eb('asset.localDateTime', '<', new Date(f.takenBefore)));
  }

  const exif = exifColumns.filter((column) => f[column] !== undefined && f[column] !== '');
  if (exif.length > 0 || f.rating !== undefined) {
    conditions.push(
      eb.exists(
        eb
          .selectFrom('asset_exif')
          .whereRef('asset_exif.assetId', '=', 'asset.id')
          .where((eb) =>
            eb.and([
              ...exif.map((column) => eb(`asset_exif.${column}`, f[column] === null ? 'is' : '=', f[column]!)),
              ...(f.rating === undefined ? [] : [eb('asset_exif.rating', f.rating === null ? 'is' : '>=', f.rating)]),
            ]),
          ),
      ),
    );
  }

  if (f.aspectClasses?.length) {
    conditions.push(aspectClassCondition(f.aspectClasses));
  }

  if (f.isAiStarred !== undefined) {
    conditions.push(f.isAiStarred ? isAiStarredCondition() : eb.not(isAiStarredCondition()));
  }

  if (f.hasUnidentifiedPeople) {
    conditions.push(hasUnidentifiedPeople(filter));
  }

  return conditions;
}

/** Applies {@link assetFilterConditions} to a query that has `asset` in scope. */
export function withAssetFilter<T extends SelectQueryBuilder<DB, any, any>>(
  qb: T,
  filter: AssetFilter & UnidentifiedPeopleViewer,
  exclude?: readonly (keyof AssetFilter)[],
): T {
  let query: SelectQueryBuilder<DB, any, any> = qb;
  for (const condition of assetFilterConditions(filter, exclude)) {
    query = query.where(condition);
  }
  return query as T;
}

/**
Upstream search (`searchAssetBuilderLegacy`) with its taken range swapped for this module's, so
search results agree with the timeline, suggestions and facets, and narrowed to the timeline's
library view (#1038). Everything else stays upstream.
A stock or third-party client (`upstreamTakenRange`, set by resolveViewerScope) builds its range from
device-local instants for upstream's inclusive `fileCreatedAt` bounds, so it gets upstream's builder unchanged.
*/
export function searchAssetBuilderWithLocalTaken(
  kysely: Kysely<DB>,
  options: AssetSearchBuilderOptions &
    Pick<ViewerScope, 'upstreamTakenRange'> &
    Pick<AssetFilter, 'aspectClasses' | 'isAiStarred' | 'hasUnidentifiedPeople'>,
) {
  const libraryView = { ...options, callerId: options.authUserId };
  const { aspectClasses, isAiStarred, hasUnidentifiedPeople, authUserId, spaceId, timelineSpaceIds, albumIds } =
    options;
  const galleryFilter = {
    aspectClasses,
    isAiStarred,
    hasUnidentifiedPeople,
    authUserId,
    spaceId,
    timelineSpaceIds,
    albumIds,
  };
  if (options.upstreamTakenRange) {
    return withLibraryView(withAssetFilter(searchAssetBuilderLegacy(kysely, options), galleryFilter), libraryView);
  }
  const query = withAssetFilter(searchAssetBuilderLegacy(kysely, without(options, 'takenAfter', 'takenBefore')), {
    takenAfter: options.takenAfter,
    takenBefore: options.takenBefore,
    ...galleryFilter,
  });
  return withLibraryView(query, libraryView);
}
