import { Kysely, sql } from 'kysely';

// Tags on albums (specs/2026-12-30-album-tags-design.md): the album twin of Immich's tag_asset.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "album_tag" (
  "tagId" uuid NOT NULL,
  "albumId" uuid NOT NULL,
  CONSTRAINT "album_tag_tagId_fkey" FOREIGN KEY ("tagId") REFERENCES "tag" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "album_tag_albumId_fkey" FOREIGN KEY ("albumId") REFERENCES "album" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "album_tag_pkey" PRIMARY KEY ("tagId", "albumId")
);`.execute(db);
  await sql`CREATE INDEX "album_tag_albumId_idx" ON "album_tag" ("albumId");`.execute(db);
}

// Neither Immich nor an older Gallery can tag an album, so the links have nothing to move back to. The tags stay.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "album_tag";`.execute(db);
}
