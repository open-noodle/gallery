import { Kysely, sql } from 'kysely';
import { GenericContainer, Wait, type StartedTestContainer } from 'testcontainers';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { DatabaseExtension, VectorIndex } from 'src/enum.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { SearchRepository, type FaceEmbeddingSearch } from 'src/repositories/search.repository.js';
import { DB } from 'src/schema/index.js';
import { getKyselyConfig, vectorIndexQuery } from 'src/utils/database.js';

// The medium harness runs on VectorChord. Gallery also supports plain pgvector, which differs in two ways that matter
// for faces: it has no operator between `vector` and `halfvec`, so an average has to be cast to be compared with a
// stored embedding, and its HNSW index returns at most `hnsw.ef_search` rows. This spec runs the real queries on it.
// It used to run on pgvecto.rs, which had no `avg(vector)`; support for that ended in 3.0.

type Internals = {
  filterFacesResemblingPerson(targetPersonId: string, assetFaceIds: string[]): Promise<string[]>;
  getEmbeddingInconsistentSourceIdentityIds(
    trx: Kysely<DB>,
    targetIdentityId: string,
    sourceIdentityIds: string[],
  ): Promise<string[]>;
};

let container: StartedTestContainer;
let db: Kysely<DB>;
let internals: Internals;

// Deterministic, valid UUIDs (version 4, variant 8) keyed by a small integer.
const uuid = (n: number) => `00000000-0000-4000-8000-${n.toString().padStart(12, '0')}`;
// eslint-disable-next-line unicorn/no-unnecessary-parameters
const vec = (x: number, y: number, z: number) => `[${x},${y},${z}]`;

const insertFace = (faceId: string, embedding: string) =>
  sql`INSERT INTO face_search ("faceId", embedding) VALUES (${faceId}::uuid, ${embedding}::halfvec)`.execute(db);

const insertAssetFace = (id: string, personGroupId: string) =>
  sql`INSERT INTO asset_face (id, "personGroupId", "isVisible") VALUES (${id}::uuid, ${personGroupId}::uuid, true)`.execute(
    db,
  );

/** Faces that were never embedded, as faces imported from photo metadata can be: more than the sample of 200. */
const insertFacesWithoutEmbedding = async (offset: number, personGroupId: string) => {
  const ids = Array.from({ length: 250 }, (_, index) => uuid(offset + index));
  for (const id of ids) {
    await insertAssetFace(id, personGroupId);
  }
  return ids;
};

const linkIdentityFace = (assetFaceId: string, identityId: string) =>
  sql`INSERT INTO face_identity_face ("assetFaceId", "identityId") VALUES (${assetFaceId}::uuid, ${identityId}::uuid)`.execute(
    db,
  );

beforeAll(async () => {
  // The TCP port is only bound by the real server, not the socket-only one of the init phase; then confirm with a query.
  container = await new GenericContainer(
    'docker.io/pgvector/pgvector:pg14@sha256:191aad5c6a538ab0d596b8bc43e15a10f447a4788b274b7f680399ad9c4028d9',
  )
    .withExposedPorts(5432)
    .withEnvironment({ POSTGRES_PASSWORD: 'postgres', POSTGRES_USER: 'postgres', POSTGRES_DB: 'test' })
    .withWaitStrategy(Wait.forListeningPorts())
    .withStartupTimeout(120_000)
    .start();

  const url = `postgres://postgres:postgres@${container.getHost()}:${container.getMappedPort(5432)}/test`;
  db = new Kysely<DB>(getKyselyConfig({ connectionType: 'url', url }));

  for (let attempt = 0; ; attempt++) {
    try {
      await sql`SELECT 1`.execute(db);
      break;
    } catch (error) {
      if (attempt >= 40) {
        throw error;
      }
      await new Promise((resolve) => setTimeout(resolve, 500));
    }
  }

  // Minimal schema: only the columns the queries touch, with the column type and index the server creates on pgvector.
  await sql`CREATE EXTENSION IF NOT EXISTS vector`.execute(db);
  await sql`CREATE TABLE face_search ("faceId" uuid PRIMARY KEY, embedding halfvec(3) NOT NULL)`.execute(db);
  await sql
    .raw(
      vectorIndexQuery({
        vectorExtension: DatabaseExtension.Vector,
        table: 'face_search',
        indexName: VectorIndex.Face,
      }),
    )
    .execute(db);
  await sql`CREATE TABLE asset_face (
    id uuid PRIMARY KEY,
    "assetId" uuid,
    "personGroupId" uuid,
    "deletedAt" timestamptz,
    "isVisible" boolean NOT NULL DEFAULT true,
    "sourceType" text NOT NULL DEFAULT 'machine-learning',
    "imageWidth" integer NOT NULL DEFAULT 1500,
    "imageHeight" integer NOT NULL DEFAULT 1000,
    "boundingBoxX1" integer NOT NULL DEFAULT 0,
    "boundingBoxX2" integer NOT NULL DEFAULT 100
  )`.execute(db);
  await sql`CREATE TABLE face_identity_face ("assetFaceId" uuid PRIMARY KEY, "identityId" uuid, source text)`.execute(
    db,
  );
  await sql`CREATE TABLE "user" (id uuid PRIMARY KEY, "clusterGroupId" uuid)`.execute(db);
  await sql`CREATE TABLE asset (id uuid PRIMARY KEY, "ownerId" uuid, "deletedAt" timestamptz)`.execute(db);

  internals = new FaceIdentityRepository(db) as unknown as Internals;
}, 180_000);

