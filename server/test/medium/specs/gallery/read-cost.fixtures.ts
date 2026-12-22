import { Kysely, sql } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { MemoryType, SharedLinkType } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import {
  SYNC_TYPES,
  SweepContext,
  newSessions,
  newSweepContext,
  streamSync,
} from 'test/medium/specs/gallery/space-read-sweep.fixtures.js';
import { factory } from 'test/small.factory.js';

// The servers the read cost gate measures: viewers whose photos stay the same while the rest of the server grows.

const YEARS = 14.5;
/** Photos of a library, the viewer's and the others' alike. */
const LIBRARY_ASSETS = 1000;
/** Two years back, as in the Space sweep: every library has photos in it. */
export const taken = new Date(Date.now() - 2 * 365 * 86_400_000).toISOString();
export const MONTH = `${taken.slice(0, 7)}-01`;
export const DAY = taken.slice(0, 10);

export type Library = {
  userId: string;
  /** Photos on the timeline; the first ones show the first person. */
  assetIds: string[];
  personIds: string[];
  tagId: string;
  albumId: string;
  memoryId: string;
  stackId: string;
};

/** A user with photos and what comes with them: exif, text, people, tags, albums, stacks, memories, notifications. */
export const newLibrary = async (ctx: SweepContext, name: string, assets: number): Promise<Library> => {
  const db = ctx.database;
  const { user } = await ctx.newUser();
  const owned = sql`(
    SELECT id, visibility, row_number() OVER (ORDER BY checksum) AS n FROM asset WHERE "ownerId" = ${user.id}::uuid
  )`;

  // As in the Space sweep: 8 in 100 are the video half of a live photo, 3 archived and 1 locked. 1 in 100 is in the trash.
  await sql`
    INSERT INTO asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime", checksum,
      "checksumAlgorithm", "originalFileName", visibility, "deletedAt", status, width, height)
    SELECT ${user.id}::uuid, CASE WHEN i % 10 = 0 OR i % 100 < 8 THEN 'VIDEO' ELSE 'IMAGE' END,
      '/' || ${name}::text || '/' || i / 100 || '/' || i || '.jpg', taken, taken, taken,
      decode(md5(${name}::text || i), 'hex'), 'sha1', 'IMG_' || i || '.jpg',
      (CASE WHEN i % 100 < 8 THEN 'hidden' WHEN i % 100 < 11 THEN 'archive' WHEN i % 100 = 99 THEN 'locked'
        ELSE 'timeline' END)::asset_visibility_enum,
      CASE WHEN i % 100 = 50 THEN now() END,
      (CASE WHEN i % 100 = 50 THEN 'trashed' ELSE 'active' END)::assets_status_enum,
      CASE WHEN i % 50 = 0 THEN 1200 WHEN i % 3 = 0 THEN 225 ELSE 400 END, 300
    FROM (
      SELECT i, now() - i * ${YEARS / assets}::float8 * interval '365 days' AS taken
      FROM generate_series(1, ${assets}::int) AS i
    ) AS series
  `.execute(db);
  await sql`
    INSERT INTO asset_exif ("assetId", country, state, city, make, model, "lensModel", latitude, longitude, rating,
      "fileSizeInByte", description)
    SELECT id, 'country ' || n % 20, 'state ' || n % 100, 'city ' || n % 400, 'make ' || n % 10, 'model ' || n % 50,
      'lens ' || n % 30, n % 80, n % 170, n % 5 + 1, 1000 + n, CASE WHEN n % 40 = 0 THEN 'a day at the beach' ELSE '' END
    FROM ${owned} AS numbered
  `.execute(db);
  await sql`
    INSERT INTO asset_ocr ("assetId", x1, y1, x2, y2, x3, y3, x4, y4, "boxScore", "textScore", text)
    SELECT id, 0, 0, 1, 0, 1, 1, 0, 1, 0.9, 0.9, 'receipt ' || n FROM ${owned} AS numbered WHERE n % 10 = 0
  `.execute(db);
  await sql`
    INSERT INTO ocr_search ("assetId", text) SELECT id, 'receipt ' || n FROM ${owned} AS numbered WHERE n % 10 = 0
    ON CONFLICT DO NOTHING
  `.execute(db);
  await sql`
    INSERT INTO asset_favorite ("userId", "assetId") SELECT ${user.id}::uuid, id FROM ${owned} AS numbered WHERE n % 50 = 0
    ON CONFLICT DO NOTHING
  `.execute(db);
  await sql`
    UPDATE asset SET "duplicateId" = md5(${name}::text || numbered.n / 2)::uuid
    FROM ${owned} AS numbered WHERE numbered.id = asset.id AND numbered.n BETWEEN 100 AND 160
  `.execute(db);

  // 30 people, each with an identity, on every third photo.
  const { rows: identities } = await sql<{ id: string }>`
    INSERT INTO face_identity SELECT FROM generate_series(1, 30) RETURNING id
  `.execute(db);
  const personIds: string[] = [];
  for (const [index, identity] of identities.entries()) {
    const { person } = await ctx.newPerson({ ownerId: user.id, name: `Person ${index}` });
    personIds.push(person.personGroupId);
    await sql`
      INSERT INTO person_identity ("personGroupId", "ownerId", "identityId")
      VALUES (${person.personGroupId}::uuid, ${user.id}::uuid, ${identity.id}::uuid)
      ON CONFLICT ("personGroupId") DO UPDATE SET "identityId" = excluded."identityId"
    `.execute(db);
  }
  // The second face, on every ninth photo, makes pairs of people who share photos.
  await sql`
    INSERT INTO asset_face ("assetId", "personGroupId")
    SELECT id, (${sql.val(personIds)}::uuid[])[n / 3 % 30 + 1] FROM ${owned} AS numbered WHERE n % 3 = 0
    UNION ALL
    SELECT id, (${sql.val(personIds)}::uuid[])[(n / 3 + 1) % 30 + 1] FROM ${owned} AS numbered WHERE n % 9 = 0
  `.execute(db);
  await sql`
    INSERT INTO face_identity_face ("assetFaceId", "identityId")
    SELECT asset_face.id, person_identity."identityId"
    FROM asset_face INNER JOIN person_identity USING ("personGroupId")
    WHERE person_identity."ownerId" = ${user.id}::uuid
    ON CONFLICT DO NOTHING
  `.execute(db);

  let tagId = '';
  for (let n = 0; n < 10; n++) {
    const { tag } = await ctx.newTag({ userId: user.id, value: `tag ${n}` });
    await sql`
      INSERT INTO tag_asset ("tagId", "assetId") SELECT ${tag.id}::uuid, id FROM ${owned} AS numbered WHERE n % 20 = ${n}::int
    `.execute(db);
    tagId = tag.id;
  }

  // Albums of a tenth of the library each, with a comment on every tenth photo.
  let albumId = '';
  for (let n = 0; n < 8; n++) {
    const { album } = await ctx.newAlbum({ ownerId: user.id, albumName: `${name} ${n}` });
    await sql`
      INSERT INTO album_asset ("albumId", "assetId")
      SELECT ${album.id}::uuid, id FROM ${owned} AS numbered
      WHERE n / 7 % 10 = ${n}::int AND visibility IN ('timeline', 'archive')
    `.execute(db);
    await sql`
      INSERT INTO activity ("albumId", "userId", "assetId", comment, "isLiked")
      SELECT ${album.id}::uuid, ${user.id}::uuid, numbered.id, 'Nice', false
      FROM ${owned} AS numbered INNER JOIN album_asset ON album_asset."assetId" = numbered.id
      WHERE album_asset."albumId" = ${album.id}::uuid AND n % 10 = 0
    `.execute(db);
    albumId = album.id;
  }

  const { rows: visible } = await sql<{ id: string }>`
    SELECT id FROM ${owned} AS numbered INNER JOIN asset USING (id)
    WHERE asset.visibility = 'timeline' AND asset."deletedAt" IS NULL
    ORDER BY EXISTS (
      SELECT FROM asset_face WHERE "assetId" = id AND "personGroupId" = ${personIds[0]}::uuid
    ) DESC, n LIMIT 1000
  `.execute(db);
  const assetIds = visible.map(({ id }) => id);

  const spare = assetIds.slice(-60);
  const { stack } = await ctx.newStack({ ownerId: user.id }, spare.slice(0, 3));
  for (let n = 3; n + 3 <= spare.length; n += 3) {
    await ctx.newStack({ ownerId: user.id }, spare.slice(n, n + 3));
  }

  let memoryId = '';
  for (let n = 0; n < 10; n++) {
    const { memory } = await ctx.newMemory({
      ownerId: user.id,
      type: MemoryType.OnThisDay,
      data: { year: 2015 + n },
      memoryAt: new Date(),
    });
    await sql`
      INSERT INTO memory_asset ("memoriesId", "assetId")
      SELECT ${memory.id}::uuid, unnest(${sql.val(assetIds.slice(n * 10, n * 10 + 10))}::uuid[])
    `.execute(db);
    memoryId = memory.id!;
  }
  await sql`
    INSERT INTO notification ("userId", title) SELECT ${user.id}::uuid, 'Notification ' || i
    FROM generate_series(1, ${Math.ceil(assets / 100)}::int) AS i
  `.execute(db);

  return { userId: user.id, assetIds, personIds, tagId, albumId, memoryId, stackId: stack.id! };
};

