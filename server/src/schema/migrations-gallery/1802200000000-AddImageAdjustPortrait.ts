import { Kysely, sql } from 'kysely';

// The editor's Portrait tools: a blur and a light by the depth map of the photo as it was taken.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`
    ALTER TABLE "asset_image_adjust"
      ADD COLUMN "blur" double precision NOT NULL DEFAULT 0,
      ADD COLUMN "backdrop" double precision NOT NULL DEFAULT 0,
      ADD COLUMN "focus" double precision NOT NULL DEFAULT 0,
      ADD COLUMN "light" text NOT NULL DEFAULT 'natural',
      ADD COLUMN "lightStrength" double precision NOT NULL DEFAULT 0,
      ADD COLUMN "lightX" double precision NOT NULL DEFAULT 0.5,
      ADD COLUMN "lightY" double precision NOT NULL DEFAULT 0.5,
      ADD COLUMN "lightSize" double precision NOT NULL DEFAULT 0.25;
  `.execute(db);
  await sql`
    CREATE TABLE "asset_image_depth" (
      "assetId" uuid NOT NULL,
      "depth" bytea NOT NULL,
      CONSTRAINT "asset_image_depth_pkey" PRIMARY KEY ("assetId"),
      CONSTRAINT "asset_image_depth_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES "asset" ("id") ON UPDATE CASCADE ON DELETE CASCADE
    );
  `.execute(db);
}

const others = sql.raw(
  [
    'exposure',
    'contrast',
    'saturation',
    'highlights',
    'shadows',
    'warmth',
    'tint',
    'vibrance',
    'fade',
    'vignette',
    'straighten',
  ]
    .map((name) => `a."${name}" <> 0`)
    .join(' OR ') + ' OR a."invert"',
);
const portrait = sql.raw(`(a."blur" <> 0 OR a."backdrop" <> 0 OR (a."light" <> 'natural' AND a."lightStrength" <> 0))`);

// Gallery before this migration draws no blur or light and has no place to keep one. The edited files have it already:
// drop them and clear the thumbhash, so the missing-thumbnails job draws them again from what is left. A photo with
// nothing left is no longer edited. The depth maps can be made again.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`
    DELETE FROM "asset_file"
     WHERE "isEdited"
       AND "assetId" IN (SELECT a."assetId" FROM "asset_image_adjust" a WHERE ${portrait});
  `.execute(db);
  await sql`
    UPDATE "asset"
       SET "thumbhash" = NULL,
           "isEdited" = EXISTS (SELECT FROM "asset_edit" e WHERE e."assetId" = "asset"."id") OR ${others}
      FROM "asset_image_adjust" a
     WHERE a."assetId" = "asset"."id" AND ${portrait};
  `.execute(db);
  await sql`DELETE FROM "asset_image_adjust" a WHERE NOT (${others});`.execute(db);
  await sql`
    ALTER TABLE "asset_image_adjust"
      DROP COLUMN "blur",
      DROP COLUMN "backdrop",
      DROP COLUMN "focus",
      DROP COLUMN "light",
      DROP COLUMN "lightStrength",
      DROP COLUMN "lightX",
      DROP COLUMN "lightY",
      DROP COLUMN "lightSize";
  `.execute(db);
  await sql`DROP TABLE "asset_image_depth";`.execute(db);
}
