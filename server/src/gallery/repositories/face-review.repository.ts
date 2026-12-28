import { Injectable } from '@nestjs/common';
import { sql, type Kysely } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetVisibility } from 'src/enum.js';
import { personDisplayName } from 'src/gallery/utils/person-display-name.js';
import { personIdentityId, personIsPet } from 'src/gallery/utils/person-sidecar.js';
import { DB } from 'src/schema/index.js';
import { anyUuid } from 'src/utils/database.js';

export interface FaceReviewGroupRow {
  id: string;
  photoCount: number;
  /** The most similar named people, most similar first, without the ones a person already said no to. */
  personIds: string[];
  /** Distance to the first of `personIds`; null when it is further than `maxDistance`. */
  distance: number | null;
}

export interface FaceReviewPersonRow {
  id: string;
  name: string;
  updatedAt: Date;
}

/** Faces per unnamed group averaged to find its closest people, and compared one by one for the distance. */
const GROUP_SAMPLE = 10;
const GROUP_COMPARED = 5;
/** Known faces sampled per named person, and how many of the nearest count towards the distance. */
const PERSON_SAMPLE = 40;
const NEAREST_FACES = 5;
const CLOSEST_PEOPLE = 3;

/**
A face review question may be built from: the owner's own, visible, on a photo that is not trashed, offline, hidden or in
the locked folder (the same faces `reviewableAssetVisibility` admits). The asset state columns of
asset_face are copies kept by triggers, except isOffline.
*/
const reviewable = (ownerId: string) => sql<boolean>`(
  "asset_face"."ownerId" = ${ownerId}
  AND "asset_face"."deletedAt" IS NULL
  AND "asset_face"."isVisible" IS TRUE
  AND "asset_face"."assetDeletedAt" IS NULL
  AND "asset_face"."assetVisibility" IN (${sql.lit(AssetVisibility.Archive)}, ${sql.lit(AssetVisibility.Timeline)})
  AND EXISTS (SELECT FROM "asset" WHERE "asset"."id" = "asset_face"."assetId" AND "asset"."isOffline" = false)
)`;

/** The people a suggestion may name: the owner's own, named, not hidden, not a pet (isSuggestionScanTarget). */
const namedPeople = (ownerId: string) => sql`
  SELECT "person"."personGroupId" AS "id", ${personIdentityId()} AS "identityId"
  FROM "person"
  WHERE "person"."ownerId" = ${ownerId}
    AND BTRIM("person"."name") <> ''
    AND "person"."isHidden" = false
    AND NOT ${personIsPet()}`;

const knownFaces = (ownerId: string) => sql`
  SELECT "named"."id", "sample"."embedding"
  FROM "named"
  CROSS JOIN LATERAL (
    SELECT "face_search"."embedding"
    FROM "asset_face"
    INNER JOIN "face_search" ON "face_search"."faceId" = "asset_face"."id"
    WHERE "asset_face"."personGroupId" = "named"."id" AND ${reviewable(ownerId)}
    ORDER BY "asset_face"."id"
    LIMIT ${sql.lit(PERSON_SAMPLE)}
  ) "sample"`;

