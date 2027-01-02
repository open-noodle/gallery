import { Injectable } from '@nestjs/common';
import {
  expressionBuilder,
  sql,
  type Expression,
  type ExpressionBuilder,
  type Kysely,
  type OrderByDirection,
  type Selectable,
  type ShallowDehydrateObject,
  type SqlBool,
} from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { columns } from 'src/database.js';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { MapAsset } from 'src/dtos/asset-response.dto.js';
import { DEFAULT_SEARCH_ORDER, SearchFilter, SearchOrder } from 'src/dtos/search.dto.js';
import { AssetOrder, AssetStatus, AssetType, AssetVisibility, SearchOrderField, VectorIndex } from 'src/enum.js';
import type { LibraryViewOptions } from 'src/gallery/utils/library-view.js';
import { notPrivateWhere, type PrivateViewer, type PrivateViewerOption } from 'src/gallery/utils/private-where.js';
import { onPersonOf, onPhotoOf, personGroupOf } from 'src/gallery/utils/recognition-owner.js';
import { buildSearchSmartQueries } from 'src/gallery/utils/smart-search.js';
import { notOtherFaceOfSameVideo } from 'src/gallery/utils/video-face-search.js';
import { probes } from 'src/repositories/database.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetExifTable } from 'src/schema/tables/asset-exif.table.js';
import { readsWholeScope, searchAssetBuilderWithLocalTaken } from 'src/utils/asset-filter.js';
import {
  anyUuid,
  asUuid,
  searchAssetBuilder,
  searchMetadataV3Examples,
  searchRandomV3Examples,
  searchSmartV3Examples,
  searchStatisticsV3Examples,
  withExifInner,
} from 'src/utils/database.js';
import { favoriteExistsFor } from 'src/utils/favorite.js';
import { paginationHelper, type CursorPaginationOptions } from 'src/utils/pagination.js';
import { MetadataCursor, SmartCursor } from 'src/utils/search-cursor.js';
import { ownedOrSharedWithViewer } from 'src/utils/shared-space-album-scope.js';

export interface SearchAssetIdOptions {
  checksum?: Buffer;
  id?: string;
}

export interface SearchUserIdOptions {
  libraryId?: string | null;
  userIds?: string[];
  /**
  Contributor filter: a plain AND on asset.ownerId. Deliberately separate from `userIds`, which
  is the owner SCOPING predicate (database.ts:677/687/770). Merging a contributor filter into
  userIds would widen the result set instead of narrowing it.
  */
  ownerId?: string;
  /**
  #763: the caller making the request — NOT `userIds` (the timeline/search *target*, which
  differs from the caller on space/album scoped paths — e.g. `getFilteredMapMarkers`'s
  `userIds: dto.spaceId ? undefined : [auth.user.id]` leaves `userIds` unset entirely when
  browsing a specific space). Required by `searchAssetBuilder` and the smart-facet pipeline
  whenever `isFavorite` is set, so they resolve the `asset_favorite` overlay for the right user.
  */
  authUserId?: string;
}

export type SearchIdOptions = SearchAssetIdOptions & SearchUserIdOptions;

export interface SearchStatusOptions {
  isEncoded?: boolean;
  isFavorite?: boolean;
  isMotion?: boolean;
  isOffline?: boolean;
  isNotInAlbum?: boolean;
  isInAlbum?: boolean;
  type?: AssetType;
  status?: AssetStatus;
  withArchived?: boolean;
  withDeleted?: boolean;
  visibility?: AssetVisibility;
}

export interface SearchOneToOneRelationOptions {
  withExif?: boolean;
  withStacked?: boolean;
}

export interface SearchRelationOptions extends SearchOneToOneRelationOptions {
  withFaces?: boolean;
  withPeople?: boolean;
  /** whose version of the people to select, required when selecting faces or people */
  viewingUserId?: string;
}

export interface SearchDateOptions {
  createdBefore?: Date;
  createdAfter?: Date;
  takenBefore?: Date;
  takenAfter?: Date;
  trashedBefore?: Date;
  trashedAfter?: Date;
  updatedBefore?: Date;
  updatedAfter?: Date;
}

export interface SearchPathOptions {
  encodedVideoPath?: string;
  originalFileName?: string;
  originalPath?: string;
  previewPath?: string;
  thumbnailPath?: string;
}

