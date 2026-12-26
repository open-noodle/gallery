import { Kysely, sql } from 'kysely';

// The editor's Markup tools: what is drawn on a photo, and the client's pictures of it.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`
    CREATE TABLE "asset_markup" (
      "assetId" uuid NOT NULL,
      "marks" jsonb NOT NULL,
      "highlight" bytea,
      "ink" bytea,
      CONSTRAINT "asset_markup_pkey" PRIMARY KEY ("assetId"),
      CONSTRAINT "asset_markup_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES "asset" ("id") ON UPDATE CASCADE ON DELETE CASCADE
    );
  `.execute(db);
}

// Gallery before this migration draws nothing on a photo and has no place to keep a drawing. The edited files have it
// already: drop them and clear the thumbhash, so the missing-thumbnails job draws them again from what is left. A photo
// with nothing left is no longer edited.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`
    DELETE FROM "asset_file"
     WHERE "isEdited"
       AND "assetId" IN (SELECT "assetId" FROM "asset_markup");
  `.execute(db);
  await sql`
    UPDATE "asset"
       SET "thumbhash" = NULL,
           "isEdited" = EXISTS (SELECT FROM "asset_edit" e WHERE e."assetId" = "asset"."id")
                     OR EXISTS (SELECT FROM "asset_image_adjust" a WHERE a."assetId" = "asset"."id")
      FROM "asset_markup" m
     WHERE m."assetId" = "asset"."id";
  `.execute(db);
  await sql`DROP TABLE "asset_markup";`.execute(db);
}
