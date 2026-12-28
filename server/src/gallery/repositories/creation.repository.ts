import { Injectable } from '@nestjs/common';
import { sql, type ExpressionBuilder, type Insertable, type Kysely, type Updateable } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import {
  AssetFileType,
  AssetType,
  AssetVisibility,
  CreationLook,
  CreationMake,
  CreationOften,
  CreationStatus,
  CreationWhen,
} from 'src/enum.js';
import { FIXED_RULES } from 'src/gallery/utils/creations.js';
import { personIsPet } from 'src/gallery/utils/person-sidecar.js';
import { projectedDuration } from 'src/gallery/utils/projected-duration.js';
import { DB } from 'src/schema/index.js';
import type { CreationRuleTable } from 'src/schema/tables/creation-rule.table.js';
import type { CreationTable } from 'src/schema/tables/creation.table.js';
import { anyUuid } from 'src/utils/database.js';
import { favoriteExistsFor } from 'src/utils/favorite.js';
import {
  hiddenFromOwnTimeline,
  timelineHiddenScopeIsEmpty,
  type TimelineHiddenScope,
} from 'src/utils/shared-space-album-scope.js';

/** Whose photos, and what they keep off their own timeline. */
export type CreationOwner = {
  id: string;
  hiddenScope?: TimelineHiddenScope;
  /** The spaces on their timeline: a photo in one of these stays, whatever else hides it. */
  visibleSpaceIds?: string[];
};

export type CreationPhotoFilter = {
  /** From this moment (inclusive) to `before` (exclusive), in the photo's own local time. */
  from?: Date;
  before?: Date;
  ids?: string[];
  personId?: string;
  withPet?: boolean;
  isFavorite?: boolean;
  country?: string;
  city?: string;
  /** Within about 300 meters. */
  near?: { latitude: number; longitude: number };
  hasLocation?: boolean;
  /** Leaves out what this rule already used. */
  unusedBy?: string;
  /** A film shows videos too. */
  withVideos?: boolean;
  order?: 'asc' | 'desc';
  limit?: number;
};

export type CreationPhoto = {
  id: string;
  localDateTime: Date;
  thumbhash: Buffer | null;
  country: string | null;
  city: string | null;
  latitude: number | null;
  longitude: number | null;
  /** The camera. */
  make: string | null;
  model: string | null;
  width: number | null;
  height: number | null;
  type: AssetType;
  duration: number | null;
};

// What a camera or a scanner writes when it has no clock.
const NO_CLOCK_DAYS = ['1904-01-01', '1970-01-01'];
const localDay = sql<string>`to_char(asset."localDateTime" at time zone 'UTC', 'YYYY-MM-DD')`;

const NEAR_LATITUDE = 0.003;
const nearLongitude = (latitude: number) => NEAR_LATITUDE / Math.max(0.1, Math.cos((latitude * Math.PI) / 180));