export interface SearchExifOptions {
  city?: string | null;
  country?: string | null;
  lensModel?: string | null;
  make?: string | null;
  model?: string | null;
  state?: string | null;
  description?: string | null;
  rating?: number | null;
  ratingIsMinimum?: boolean;
}

export interface SearchEmbeddingOptions {
  embedding: string;
  /**
  Owner scoping. Optional — and left unset on purpose under an `albumIds` scope, where the
  caller's AlbumRead check is the access boundary and `albumConfinedToViewer` re-gates the rows
  (the same shape `searchMetadata` has always used). Matches `SearchUserIdOptions.userIds`.
  */
  userIds?: string[];
  /**
  The searching user. Deliberately SEPARATE from `userIds`, which is an owner-scoping predicate
  and is absent under an album scope: the facets' people list still has to resolve identity
  people for the viewer, so it needs the caller even when nothing is owner-scoped.
  */
  callerId?: string;
  maxDistance?: number;
}

export interface SearchOcrOptions {
  ocr?: string;
}

export interface SearchPeopleOptions {
  personIds?: string[];
  personMatchAny?: boolean;
  identityIds?: string[];
  forceEmptyResult?: boolean;
}

export interface SearchTagOptions {
  tagIds?: string[] | null;
  tagMatchAny?: boolean;
}

export interface SearchAlbumOptions {
  albumIds?: string[];
  /**
  Opts an `albumIds` query OUT of `albumConfinedToViewer`, for a caller whose
  album ACCESS check (e.g. Permission.AlbumRead) is already the access boundary — matching the
  album grid and the pre-fork `GET /albums/{id}/map-markers` endpoint (issue #656). Defaults to
  false/absent, which preserves the existing shared-space re-gate for album-scoped
  SearchService queries (database.ts:600-607) — do not flip this default.
  */
  albumAccessIsBoundary?: boolean;
}

export interface SearchSpaceOptions extends LibraryViewOptions, PrivateViewerOption {
  /** See `TimelineScopeOptions.wholeScope`. */
  wholeScope?: boolean;
  spaceId?: string;
  /** With isFavorite: also hearts shared through a space (gallery/utils/shared-favorites.ts). */
  withSharedFavorites?: boolean;
  spacePersonIds?: string[];
  timelineSpaceIds?: string[];
  /**
  #763: the space scope the FAVOURITES probe alone runs under — every space the caller belongs
  to, not just the ones they show in their timeline. A favourite is an explicit per-asset act and
  stays reachable when its space is hidden (see SharedSpaceRepository.getAllMemberSpaceIds), so
  the "is the Favourites section worth offering" answer has to span the same set the favourites
  filter itself will. Deliberately separate from `timelineSpaceIds`, which still scopes every
  OTHER facet — widening those would leak a hidden space's cities/tags/people back into the panel.
  */
  favoriteSpaceIds?: string[];
}

export interface SearchOrderOptions {
  orderDirection?: 'asc' | 'desc';
}

export interface SearchPaginationOptions {
  page: number;
  size: number;
}

type BaseAssetSearchOptions = SearchDateOptions &
  SearchIdOptions &
  SearchExifOptions &
  SearchOrderOptions &
  SearchPathOptions &
  SearchStatusOptions &
  SearchUserIdOptions &
  SearchPeopleOptions &
  SearchTagOptions &
  SearchAlbumOptions &
  SearchOcrOptions &
  SearchSpaceOptions;

/**
Visibility modes `searchAssetBuilder` (src/utils/database.ts) understands:
- a concrete `AssetVisibility` — exactly that state
- `'not-locked'` — everything except Locked; note this STILL admits Hidden
- `'timeline-or-archive'` — Archive | Timeline, what the timeline and the album grid show
  (`withDefaultVisibility`). Used only by the album-boundary map query (shared-space.service.ts),
  which must match the grid it is reached from.
- `undefined` — no visibility clause at all (admits Hidden and Locked)
*/
export type AssetSearchVisibility = AssetVisibility | 'not-locked' | 'timeline-or-archive';

export type AssetSearchOptions = Omit<BaseAssetSearchOptions, 'visibility'> &
  SearchRelationOptions & { visibility?: AssetSearchVisibility };