/** Queries of the face review queue (specs/2026-12-26-face-review-queue-design.md). */
@Injectable()
export class FaceReviewRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /**
  Every unnamed group of the owner with its photo count and its closest named people. The averages of a group and of a
  person decide who is closest; the distance is the mean over a few of the group's faces of how far each is from the
  person's nearest known faces, which tells right from wrong better than the group's cover face does.

  A group and a person each stay one row that carries its few faces. As rows of their own, those faces were read again
  for every group, or sorted once per pair of group and person: Postgres cannot estimate how many groups there are.
  */
  @GenerateSql({ params: [DummyValue.UUID, { minimumFaceCount: 3, maxDistance: 0.7 }] })
  async getUnnamedGroups(
    ownerId: string,
    { minimumFaceCount, maxDistance }: { minimumFaceCount: number; maxDistance: number },
  ): Promise<FaceReviewGroupRow[]> {
    const { rows } = await sql<FaceReviewGroupRow>`
      WITH "named" AS MATERIALIZED (${namedPeople(ownerId)}),
      "unnamed" AS MATERIALIZED (
        SELECT "candidate"."id", "faces"."photoCount"
        FROM (
          SELECT "person"."personGroupId" AS "id"
          FROM "person"
          WHERE "person"."ownerId" = ${ownerId}
            AND "person"."isHidden" = false
            AND NOT ${personIsPet()}
            AND ${personDisplayName('person', ownerId)} IS NULL
        ) "candidate"
        CROSS JOIN LATERAL (
          SELECT count(*) AS "faceCount", count(DISTINCT "asset_face"."assetId")::int AS "photoCount"
          FROM "asset_face"
          WHERE "asset_face"."personGroupId" = "candidate"."id" AND ${reviewable(ownerId)}
        ) "faces"
        WHERE "faces"."faceCount" >= ${Math.max(1, minimumFaceCount)}
      ),
      "known_face" AS MATERIALIZED (${knownFaces(ownerId)}),
      "known_average" AS MATERIALIZED (SELECT "id", avg("embedding") AS "embedding" FROM "known_face" GROUP BY "id"),
      "known_sample" AS (SELECT "id", array_agg("embedding") AS "embeddings" FROM "known_face" GROUP BY "id"),
      "rejected" AS (
        SELECT "asset_face"."personGroupId" AS "groupId", "named"."id" AS "personId"
        FROM "face_person_verdict"
        INNER JOIN "asset_face" ON "asset_face"."id" = "face_person_verdict"."assetFaceId"
        INNER JOIN "named" ON "named"."id" = "face_person_verdict"."personGroupId"
        WHERE "face_person_verdict"."status" = 'rejected' AND "asset_face"."ownerId" = ${ownerId}
          AND "asset_face"."personGroupId" IS NOT NULL
        UNION
        SELECT "asset_face"."personGroupId", "named"."id"
        FROM "face_person_verdict"
        INNER JOIN "asset_face" ON "asset_face"."id" = "face_person_verdict"."assetFaceId"
        INNER JOIN "named" ON "named"."identityId" = "face_person_verdict"."identityId"
        WHERE "face_person_verdict"."status" = 'rejected' AND "asset_face"."ownerId" = ${ownerId}
          AND "asset_face"."personGroupId" IS NOT NULL
      ),
      "rejected_people" AS (
        SELECT "groupId", array_agg("personId") AS "personIds" FROM "rejected" GROUP BY "groupId"
      ),
      "group_sample" AS (
        SELECT "unnamed"."id", "unnamed"."photoCount", "rejected_people"."personIds" AS "rejectedIds",
          "sample"."average", "sample"."embeddings"
        FROM "unnamed"
        LEFT JOIN "rejected_people" ON "rejected_people"."groupId" = "unnamed"."id"
        CROSS JOIN LATERAL (
          SELECT avg("face"."embedding") AS "average",
            (array_agg("face"."embedding" ORDER BY "face"."id"))[1:${sql.lit(GROUP_COMPARED)}] AS "embeddings"
          FROM (
            SELECT "asset_face"."id", "face_search"."embedding"
            FROM "asset_face"
            INNER JOIN "face_search" ON "face_search"."faceId" = "asset_face"."id"
            WHERE "asset_face"."personGroupId" = "unnamed"."id" AND ${reviewable(ownerId)}
            ORDER BY "asset_face"."id"
            LIMIT ${sql.lit(GROUP_SAMPLE)}
          ) "face"
        ) "sample"
      ),
      "closest" AS MATERIALIZED (
        SELECT "group_sample"."id", "group_sample"."photoCount", "group_sample"."embeddings",
          "people"."personIds", "people"."distance"
        FROM "group_sample"
        CROSS JOIN LATERAL (
          SELECT array_agg("person"."id" ORDER BY "person"."distance", "person"."id") AS "personIds",
            min("person"."distance") AS "distance"
          FROM (
            SELECT "known_average"."id", "group_sample"."average" <=> "known_average"."embedding" AS "distance"
            FROM "known_average"
            WHERE "group_sample"."average" IS NOT NULL
              AND ("group_sample"."rejectedIds" IS NULL OR "known_average"."id" <> ALL("group_sample"."rejectedIds"))
            ORDER BY "distance", "known_average"."id"
            LIMIT ${sql.lit(CLOSEST_PEOPLE)}
          ) "person"
        ) "people"
      )
      SELECT "closest"."id", "closest"."photoCount",
        COALESCE("closest"."personIds", '{}') AS "personIds",
        CASE WHEN "measured"."distance" <= ${maxDistance} THEN "measured"."distance" END AS "distance"
      FROM "closest"
      LEFT JOIN "known_sample" ON "known_sample"."id" = "closest"."personIds"[1]
        AND "closest"."distance" <= ${maxDistance}
      CROSS JOIN LATERAL (
        SELECT avg("nearest"."distance") AS "distance"
        FROM unnest("closest"."embeddings") AS "group_face" ("embedding")
        CROSS JOIN LATERAL (
          SELECT "group_face"."embedding" <=> "known"."embedding" AS "distance"
          FROM unnest("known_sample"."embeddings") AS "known" ("embedding")
          ORDER BY "distance"
          LIMIT ${sql.lit(NEAREST_FACES)}
        ) "nearest"
      ) "measured"
    `.execute(this.db);
    return rows;
  }

  /** The named people closest to each ungrouped face, for the one-tap choices beside a suggestion. */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  async getClosestPeople(ownerId: string, assetFaceIds: string[]): Promise<Map<string, string[]>> {
    if (assetFaceIds.length === 0) {
      return new Map();
    }
    const { rows } = await sql<{ assetFaceId: string; personIds: string[] }>`
      WITH "named" AS MATERIALIZED (${namedPeople(ownerId)}),
      "known_face" AS MATERIALIZED (${knownFaces(ownerId)}),
      "known_average" AS MATERIALIZED (SELECT "id", avg("embedding") AS "embedding" FROM "known_face" GROUP BY "id")
      SELECT "face_search"."faceId" AS "assetFaceId", "closest"."personIds"
      FROM "face_search"
      INNER JOIN "asset_face" ON "asset_face"."id" = "face_search"."faceId" AND ${reviewable(ownerId)}
      CROSS JOIN LATERAL (
        SELECT array_agg("nearest"."id" ORDER BY "nearest"."distance", "nearest"."id") AS "personIds"
        FROM (
          SELECT "known_average"."id", "known_average"."embedding" <=> "face_search"."embedding" AS "distance"
          FROM "known_average"
          INNER JOIN "named" ON "named"."id" = "known_average"."id"
          WHERE NOT EXISTS (
            SELECT FROM "face_person_verdict"
            WHERE "face_person_verdict"."assetFaceId" = "face_search"."faceId"
              AND "face_person_verdict"."status" IN ('rejected', 'ignored')
              AND (
                "face_person_verdict"."personGroupId" = "named"."id"
                OR "face_person_verdict"."identityId" = "named"."identityId"
              )
          )
          ORDER BY "distance", "known_average"."id"
          LIMIT ${sql.lit(CLOSEST_PEOPLE)}
        ) "nearest"
      ) "closest"
      WHERE "face_search"."faceId" = ${anyUuid(assetFaceIds)}
    `.execute(this.db);
    return new Map(rows.map(({ assetFaceId, personIds }) => [assetFaceId, personIds ?? []]));
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  getPeople(ownerId: string, personIds: string[]): Promise<FaceReviewPersonRow[]> {
    if (personIds.length === 0) {
      return Promise.resolve([]);
    }
    return this.db
      .selectFrom('person')
      .select(['person.personGroupId as id', 'person.name', 'person.updatedAt'])
      .where('person.ownerId', '=', ownerId)
      .where('person.personGroupId', '=', anyUuid(personIds))
      .execute();
  }

  /** Up to `perGroup` faces of each group, the largest in their photo first and one per photo. */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID], 6] })
  async getGroupFaces(ownerId: string, groupIds: string[], perGroup: number) {
    if (groupIds.length === 0) {
      return [];
    }
    const faces = await this.db
      .with('one_per_photo', (db) =>
        db
          .selectFrom('asset_face')
          .distinctOn(['asset_face.personGroupId', 'asset_face.assetId'])
          .select(['asset_face.id', 'asset_face.personGroupId'])
          .select(
            sql<number>`("boundingBoxX2" - "boundingBoxX1")::float * ("boundingBoxY2" - "boundingBoxY1")
              / GREATEST("imageWidth"::float * "imageHeight", 1)`.as('area'),
          )
          .where('asset_face.personGroupId', '=', anyUuid(groupIds))
          .where(reviewable(ownerId))
          .orderBy('asset_face.personGroupId')
          .orderBy('asset_face.assetId')
          .orderBy('area', 'desc')
          .orderBy('asset_face.id'),
      )
      .with('ranked', (db) =>
        db
          .selectFrom('one_per_photo')
          .select(['one_per_photo.id', 'one_per_photo.personGroupId'])
          .select(
            sql<number>`row_number() OVER (PARTITION BY "personGroupId" ORDER BY "area" DESC, "id")`.as('position'),
          ),
      )
      .selectFrom('ranked')
      .select(['ranked.id', 'ranked.personGroupId'])
      .where('ranked.position', '<=', perGroup)
      .orderBy('ranked.personGroupId')
      .orderBy('ranked.position')
      .execute();
    return faces.map(({ id, personGroupId }) => ({ assetFaceId: id, groupId: personGroupId! }));
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  getFaces(ownerId: string, assetFaceIds: string[]) {
    return this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .leftJoin('asset_face_video_frame', 'asset_face_video_frame.faceId', 'asset_face.id')
      .leftJoin('asset_video_trim', 'asset_video_trim.assetId', 'asset_face.assetId')
      .select([
        'asset_face.id as assetFaceId',
        'asset_face.assetId',
        'asset_face.imageWidth',
        'asset_face.imageHeight',
        'asset_face.boundingBoxX1',
        'asset_face.boundingBoxX2',
        'asset_face.boundingBoxY1',
        'asset_face.boundingBoxY2',
        'asset.fileCreatedAt',
        'asset_face_video_frame.timeSeconds as frameTimeSeconds',
        'asset_video_trim.startTime as trimStart',
        'asset_video_trim.endTime as trimEnd',
      ])
      .where('asset_face.id', '=', anyUuid(assetFaceIds))
      .where(reviewable(ownerId))
      .execute();
  }

  /**
  Every live face of a group on the owner's own photos: a decision about the group is one about all of them. A space
  editor's group may also hold faces on another member's photos, whose verdicts are not the caller's to write
  (FaceSuggestionService.rejectFaceSuggestion).
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getFaceIds(ownerId: string, groupId: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('asset_face')
      .select('asset_face.id')
      .where('asset_face.personGroupId', '=', groupId)
      .where('asset_face.ownerId', '=', ownerId)
      .where('asset_face.deletedAt', 'is', null)
      .execute();
    return rows.map(({ id }) => id);
  }

  /** An own face that belongs to nobody yet; undefined once it is on a person or gone. */
  @GenerateSql({ params: [DummyValue.UUID] })
  getUnassignedFace(assetFaceId: string) {
    return this.db
      .selectFrom('asset_face')
      .select('asset_face.id')
      .where('asset_face.id', '=', assetFaceId)
      .where('asset_face.personGroupId', 'is', null)
      .where('asset_face.deletedAt', 'is', null)
      .executeTakeFirst();
  }
}