@Injectable()
export class CreationRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /**
  Photos a creation may show: the owner's own, on their timeline, with a preview, with nobody in them the owner has
  hidden, and not a saved creation or a film itself. Every photo of a creation comes through here, when it is made and when read.
  */
  @GenerateSql(
    { params: [{ id: DummyValue.UUID }, { from: DummyValue.DATE, before: DummyValue.DATE, limit: 100 }] },
    { name: 'ids', params: [{ id: DummyValue.UUID }, { ids: [DummyValue.UUID] }] },
    { name: 'person', params: [{ id: DummyValue.UUID }, { personId: DummyValue.UUID, unusedBy: DummyValue.UUID }] },
    { name: 'pets', params: [{ id: DummyValue.UUID }, { withPet: true }] },
    { name: 'favorites', params: [{ id: DummyValue.UUID }, { isFavorite: true, order: 'desc' }] },
    { name: 'videos', params: [{ id: DummyValue.UUID }, { withVideos: true }] },
    {
      name: 'near',
      params: [{ id: DummyValue.UUID }, { near: { latitude: 1, longitude: 1 }, city: DummyValue.STRING }],
    },
  )
  getPhotos(owner: CreationOwner, filter: CreationPhotoFilter): Promise<CreationPhoto[]> {
    const { hiddenScope, visibleSpaceIds = [] } = owner;
    const { from, before, ids, personId, withPet, isFavorite, country, city, near, hasLocation, unusedBy } = filter;
    const { withVideos, order = 'asc', limit } = filter;
    return this.db
      .selectFrom('asset')
      .leftJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
      .select([
        'asset.id',
        'asset.localDateTime',
        'asset.thumbhash',
        'asset_exif.country',
        'asset_exif.city',
        'asset_exif.latitude',
        'asset_exif.longitude',
        'asset_exif.make',
        'asset_exif.model',
        'asset.type',
        'asset.width',
        'asset.height',
      ])
      .select((eb) => projectedDuration(eb as unknown as ExpressionBuilder<DB, 'asset'>))
      .where('asset.ownerId', '=', owner.id)
      .$if(!withVideos, (qb) => qb.where('asset.type', '=', AssetType.Image))
      .$if(!!withVideos, (qb) => qb.where('asset.type', 'in', [AssetType.Image, AssetType.Video]))
      .where('asset.visibility', '=', AssetVisibility.Timeline)
      .where('asset.deletedAt', 'is', null)
      .where(localDay, 'not in', NO_CLOCK_DAYS)
      .$if(!!hiddenScope && !timelineHiddenScopeIsEmpty(hiddenScope), (qb) =>
        qb.where((eb) =>
          hiddenFromOwnTimeline(eb as unknown as ExpressionBuilder<DB, keyof DB>, hiddenScope!, {
            kind: 'inline',
            visibleSpaceIds,
            viewerId: owner.id,
          })!,
        ),
      )
      .where((eb) =>
        eb.exists(
          eb
            .selectFrom('asset_file')
            .select('asset_file.assetId')
            .whereRef('asset_file.assetId', '=', 'asset.id')
            .where('asset_file.type', '=', AssetFileType.Preview),
        ),
      )
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('asset_face as hidden_face')
              .innerJoin('person as hidden_person', 'hidden_person.personGroupId', 'hidden_face.personGroupId')
              .select('hidden_face.id')
              .whereRef('hidden_face.assetId', '=', 'asset.id')
              .where('hidden_face.deletedAt', 'is', null)
              .where('hidden_person.ownerId', '=', owner.id)
              .where('hidden_person.isHidden', '=', true),
          ),
        ),
      )
      .where((eb) =>
        eb.not(
          eb.exists(eb.selectFrom('creation').select('creation.id').whereRef('creation.savedAssetId', '=', 'asset.id')),
        ),
      )
      .where((eb) =>
        eb.not(eb.exists(eb.selectFrom('film').select('film.id').whereRef('film.assetId', '=', 'asset.id'))),
      )
      .$if(!!from, (qb) => qb.where('asset.localDateTime', '>=', from!))
      .$if(!!before, (qb) => qb.where('asset.localDateTime', '<', before!))
      .$if(!!ids, (qb) => qb.where('asset.id', '=', anyUuid(ids!)))
      .$if(!!personId || !!withPet, (qb) =>
        qb.where((eb) =>
          eb.exists(
            eb
              .selectFrom('asset_face')
              .innerJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
              .select('asset_face.id')
              .whereRef('asset_face.assetId', '=', 'asset.id')
              .where('asset_face.deletedAt', 'is', null)
              .where('asset_face.isVisible', '=', true)
              .where('person.ownerId', '=', owner.id)
              .$if(!!personId, (qb) => qb.where('person.personGroupId', '=', personId!))
              .$if(!!withPet, (qb) => qb.where(personIsPet())),
          ),
        ),
      )
      .$if(!!isFavorite, (qb) => qb.where((eb) => favoriteExistsFor(eb, owner.id)))
      .$if(!!country, (qb) => qb.where('asset_exif.country', '=', country!))
      .$if(!!city, (qb) => qb.where('asset_exif.city', '=', city!))
      .$if(!!hasLocation, (qb) =>
        qb.where('asset_exif.latitude', 'is not', null).where('asset_exif.longitude', 'is not', null),
      )
      .$if(!!near, (qb) => {
        const { latitude, longitude } = near!;
        const width = nearLongitude(latitude);
        return qb
          .where('asset_exif.latitude', '>=', latitude - NEAR_LATITUDE)
          .where('asset_exif.latitude', '<=', latitude + NEAR_LATITUDE)
          .where('asset_exif.longitude', '>=', longitude - width)
          .where('asset_exif.longitude', '<=', longitude + width);
      })
      .$if(!!unusedBy, (qb) =>
        qb.where((eb) =>
          eb.not(
            eb.exists(
              eb
                .selectFrom('creation_asset')
                .innerJoin('creation as earlier', 'earlier.id', 'creation_asset.creationId')
                .select('creation_asset.assetId')
                .whereRef('creation_asset.assetId', '=', 'asset.id')
                .where('earlier.ruleId', '=', unusedBy!),
            ),
          ),
        ),
      )
      .orderBy('asset.localDateTime', order)
      .orderBy('asset.id', order)
      .$if(!!limit, (qb) => qb.limit(limit!))
      .execute();
  }

  /** Somebody this owner can write a rule about. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getPerson(ownerId: string, personId: string) {
    return this.db
      .selectFrom('person')
      .select('person.personGroupId as id')
      .where('person.ownerId', '=', ownerId)
      .where('person.personGroupId', '=', personId)
      .where('person.isHidden', '=', false)
      .executeTakeFirst();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getOwnedAsset(ownerId: string, assetId: string) {
    return this.db
      .selectFrom('asset')
      .select('asset.id')
      .where('asset.ownerId', '=', ownerId)
      .where('asset.id', '=', assetId)
      .executeTakeFirst();
  }

  /** Gives an owner a row for every fixed rule they have none for yet. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async addFixedRules(ownerId: string) {
    await this.db
      .insertInto('creation_rule')
      .values(Object.entries(FIXED_RULES).map(([fixedKey, rule]) => ({ ownerId, fixedKey, ...rule })))
      .onConflict((oc) => oc.columns(['ownerId', 'fixedKey']).doNothing())
      .execute();
  }

  /** Each rule with the time it last made something, whatever became of that. */
  @GenerateSql({ params: [DummyValue.UUID] })
  getRules(ownerId: string) {
    return this.db
      .selectFrom('creation_rule')
      .selectAll('creation_rule')
      .select((eb) =>
        eb
          .selectFrom('creation')
          .select((eb) => eb.fn.max('creation.createdAt').as('at'))
          .whereRef('creation.ruleId', '=', 'creation_rule.id')
          .as('lastMadeAt'),
      )
      .where('creation_rule.ownerId', '=', ownerId)
      .orderBy('creation_rule.createdAt')
      .orderBy('creation_rule.id')
      .execute();
  }

  createRule(rule: Insertable<CreationRuleTable>) {
    return this.db.insertInto('creation_rule').values(rule).returningAll().executeTakeFirstOrThrow();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, { isEnabled: false }] })
  updateRule(ownerId: string, id: string, rule: Updateable<CreationRuleTable>) {
    return this.db
      .updateTable('creation_rule')
      .set(rule)
      .where('id', '=', id)
      .where('ownerId', '=', ownerId)
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  /** The rule, and what it suggested that nobody saved. */
  async deleteRule(ownerId: string, id: string) {
    await this.db.transaction().execute(async (tx) => {
      await tx
        .deleteFrom('creation')
        .where('ownerId', '=', ownerId)
        .where('ruleId', '=', id)
        .where('status', '!=', CreationStatus.Saved)
        .execute();
      await tx.deleteFrom('creation_rule').where('ownerId', '=', ownerId).where('id', '=', id).execute();
    });
  }

  /** Suggestions still waiting for an answer, the newest first. Those of a rule that is off are left out. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.DATE] })
  getOpen(ownerId: string, since: Date) {
    return this.db
      .selectFrom('creation')
      .leftJoin('creation_rule', 'creation_rule.id', 'creation.ruleId')
      .selectAll('creation')
      .select(
        sql<string[]>`ARRAY(
          SELECT "creation_asset"."assetId" FROM "creation_asset"
          WHERE "creation_asset"."creationId" = "creation"."id" ORDER BY "creation_asset"."position"
        )`.as('assetIds'),
      )
      .where('creation.ownerId', '=', ownerId)
      .where('creation.status', '=', CreationStatus.Open)
      .where('creation.createdAt', '>=', since)
      .where((eb) => eb.or([eb('creation.ruleId', 'is', null), eb('creation_rule.isEnabled', '=', true)]))
      .orderBy('creation.createdAt', 'desc')
      .orderBy('creation.id')
      .execute();
  }

  async create(creation: Insertable<CreationTable>, assetIds: string[]) {
    await this.db.transaction().execute(async (tx) => {
      const { id } = await tx.insertInto('creation').values(creation).returning('id').executeTakeFirstOrThrow();
      await tx
        .insertInto('creation_asset')
        .values(assetIds.map((assetId, position) => ({ creationId: id, assetId, position })))
        .execute();
    });
  }

  /** Answers a suggestion of this owner; nothing comes back when there is none to answer. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, { status: CreationStatus.Dismissed }] })
  answer(ownerId: string, id: string, answer: { status: CreationStatus; savedAssetId?: string }) {
    return this.db
      .updateTable('creation')
      .set(answer)
      .where('id', '=', id)
      .where('ownerId', '=', ownerId)
      .where('status', '=', CreationStatus.Open)
      .returning('id')
      .executeTakeFirst();
  }

  /**
  Drops what nobody saved and is so old that its photos may be used again. A saved one stays: it is what keeps the
  photo made of it out of later creations.
  */
  @GenerateSql({ params: [DummyValue.DATE] })
  async deleteOld(before: Date) {
    await this.db
      .deleteFrom('creation')
      .where('status', '!=', CreationStatus.Saved)
      .where('createdAt', '<', before)
      .execute();
  }
}

export type CreationRuleRow = {
  id: string;
  fixedKey: string | null;
  name: string;
  when: CreationWhen;
  personId: string | null;
  words: string | null;
  make: CreationMake;
  look: CreationLook;
  often: CreationOften;
  isEnabled: boolean;
};
