import { Kysely, sql } from 'kysely';

// The crop tool's straightening: degrees, applied to the original before its crop.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`ALTER TABLE "asset_image_adjust" ADD COLUMN "straighten" double precision NOT NULL DEFAULT 0;`.execute(db);
}

const others = sql.raw(
  ['exposure', 'contrast', 'saturation', 'highlights', 'shadows', 'warmth', 'tint', 'vibrance', 'fade', 'vignette']
    .map((name) => `a."${name}" <> 0`)
    .join(' OR ') + ' OR a."invert"',
);

// Gallery before this migration cannot turn a photo by less than a quarter, so the angle is not moved back. The edited
// files are straightened already: drop them and clear the thumbhash, so the missing-thumbnails job draws them again
// from what is left. A photo with nothing left is no longer edited.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`
    DELETE FROM "asset_file"
     WHERE "isEdited"
       AND "assetId" IN (SELECT "assetId" FROM "asset_image_adjust" WHERE "straighten" <> 0);
  `.execute(db);
  await sql`
    UPDATE "asset"
       SET "thumbhash" = NULL,
           "isEdited" = EXISTS (SELECT FROM "asset_edit" e WHERE e."assetId" = "asset"."id") OR ${others}
      FROM "asset_image_adjust" a
     WHERE a."assetId" = "asset"."id" AND a."straighten" <> 0;
  `.execute(db);
  await sql`DELETE FROM "asset_image_adjust" a WHERE NOT (${others});`.execute(db);
  await sql`ALTER TABLE "asset_image_adjust" DROP COLUMN "straighten";`.execute(db);
}
