import { Kysely, sql } from 'kysely';

// The pictures people upload to use as stickers, and the copies of them that a drawing keeps.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`
    CREATE TABLE "user_sticker" (
      "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
      "ownerId" uuid NOT NULL,
      "picture" bytea NOT NULL,
      "checksum" bytea NOT NULL,
      "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
      CONSTRAINT "user_sticker_ownerId_checksum_uq" UNIQUE ("ownerId", "checksum"),
      CONSTRAINT "user_sticker_pkey" PRIMARY KEY ("id"),
      CONSTRAINT "user_sticker_ownerId_fkey" FOREIGN KEY ("ownerId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE
    );
  `.execute(db);
  await sql`ALTER TABLE "asset_markup" ADD "pictures" jsonb;`.execute(db);
}

// Markup before this migration cannot read a lens or an uploaded sticker, so those marks go. The rest of a drawing
// stays, in its marks and in its picture. A photo with nothing else drawn on it loses the drawing: its edited files are
// dropped and its thumbhash is cleared, so the missing-thumbnails job draws them again from what is left.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`
    UPDATE "asset_markup"
       SET "marks" = (
         SELECT coalesce(jsonb_agg(mark ORDER BY position), '[]'::jsonb)
           FROM jsonb_array_elements("marks") WITH ORDINALITY AS each(mark, position)
          WHERE mark->>'kind' NOT IN ('lens', 'picture')
       )
     WHERE "marks" @> '[{"kind": "lens"}]' OR "marks" @> '[{"kind": "picture"}]';
  `.execute(db);
  await sql`
    DELETE FROM "asset_file"
     WHERE "isEdited"
       AND "assetId" IN (SELECT "assetId" FROM "asset_markup" WHERE "marks" = '[]'::jsonb);
  `.execute(db);
  await sql`
    UPDATE "asset"
       SET "thumbhash" = NULL,
           "isEdited" = EXISTS (SELECT FROM "asset_edit" e WHERE e."assetId" = "asset"."id")
                     OR EXISTS (SELECT FROM "asset_image_adjust" a WHERE a."assetId" = "asset"."id")
      FROM "asset_markup" m
     WHERE m."assetId" = "asset"."id" AND m."marks" = '[]'::jsonb;
  `.execute(db);
  await sql`DELETE FROM "asset_markup" WHERE "marks" = '[]'::jsonb;`.execute(db);
  await sql`ALTER TABLE "asset_markup" DROP COLUMN "pictures";`.execute(db);
  await sql`DROP TABLE "user_sticker";`.execute(db);
}