export type LibraryWorld = {
  /** Someone with a library of their own, and no partner, shared album or Space. */
  personal: Viewer & { library: Library };
  /** Someone with a small library, who has another user's photos on their timeline. */
  partner: Viewer & { library: Library; shared: Library };
  /** Someone with a small library, who is in an album of another user. */
  album: Viewer & { shared: Library };
  /** Visitors without an account, on a link to that album and on one to 100 photos. */
  link: { albumAuth: AuthDto; photosAuth: AuthDto; shared: Library; photoIds: string[] };
};
type Viewer = { auth: AuthDto; newSession: AuthDto; syncedSession: AuthDto };

/** The viewers without a Space, on a server of about `assets` photos. */
export const seedLibraries = async (db: Kysely<DB>, assets: number): Promise<LibraryWorld> => {
  const ctx = newSweepContext(db);
  const sync = new SyncTestContext(db);
  const viewer = async (library: Library): Promise<Viewer> => newSessions(sync, library.userId);

  const personal = await newLibrary(ctx, 'personal', LIBRARY_ASSETS);
  const sharing = await newLibrary(ctx, 'sharing', LIBRARY_ASSETS);
  const partner = await newLibrary(ctx, 'partner', 300);
  const member = await newLibrary(ctx, 'member', 300);
  await addOthers(db, 'others', assets - 2 * LIBRARY_ASSETS - 600);

  await ctx.newPartner({ sharedById: sharing.userId, sharedWithId: partner.userId });
  await ctx.newAlbumUser({ albumId: sharing.albumId, userId: member.userId });
  const { sharedLink: albumLink } = await ctx.newSharedLink({
    userId: sharing.userId,
    type: SharedLinkType.Album,
    albumId: sharing.albumId,
  });
  const photoIds = sharing.assetIds.slice(0, 100);
  const { sharedLink: photosLink } = await ctx.newSharedLink({
    userId: sharing.userId,
    type: SharedLinkType.Individual,
    assetIds: photoIds,
  });
  await sql`ANALYZE`.execute(db);

  const world: LibraryWorld = {
    personal: { ...(await viewer(personal)), library: personal },
    partner: { ...(await viewer(partner)), library: partner, shared: sharing },
    album: { ...(await viewer(member)), shared: sharing },
    link: {
      albumAuth: factory.auth({
        user: { id: sharing.userId },
        sharedLink: { id: albumLink.id, albumId: sharing.albumId },
      }),
      photosAuth: factory.auth({ user: { id: sharing.userId }, sharedLink: { id: photosLink.id } }),
      shared: sharing,
      photoIds,
    },
  };
  for (const { syncedSession } of [world.personal, world.partner, world.album]) {
    await sync.sut.setAcks(syncedSession, { acks: await streamSync(sync, syncedSession, SYNC_TYPES, true) });
  }
  return world;
};

/**
Adds users nobody here shares with: nothing a viewer reads may depend on their photos. Their libraries are as large as
the ones already there, because Postgres plans a cached statement for the average library: one huge library would change
the plans of everyone else's, and hide what grows by itself.
*/
export const addOthers = async (db: Kysely<DB>, name: string, assets: number) => {
  const users = Math.max(Math.round(assets / LIBRARY_ASSETS), 1);
  await Promise.all(
    Array.from({ length: users }, (_, n) =>
      newLibrary(newSweepContext(db), `${name} ${n}`, Math.round(assets / users)),
    ),
  );
};