export type AssetSearchBuilderOptions = Omit<AssetSearchOptions, 'orderDirection'>;

export interface AssetSearchScope {
  userIds: string[];
  lockedOwnerId: string;
  /** whose version of the people to select, required when selecting faces or people */
  viewingUserId?: string;
  // Gallery hooks: each one unset means upstream behaviour (see searchScopeV3 in src/utils/viewer-scope.ts).
  /** The search universe (default: `asset.ownerId = any(userIds)`). */
  ownershipPredicate?: (eb: ExpressionBuilder<DB, 'asset' | 'asset_exif'>) => Expression<SqlBool>;
  /** Re-gates the album-confined parts, where upstream applies no ownership (default: none). */
  albumConfinedPredicate?: (eb: ExpressionBuilder<DB, 'asset' | 'asset_exif'>) => Expression<SqlBool>;
  /** `albumIds` also matches the live contributions made through these spaces (default: `album_asset` only). */
  albumSpaceIds?: string[];
  /** Whose favourites `isFavorite` filters and returns (default: the owner's `asset.isFavorite`). */
  favoriteUserId?: string;
}

export interface AssetSearchBuilderV3Options {
  filter?: SearchFilter;
  withExif?: boolean;
  withFaces?: boolean;
  withPeople?: boolean;
  withStacked?: boolean;
  order?: SearchOrder;
}

export type SmartSearchOptions = SearchDateOptions &
  SearchEmbeddingOptions &
  SearchExifOptions &
  SearchOneToOneRelationOptions &
  Omit<SearchStatusOptions, 'visibility'> &
  SearchUserIdOptions &
  SearchPeopleOptions &
  SearchTagOptions &
  SearchAlbumOptions &
  SearchOcrOptions &
  SearchSpaceOptions &
  SearchOrderOptions & { visibility?: AssetVisibility | 'not-locked'; viewingUserId?: string };

export type LargeAssetSearchOptions = AssetSearchOptions & { minFileSize?: number };

export interface FaceEmbeddingSearch extends Omit<SearchEmbeddingOptions, 'userIds'> {
  clusterGroupId: string;
  hasPerson?: boolean;
  numResults: number;
  maxDistance: number;
  minBirthDate?: Date | null;
  /** Gallery: a video face's recognition rules (src/gallery/utils/video-face-search.ts). */
  excludeOtherFacesOfVideo?: string;
  /** Gallery: only this owner's faces and people, not the cluster group's (src/gallery/utils/recognition-owner.ts). */
  ownerId?: string;
}

export interface FaceSearchResult {
  distance: number;
  id: string;
  personGroupId: string | null;
}

export interface AssetDuplicateResult {
  assetId: string;
  duplicateId: string | null;
  distance: number;
}

export interface GetStatesOptions {
  country?: string;
}

export interface GetCitiesOptions extends GetStatesOptions {
  state?: string;
}

export interface GetCameraModelsOptions {
  make?: string;
  lensModel?: string;
}

export interface GetCameraMakesOptions {
  model?: string;
  lensModel?: string;
}

export interface GetCameraLensModelsOptions {
  make?: string;
  model?: string;
}

const searchOrderColumns = {
  [SearchOrderField.FileCreatedAt]: { column: 'asset.fileCreatedAt', exif: false },
  [SearchOrderField.LocalDateTime]: { column: 'asset.localDateTime', exif: false },
  [SearchOrderField.FileSizeInBytes]: { column: 'asset_exif.fileSizeInByte', exif: true },
  [SearchOrderField.Rating]: { column: 'asset_exif.rating', exif: true },
} as const;

