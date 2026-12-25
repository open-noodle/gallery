import { Kysely, sql } from 'kysely';

// #1472 (specs/2026-11-22-cross-account-identity-joins-design.md, section 4). 1801400000000 left every birthday, and
// some names, without an author, so the metadata backfill cleared their copies in other spaces.
//
// 1. Find the author. An edit stores the time the value was set and then logs a person_update by the same member, so
//    the entry written at that moment names them. With two members in that window, or a deleted one, nobody is named.
// 2. Settle the copies nobody can be asked about: each becomes a value of its own space, without an author, so it stays
//    where members already see it and never spreads. That is a copy of a typed value whose author is unknown, or a copy
//    with no original left. A value that matches an account's own person is never settled.
//
// The server runs one full backfill after this, which brings back copies already cleared.
export async function up(db: Kysely<any>): Promise<void> {
  for (const field of ['name', 'birthDate'] as const) {
    const source = sql.ref(`${field}Source`);
    const setAt = sql.ref(`${field}SourceUpdatedAt`);
    const profileType = sql.ref(`${field}SourceProfileType`);
    const profileId = sql.ref(`${field}SourceProfileId`);
    const author = sql.ref(`${field}SetById`);
    // Copies were stored trimmed; typed values were not. An empty name and a missing birthday both read as null.
    const valueOf = (table: string) =>
      field === 'name' ? sql`nullif(btrim(${sql.ref(`${table}.name`)}), '')` : sql`${sql.ref(`${table}.birthDate`)}`;

    await sql`
      UPDATE "shared_space_person" AS person
      SET ${author} = edit."userId"
      FROM (
        SELECT candidate."id", min(activity."userId"::text)::uuid AS "userId"
        FROM "shared_space_person" AS candidate
        INNER JOIN "shared_space_activity" AS activity
          ON activity."spaceId" = candidate."spaceId"
          AND activity."type" = 'person_update'
          AND activity."data"->>'personId' = candidate."id"::text
          AND activity."createdAt" BETWEEN candidate.${setAt} - interval '5 seconds'
            AND candidate.${setAt} + interval '1 minute'
        WHERE candidate.${source} = 'manual'
          AND candidate.${author} IS NULL
        GROUP BY candidate."id"
        HAVING count(DISTINCT coalesce(activity."userId"::text, '')) = 1
          AND count(activity."userId") > 0
      ) AS edit
      WHERE person."id" = edit."id"
    `.execute(db);

    // Nothing else can explain the copy: no space holds a typed value (or one someone emptied), no account outside this
    // space has a person here, no member's own person has a value to lend, and, for a name, nobody set a personal alias.
    const originalGone = sql`(
      NOT EXISTS (
        SELECT 1 FROM "shared_space_person" AS original
        WHERE original."identityId" = person."identityId"
          AND original.${source} = 'manual'
      )
      AND NOT EXISTS (
        SELECT 1 FROM "person_identity" AS link
        INNER JOIN "person" AS own ON own."personGroupId" = link."personGroupId"
        LEFT JOIN "shared_space_member" AS member
          ON member."userId" = own."ownerId"
          AND member."spaceId" = person."spaceId"
          AND member."sharePersonMetadata" = true
        WHERE link."identityId" = person."identityId"
          AND (member."userId" IS NULL OR ${valueOf('own')} IS NOT NULL)
      )
      ${
        field === 'name'
          ? sql`AND NOT EXISTS (
              SELECT 1 FROM "shared_space_person_alias" AS alias
              INNER JOIN "shared_space_person" AS aliased ON aliased."id" = alias."personId"
              WHERE aliased."identityId" = person."identityId"
            )`
          : sql``
      }
    )`;

    // The time is dropped with the source: it is when the copy was made, not when anyone typed it. Its absence also marks
    // a settled value, so running this twice does not take one for an original.
    await sql`
      UPDATE "shared_space_person" AS person
      SET ${source} = 'manual', ${profileId} = person."id", ${setAt} = NULL
      WHERE person.${source} = 'inherited'
        AND person.${profileType} = 'space-person'
        AND person."identityId" IS NOT NULL
        AND ${valueOf('person')} IS NOT NULL
        AND (
          EXISTS (
            SELECT 1 FROM "shared_space_person" AS original
            WHERE original."identityId" = person."identityId"
              AND original.${source} = 'manual'
              AND original.${author} IS NULL
              AND original.${setAt} IS NOT NULL
              AND ${valueOf('original')} = ${valueOf('person')}
          )
          OR ${originalGone}
        )
        AND NOT EXISTS (
          SELECT 1 FROM "shared_space_person" AS original
          INNER JOIN "shared_space_member" AS member
            ON member."userId" = original.${author}
            AND member."spaceId" = person."spaceId"
            AND member."sharePersonMetadata" = true
          WHERE original."identityId" = person."identityId"
            AND original.${source} = 'manual'
            AND ${valueOf('original')} = ${valueOf('person')}
        )
        AND NOT EXISTS (
          SELECT 1 FROM "shared_space_person" AS sibling
          WHERE sibling."identityId" = person."identityId"
            AND sibling.${source} = 'inherited'
            AND sibling.${profileType} = 'user-person'
            AND ${valueOf('sibling')} = ${valueOf('person')}
        )
        AND NOT EXISTS (
          SELECT 1 FROM "person_identity" AS link
          INNER JOIN "person" AS own ON own."personGroupId" = link."personGroupId"
          WHERE link."identityId" = person."identityId"
            AND ${valueOf('own')} = ${valueOf('person')}
        )
    `.execute(db);
  }
}

// No values to move back: the authors sit in columns 1801400000000 owns, and a settled copy is a value an older build
// reads. Dropping the marker makes a later upgrade run the backfill again.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DELETE FROM "system_metadata" WHERE "key" = 'space-person-metadata-restore-state'`.execute(db);
}
