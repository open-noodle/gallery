import { Kysely, sql } from 'kysely';

// The editor's looks and the sliders behind them: seven more values beside exposure, contrast, saturation and invert.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`ALTER TABLE "asset_image_adjust"
  ADD COLUMN "highlights" double precision NOT NULL DEFAULT 0,
  ADD COLUMN "shadows" double precision NOT NULL DEFAULT 0,
  ADD COLUMN "warmth" double precision NOT NULL DEFAULT 0,
  ADD COLUMN "tint" double precision NOT NULL DEFAULT 0,
  ADD COLUMN "vibrance" double precision NOT NULL DEFAULT 0,
  ADD COLUMN "fade" double precision NOT NULL DEFAULT 0,
  ADD COLUMN "vignette" double precision NOT NULL DEFAULT 0;`.execute(db);
}

const newer = sql.raw(
  '"highlights" <> 0 OR "shadows" <> 0 OR "warmth" <> 0 OR "tint" <> 0 OR "vibrance" <> 0 OR "fade" <> 0 OR "vignette" <> 0',
);

// Gallery before this migration cannot draw these values, so they are not moved back; the four older ones stay. The
// edited files have the newer ones baked in: drop those files and clear the thumbhash, so the missing-thumbnails job
// draws them again from what is left. A photo with nothing left is no longer edited.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`
    DELETE FROM "asset_file"
     WHERE "isEdited"
       AND "assetId" IN (SELECT "assetId" FROM "asset_image_adjust" WHERE ${newer});
  `.execute(db);
  await sql`
    UPDATE "asset"
       SET "thumbhash" = NULL,
           "isEdited" = EXISTS (SELECT FROM "asset_edit" e WHERE e."assetId" = "asset"."id")
             OR a."exposure" <> 0 OR a."contrast" <> 0 OR a."saturation" <> 0 OR a."invert"
      FROM "asset_image_adjust" a
     WHERE a."assetId" = "asset"."id" AND (${newer});
  `.execute(db);
  await sql`
    DELETE FROM "asset_image_adjust"
     WHERE "exposure" = 0 AND "contrast" = 0 AND "saturation" = 0 AND NOT "invert";
  `.execute(db);
  await sql`ALTER TABLE "asset_image_adjust"
  DROP COLUMN "highlights",
  DROP COLUMN "shadows",
  DROP COLUMN "warmth",
  DROP COLUMN "tint",
  DROP COLUMN "vibrance",
  DROP COLUMN "fade",
  DROP COLUMN "vignette";`.execute(db);
}