@Injectable()
export class SearchRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  // TODO(v4): remove with the deprecated flat-field search API
  @GenerateSql({ params: [DummyValue.UUID] })
  getEmbedding(assetId: string) {
    return this.db
      .selectFrom('smart_search')
      .select('embedding')
      .where('assetId', '=', assetId)
      .executeTakeFirst()
      .then((row) => row?.embedding ?? null);
  }

  @GenerateSql(
    {
      params: [
        { page: 1, size: 100 },
        {
          takenAfter: DummyValue.DATE,
          lensModel: DummyValue.STRING,
          withStacked: true,
          isFavorite: true,
          userIds: [DummyValue.UUID],
          authUserId: DummyValue.UUID,
        },
      ],
    },
    {
      name: 'identity-filter',
      params: [
        { page: 1, size: 100 },
        {
          userIds: [DummyValue.UUID],
          timelineSpaceIds: [DummyValue.UUID],
          identityIds: [DummyValue.UUID],
          withStacked: true,
        },
      ],
    },
  )
  async searchMetadata(pagination: SearchPaginationOptions, options: AssetSearchOptions) {
    const orderDirection = (options.orderDirection?.toLowerCase() || 'desc') as OrderByDirection;
    const items = await searchAssetBuilderWithLocalTaken(this.db, options)
      .select(columns.searchAsset)
      // #763: project the per-user overlay onto the rows feeding mapAsset. Not folded into
      // searchAssetBuilderLegacy itself — searchStatistics also builds on it with an aggregate
      // countAll() and no GROUP BY, so an unconditional row-level SELECT there would break it.
      .$if(!!options.authUserId, (qb) =>
        qb.select((eb) => favoriteExistsFor(eb, options.authUserId!).as('isFavoriteForUser')),
      )
      // Fork: sorted by local taken time (wall clock), the timeline's order and the column the taken
      // range filters on (src/utils/asset-filter.ts). Deliberate: a date-filtered page then walks
      // asset_localDateTime_range_idx; sorting by fileCreatedAt instead scans every newer asset.
      .orderBy('asset.localDateTime', orderDirection)
      .orderBy('asset.id', orderDirection)
      .limit(pagination.size + 1)
      .offset((pagination.page - 1) * pagination.size)
      .execute();

    return paginationHelper(items, pagination.size);
  }

  // TODO(v4): remove with the deprecated flat-field search API
  @GenerateSql({
    params: [
      {
        takenAfter: DummyValue.DATE,
        lensModel: DummyValue.STRING,
        isFavorite: true,
        userIds: [DummyValue.UUID],
        authUserId: DummyValue.UUID,
      },
    ],
  })
  searchStatistics(options: AssetSearchOptions) {
    // A plain count is quick with the EXISTS arms; an album filter looks up every asset in scope.
    const wholeScope = !!(options.isInAlbum || options.isNotInAlbum) && readsWholeScope(options);
    return searchAssetBuilderWithLocalTaken(this.db, { ...options, wholeScope })
      .select((qb) => qb.fn.countAll<number>().as('total'))
      .executeTakeFirstOrThrow();
  }

  // TODO(v4): remove with the deprecated flat-field search API
  @GenerateSql({
    params: [
      100,
      {
        takenAfter: DummyValue.DATE,
        lensModel: DummyValue.STRING,
        withStacked: true,
        isFavorite: true,
        userIds: [DummyValue.UUID],
        authUserId: DummyValue.UUID,
      },
    ],
  })
  async searchRandom(size: number, options: AssetSearchOptions) {
    return searchAssetBuilderWithLocalTaken(this.db, options)
      .select(columns.searchAsset)
      .$if(!!options.authUserId, (qb) =>
        // #763: see searchMetadata above for why this lives per-caller rather than in searchAssetBuilderLegacy.
        qb.select((eb) => favoriteExistsFor(eb, options.authUserId!).as('isFavoriteForUser')),
      )
      .orderBy(sql`random()`)
      .limit(size)
      .execute();
  }

  // TODO(v4): remove with the deprecated flat-field search API
  @GenerateSql({
    params: [
      100,
      {
        takenAfter: DummyValue.DATE,
        lensModel: DummyValue.STRING,
        withStacked: true,
        isFavorite: true,
        userIds: [DummyValue.UUID],
        authUserId: DummyValue.UUID,
      },
    ],
  })
  searchLargeAssets(size: number, options: LargeAssetSearchOptions) {
    const orderDirection = (options.orderDirection?.toLowerCase() || 'desc') as OrderByDirection;
    return searchAssetBuilderWithLocalTaken(this.db, { ...options, wholeScope: readsWholeScope(options) })
      .select(columns.searchAsset)
      .$if(!!options.authUserId, (qb) =>
        // #763: see searchMetadata above for why this lives per-caller rather than in searchAssetBuilderLegacy.
        qb.select((eb) => favoriteExistsFor(eb, options.authUserId!).as('isFavoriteForUser')),
      )
      .$call(withExifInner)
      .$if(options.visibility !== AssetVisibility.Hidden, (qb) =>
        qb.where('asset.visibility', '!=', sql.lit(AssetVisibility.Hidden)),
      )
      .where('asset_exif.fileSizeInByte', '>', options.minFileSize || 0)
      .orderBy('asset_exif.fileSizeInByte', orderDirection)
      .limit(size)
      .execute();
  }

  // TODO(v4): remove with the deprecated flat-field search API
  @GenerateSql({
    params: [
      { page: 1, size: 200 },
      {
        takenAfter: DummyValue.DATE,
        embedding: DummyValue.VECTOR,
        lensModel: DummyValue.STRING,
        withStacked: true,
        isFavorite: true,
        userIds: [DummyValue.UUID],
        authUserId: DummyValue.UUID,
        spacePersonIds: [DummyValue.UUID],
        timelineSpaceIds: [DummyValue.UUID, DummyValue.UUID],
        orderDirection: 'desc',
        maxDistance: 0.75,
      },
    ],
  })
  searchSmart(pagination: SearchPaginationOptions, options: SmartSearchOptions) {
    return this.db.transaction().execute(async (trx) => {
      await sql`set local vchordrq.probes = ${sql.lit(probes[VectorIndex.Clip])}`.execute(trx);

      const { kind, outer } = buildSearchSmartQueries(trx, pagination, options);
      if (kind === 'cte') {
        const items = (await outer.execute()) as MapAsset[];
        return paginationHelper(items, pagination.size);
      }
      const items = await outer.execute();
      return paginationHelper(items, pagination.size);
    });
  }

  @GenerateSql({
    params: [
      {
        userIds: [DummyValue.UUID],
        embedding: DummyValue.VECTOR,
        numResults: 10,
        maxDistance: 0.6,
      },
    ],
  })
  searchFaces({
    clusterGroupId,
    embedding,
    numResults,
    maxDistance,
    hasPerson,
    minBirthDate,
    excludeOtherFacesOfVideo,
    ownerId,
  }: FaceEmbeddingSearch) {
    return this.db.transaction().execute(async (trx) => {
      await sql`set local vchordrq.probes = ${sql.lit(probes[VectorIndex.Face])}`.execute(trx);
      return await trx
        .with('cte', (qb) =>
          qb
            .selectFrom('asset_face')
            .innerJoin('asset', 'asset.id', 'asset_face.assetId')
            .innerJoin('face_search', 'face_search.faceId', 'asset_face.id')
            .select((eb) => [
              'asset_face.id',
              personGroupOf(eb, ownerId),
              sql<number>`face_search.embedding <=> ${embedding}`.as('distance'),
            ])
            .$if(!!ownerId, (qb) => qb.where((eb) => onPhotoOf(eb, ownerId!)))
            .where('asset.ownerId', 'in', (eb) =>
              eb.selectFrom('user').select('user.id').where('user.clusterGroupId', '=', clusterGroupId),
            )
            .where('asset.deletedAt', 'is', null)
            .where('asset_face.deletedAt', 'is', null) // Gallery: a soft-deleted face keeps its face_search row
            .$if(!!hasPerson, (qb) => qb.where('asset_face.personGroupId', 'is not', null))
            .$if(!!hasPerson && !!ownerId, (qb) => qb.where((eb) => onPersonOf(eb, ownerId!)))
            .$if(!!excludeOtherFacesOfVideo, (qb) =>
              qb.where((eb) => notOtherFaceOfSameVideo(eb, excludeOtherFacesOfVideo!)),
            )
            .$if(!!minBirthDate, (qb) =>
              qb.where((eb) =>
                eb.not(
                  eb.exists(
                    eb
                      .selectFrom('person')
                      .select('person.personGroupId')
                      .whereRef('person.personGroupId', '=', 'asset_face.personGroupId')
                      .where('person.birthDate', '>', minBirthDate!),
                  ),
                ),
              ),
            )
            .orderBy('distance')
            .limit(numResults),
        )
        .selectFrom('cte')
        .selectAll()
        .where('cte.distance', '<=', maxDistance)
        .execute();
    });
  }

  @GenerateSql({ params: [DummyValue.STRING] })
  searchPlaces(placeName: string) {
    return this.db
      .selectFrom('geodata_places')
      .selectAll()
      .where(
        () =>
          // kysely doesn't support trigram %>> or <->>> operators
          sql`
            f_unaccent(name) %>> f_unaccent(${placeName}) or
            f_unaccent("admin2Name") %>> f_unaccent(${placeName}) or
            f_unaccent("admin1Name") %>> f_unaccent(${placeName}) or
            f_unaccent("alternateNames") %>> f_unaccent(${placeName})
          `,
      )
      .orderBy(
        sql`
          coalesce(f_unaccent(name) <->>> f_unaccent(${placeName}), 0.1) +
          coalesce(f_unaccent("admin2Name") <->>> f_unaccent(${placeName}), 0.1) +
          coalesce(f_unaccent("admin1Name") <->>> f_unaccent(${placeName}), 0.1) +
          coalesce(f_unaccent("alternateNames") <->>> f_unaccent(${placeName}), 0.1)
        `,
      )
      .limit(20)
      .execute();
  }

  @GenerateSql(
    { params: [[DummyValue.UUID], [DummyValue.UUID]] },
    { name: 'with authUserId', params: [[DummyValue.UUID], [DummyValue.UUID], DummyValue.UUID] },
  )
  getAssetsByCity(userIds: string[], timelineSpaceIds?: string[], authUserId?: string, privateViewer?: PrivateViewer) {
    // #867: the places page is the "view all" of the Explore strip, so it carries the same scope —
    // own (and partner) assets, plus anything reachable through a space the viewer kept on their
    // timeline. Built from a detached expression builder because the recursive `cte` widens the
    // schema of the builders below past the shared helpers' `ExpressionBuilder<DB, keyof DB>`; the
    // predicate only ever references `asset.*`, so the emitted SQL is unaffected.
    const viewerScope = () => {
      const eb = expressionBuilder<DB, 'asset'>();
      return ownedOrSharedWithViewer(
        eb,
        eb('asset.ownerId', '=', anyUuid(userIds)),
        timelineSpaceIds?.length
          ? { scope: { spaceIds: timelineSpaceIds }, albumTimelineGate: 'space-tab' }
          : undefined,
      );
    };

    return this.db
      .withRecursive('cte', (qb) => {
        const base = qb
          .selectFrom('asset_exif')
          .select(['city', 'assetId'])
          .innerJoin('asset', 'asset.id', 'asset_exif.assetId')
          .where(viewerScope())
          .where(notPrivateWhere(privateViewer))
          .where('asset.visibility', '=', AssetVisibility.Timeline)
          .where('asset.type', '=', AssetType.Image)
          .where('asset.deletedAt', 'is', null)
          .orderBy('city')
          .limit(1);

        const recursive = qb
          .selectFrom('cte')
          .select(['l.city', 'l.assetId'])
          .innerJoinLateral(
            (qb) =>
              qb
                .selectFrom('asset_exif')
                .select(['city', 'assetId'])
                .innerJoin('asset', 'asset.id', 'asset_exif.assetId')
                .where(viewerScope())
                .where(notPrivateWhere(privateViewer))
                .where('asset.visibility', '=', AssetVisibility.Timeline)
                .where('asset.type', '=', AssetType.Image)
                .where('asset.deletedAt', 'is', null)
                .whereRef('asset_exif.city', '>', 'cte.city')
                .orderBy('city')
                .limit(1)
                .as('l'),
            (join) => join.onTrue(),
          );

        return sql<{ city: string; assetId: string }>`(${base} union all ${recursive})`;
      })
      .selectFrom('asset')
      .innerJoin('asset_exif', 'asset.id', 'asset_exif.assetId')
      .innerJoin('cte', 'asset.id', 'cte.assetId')
      .select(columns.searchAsset)
      .select((eb) =>
        eb
          .fn('to_jsonb', [eb.table('asset_exif')])
          .$castTo<ShallowDehydrateObject<Selectable<AssetExifTable>>>()
          .as('exifInfo'),
      )
      .$if(!!authUserId, (qb) =>
        // #763: project the per-user overlay for the CALLER onto the rows feeding
        // search.service.ts's getAssetsByCity -> mapAsset. The `eb` here is scoped to
        // `DB & { cte: ... }` (the `withRecursive('cte', ...)` above), which Kysely's
        // ExpressionBuilder generics don't consider assignable to the plain
        // `ExpressionBuilder<DB, keyof DB>` favoriteExistsFor expects, even though the
        // 'asset_favorite' table it queries is unaffected by the extra CTE in scope. Safe cast
        // (same mechanism as asset.repository.ts's getTimeBucket).
        qb.select((eb) =>
          favoriteExistsFor(eb as unknown as ExpressionBuilder<DB, keyof DB>, authUserId!).as('isFavoriteForUser'),
        ),
      )
      .orderBy('asset_exif.city')
      .execute();
  }

  async upsert(assetId: string, embedding: string): Promise<void> {
    await this.db
      .insertInto('smart_search')
      .values({ assetId, embedding })
      .onConflict((oc) => oc.column('assetId').doUpdateSet((eb) => ({ embedding: eb.ref('excluded.embedding') })))
      .execute();
  }

  async getCountries(userIds: string[]): Promise<string[]> {
    const res = await this.getExifField('country', userIds).execute();
    return res.map((row) => row.country!);
  }

  @GenerateSql({ params: [[DummyValue.UUID], DummyValue.STRING] })
  async getStates(userIds: string[], { country }: GetStatesOptions): Promise<string[]> {
    const res = await this.getExifField('state', userIds)
      .$if(!!country, (qb) => qb.where('country', '=', country!))
      .execute();

    return res.map((row) => row.state!);
  }

  @GenerateSql({ params: [[DummyValue.UUID], DummyValue.STRING, DummyValue.STRING] })
  async getCities(userIds: string[], { country, state }: GetCitiesOptions): Promise<string[]> {
    const res = await this.getExifField('city', userIds)
      .$if(!!country, (qb) => qb.where('country', '=', country!))
      .$if(!!state, (qb) => qb.where('state', '=', state!))
      .execute();

    return res.map((row) => row.city!);
  }

  @GenerateSql({ params: [[DummyValue.UUID], DummyValue.STRING, DummyValue.STRING] })
  async getCameraMakes(userIds: string[], { model, lensModel }: GetCameraMakesOptions): Promise<string[]> {
    const res = await this.getExifField('make', userIds)
      .$if(!!model, (qb) => qb.where('model', '=', model!))
      .$if(!!lensModel, (qb) => qb.where('lensModel', '=', lensModel!))
      .execute();

    return res.map((row) => row.make!);
  }

  @GenerateSql({ params: [[DummyValue.UUID], DummyValue.STRING, DummyValue.STRING] })
  async getCameraModels(userIds: string[], { make, lensModel }: GetCameraModelsOptions): Promise<string[]> {
    const res = await this.getExifField('model', userIds)
      .$if(!!make, (qb) => qb.where('make', '=', make!))
      .$if(!!lensModel, (qb) => qb.where('lensModel', '=', lensModel!))
      .execute();

    return res.map((row) => row.model!);
  }

  @GenerateSql({ params: [[DummyValue.UUID], DummyValue.STRING] })
  async getCameraLensModels(userIds: string[], { make, model }: GetCameraLensModelsOptions): Promise<string[]> {
    const res = await this.getExifField('lensModel', userIds)
      .$if(!!make, (qb) => qb.where('make', '=', make!))
      .$if(!!model, (qb) => qb.where('model', '=', model!))
      .execute();

    return res.map((row) => row.lensModel!);
  }

  // TODO(v4): drop the V3 suffix once the legacy methods are removed
  @GenerateSql(...searchMetadataV3Examples)
  async searchMetadataV3(
    pagination: CursorPaginationOptions<MetadataCursor>,
    options: AssetSearchBuilderV3Options,
    scope: AssetSearchScope,
  ) {
    const { cursor } = pagination;
    const { field, direction } = options.order ?? DEFAULT_SEARCH_ORDER;
    const { column, exif } = searchOrderColumns[field];
    const op = direction === AssetOrder.Asc ? '>' : '<';
    const eb = expressionBuilder<DB, 'asset' | 'asset_exif'>();
    const items = await searchAssetBuilder(this.db, options, scope)
      .select(columns.searchAsset)
      .$if(!!scope.favoriteUserId, (qb) =>
        qb.select((eb) => favoriteExistsFor(eb, scope.favoriteUserId!).as('isFavoriteForUser')),
      )
      .$if(exif, (qb) => qb.leftJoin('asset_exif', 'asset.id', 'asset_exif.assetId').select(column))
      .$if(!!cursor, (qb) => {
        const { value, id } = cursor!;
        if (value === null) {
          return qb.where(eb.and([eb(column, 'is', null), eb('asset.id', op, asUuid(id))]));
        }

        const after = eb(eb.refTuple(column, 'asset.id'), op, eb.tuple(value, asUuid(id)));
        return qb.where(exif ? eb.or([after, eb(column, 'is', null)]) : after);
      })
      .orderBy(eb.ref(column), (ob) => {
        const ordered = direction === AssetOrder.Asc ? ob.asc() : ob.desc();
        // nulls last: assets without an asset_exif row would otherwise lead descending results
        return exif ? ordered.nullsLast() : ordered;
      })
      // id tie-break for deterministic pagination
      .orderBy('asset.id', direction)
      .limit(pagination.take + 1)
      .execute();
    return paginationHelper(items, pagination.take);
  }

  // TODO(v4): drop the V3 suffix once the legacy methods are removed
  @GenerateSql(...searchRandomV3Examples)
  searchRandomV3(
    size: number,
    options: Omit<AssetSearchBuilderV3Options, 'order'>,
    scope: AssetSearchScope,
  ): Promise<MapAsset[]> {
    return searchAssetBuilder(this.db, options, scope)
      .select(columns.searchAsset)
      .$if(!!scope.favoriteUserId, (qb) =>
        qb.select((eb) => favoriteExistsFor(eb, scope.favoriteUserId!).as('isFavoriteForUser')),
      )
      .orderBy(sql`random()`)
      .limit(size)
      .execute();
  }

  // TODO(v4): drop the V3 suffix once the legacy methods are removed
  @GenerateSql(...searchSmartV3Examples)
  searchSmartV3(
    pagination: CursorPaginationOptions<SmartCursor>,
    options: Omit<AssetSearchBuilderV3Options, 'order'> & { embedding: string },
    scope: AssetSearchScope,
  ) {
    const { cursor } = pagination;
    return this.db.transaction().execute(async (trx) => {
      await sql`set local vchordrq.probes = ${sql.lit(probes[VectorIndex.Clip])}`.execute(trx);
      const distance = sql<number>`smart_search.embedding <=> ${options.embedding}`;
      const items = await searchAssetBuilder(trx, options, scope)
        .select(columns.searchAsset)
        .$if(!!scope.favoriteUserId, (qb) =>
          qb.select((eb) => favoriteExistsFor(eb, scope.favoriteUserId!).as('isFavoriteForUser')),
        )
        .select(distance.as('distance'))
        .innerJoin('smart_search', 'asset.id', 'smart_search.assetId')
        .$if(!!cursor, (qb) => qb.where(distance, '>', cursor!.distance))
        // no id tie-break: a secondary sort key keeps the query from using the vector index
        .orderBy(distance)
        .limit(pagination.take + 1)
        .execute();
      return paginationHelper(items, pagination.take);
    });
  }

  // TODO(v4): drop the V3 suffix once the legacy methods are removed
  @GenerateSql(...searchStatisticsV3Examples)
  searchStatisticsV3(options: AssetSearchBuilderV3Options, scope: AssetSearchScope) {
    return searchAssetBuilder(this.db, options, scope)
      .select((qb) => qb.fn.countAll<number>().as('total'))
      .executeTakeFirstOrThrow();
  }

  private getExifField(field: 'city' | 'state' | 'country' | 'make' | 'model' | 'lensModel', userIds: string[]) {
    return this.db
      .selectFrom('asset_exif')
      .select(field)
      .distinctOn(field)
      .innerJoin('asset', 'asset.id', 'asset_exif.assetId')
      .where('ownerId', '=', anyUuid(userIds))
      .where('visibility', '=', AssetVisibility.Timeline)
      .where('deletedAt', 'is', null)
      .where(field, 'is not', null)
      .where(field, '!=', '');
  }
}