afterAll(async () => {
  await db?.destroy();
  await container?.stop();
});

describe('face-cluster guard centroid SQL on pgvector', () => {
  it('filterFacesResemblingPerson keeps resembling faces and drops the outlier', async () => {
    const person = uuid(100);
    // Target person cluster on the x-axis -> centroid ~[0.95, 0.05, 0].
    for (const [n, e] of [
      [101, vec(1, 0, 0)],
      [102, vec(0.9, 0.1, 0)],
      [103, vec(0.95, 0.05, 0)],
    ] as const) {
      await insertAssetFace(uuid(n), person);
      await insertFace(uuid(n), e);
    }
    // Candidates: one near the cluster, one opposite it.
    const near = uuid(110);
    const far = uuid(111);
    await insertAssetFace(near, uuid(199));
    await insertFace(near, vec(0.9, 0.1, 0));
    await insertAssetFace(far, uuid(198));
    await insertFace(far, vec(-1, 0, 0));

    const result = await internals.filterFacesResemblingPerson(person, [near, far]);

    expect(result).toContain(near);
    expect(result).not.toContain(far);
  });

  it('filterFacesResemblingPerson keeps every candidate when the target has no embedded faces (cannot assess)', async () => {
    const emptyPerson = uuid(300); // a person with no faces -> no centroid to compare against
    const near = uuid(310);
    const far = uuid(311);
    await insertAssetFace(near, uuid(399));
    await insertFace(near, vec(1, 0, 0));
    await insertAssetFace(far, uuid(398));
    await insertFace(far, vec(-1, 0, 0));

    const result = await internals.filterFacesResemblingPerson(emptyPerson, [near, far]);

    expect(result).toEqual(expect.arrayContaining([near, far]));
    expect(result).toHaveLength(2);
  });

  it('filterFacesResemblingPerson keeps a candidate that has no embedding (cannot assess)', async () => {
    const person = uuid(400);
    await insertAssetFace(uuid(401), person);
    await insertFace(uuid(401), vec(1, 0, 0));
    const noEmbedding = uuid(410); // an asset_face row with no face_search row
    await insertAssetFace(noEmbedding, uuid(499));

    const result = await internals.filterFacesResemblingPerson(person, [noEmbedding]);

    expect(result).toEqual([noEmbedding]);
  });

  it('getEmbeddingInconsistentSourceIdentityIds flags only the embedding-distinct source', async () => {
    const target = uuid(200);
    const consistent = uuid(201);
    const inconsistent = uuid(202);

    // Target identity + a consistent source: both on the x-axis (centroid distance ~0).
    await insertFace(uuid(210), vec(1, 0, 0));
    await linkIdentityFace(uuid(210), target);
    await insertFace(uuid(211), vec(0.95, 0.05, 0));
    await linkIdentityFace(uuid(211), consistent);
    // Inconsistent source: opposite axis (centroid distance ~2 > 0.5 threshold).
    await insertFace(uuid(212), vec(-1, 0, 0));
    await linkIdentityFace(uuid(212), inconsistent);

    const result = await internals.getEmbeddingInconsistentSourceIdentityIds(db, target, [consistent, inconsistent]);

    expect(result).toContain(inconsistent);
    expect(result).not.toContain(consistent);
  });

  it('filterFacesResemblingPerson averages the embedded faces of a person with many that have none', async () => {
    const person = uuid(1000);
    await insertFacesWithoutEmbedding(1001, person);
    await insertAssetFace(uuid(1300), person);
    await insertFace(uuid(1300), vec(1, 0, 0));
    const far = uuid(1310);
    await insertAssetFace(far, uuid(1399));
    await insertFace(far, vec(-1, 0, 0));

    await expect(internals.filterFacesResemblingPerson(person, [far])).resolves.toEqual([]);
  });

  it('getEmbeddingInconsistentSourceIdentityIds averages the embedded faces on both sides', async () => {
    const target = uuid(2000);
    const source = uuid(2001);
    for (const [offset, identity, embedding] of [
      [2100, target, vec(1, 0, 0)],
      [2500, source, vec(-1, 0, 0)],
    ] as const) {
      for (const id of await insertFacesWithoutEmbedding(offset, uuid(2099))) {
        await linkIdentityFace(id, identity);
      }
      await insertFace(uuid(offset + 300), embedding);
      await linkIdentityFace(uuid(offset + 300), identity);
    }

    await expect(internals.getEmbeddingInconsistentSourceIdentityIds(db, target, [source])).resolves.toEqual([source]);
  });

  it('getPersonsNearFace compares with the embedded faces of each person', async () => {
    const [near, far, unknown] = [uuid(3000), uuid(3001), uuid(3002)];
    await insertFacesWithoutEmbedding(3100, far);
    await insertAssetFace(uuid(3400), far);
    await insertFace(uuid(3400), vec(-1, 0, 0));
    await insertAssetFace(uuid(3401), near);
    await insertFace(uuid(3401), vec(0.9, 0.1, 0));
    await insertAssetFace(uuid(3402), unknown);
    const face = uuid(3403);
    await insertFace(face, vec(1, 0, 0));

    await expect(new FaceIdentityRepository(db).getPersonsNearFace(face, [far, near, unknown], 0.5)).resolves.toEqual(
      new Set([near, unknown]),
    );
  });
});

describe('SearchRepository.searchFaces on pgvector', () => {
  const clusterGroupId = uuid(4000);

  beforeAll(async () => {
    const [user, asset] = [uuid(4001), uuid(4002)];
    await sql`INSERT INTO "user" (id, "clusterGroupId") VALUES (${user}::uuid, ${clusterGroupId}::uuid)`.execute(db);
    await sql`INSERT INTO asset (id, "ownerId") VALUES (${asset}::uuid, ${user}::uuid)`.execute(db);
    // The faces of the tests above belong to no asset. The search would find and then drop them.
    await sql`TRUNCATE face_search, asset_face`.execute(db);
    for (let index = 0; index < 300; index++) {
      const angle = index / 300;
      await sql`INSERT INTO asset_face (id, "assetId") VALUES (${uuid(5000 + index)}::uuid, ${asset}::uuid)`.execute(
        db,
      );
      await insertFace(uuid(5000 + index), vec(Math.cos(angle), Math.sin(angle), 0));
    }
    await sql`ANALYZE`.execute(db);
  });

  const search = (options: Pick<FaceEmbeddingSearch, 'numResults' | 'minFaceSize'>) =>
    // On this few rows Postgres would sort the table instead of using the index, as it does on a real library.
    db.connection().execute(async (connection) => {
      await sql`SET enable_seqscan = off`.execute(connection);
      await sql`SET enable_sort = off`.execute(connection);
      return new SearchRepository(connection).searchFaces({
        clusterGroupId,
        embedding: vec(1, 0, 0),
        maxDistance: 2,
        ...options,
      });
    });

  it.each([3, 40, 100])('returns %i faces when asked for them', async (numResults) => {
    await expect(search({ numResults })).resolves.toHaveLength(numResults);
  });

  it.each([3, 100])('finds %i normal faces behind a crowd of small ones', async (numResults) => {
    // The 200 nearest faces are 20 px wide, the 100 after them 100 px.
    await sql`UPDATE asset_face SET "boundingBoxX2" = 20 WHERE id < ${uuid(5200)}::uuid`.execute(db);

    const matches = await search({ numResults, minFaceSize: { width: 60, previewSize: 1000 } });

    expect(matches.map(({ id }) => id)).toEqual(Array.from({ length: numResults }, (_, index) => uuid(5200 + index)));
  });
});
