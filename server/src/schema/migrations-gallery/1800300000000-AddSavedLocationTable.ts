import { Kysely, sql } from 'kysely';

export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE IF NOT EXISTS "saved_location" (
    "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
    "userId" uuid NOT NULL,
    "name" character varying NOT NULL,
    "label" character varying NOT NULL,
    "description" text,
    "latitude" double precision NOT NULL,
    "longitude" double precision NOT NULL,
    "isFavorite" boolean NOT NULL DEFAULT false,
    "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
    "updatedAt" timestamp with time zone NOT NULL DEFAULT now(),
    "updateId" uuid NOT NULL DEFAULT immich_uuid_v7(),
    "icon" text,
    "radius" integer NOT NULL DEFAULT 50,
    CONSTRAINT "saved_location_pkey" PRIMARY KEY ("id"),
    CONSTRAINT "saved_location_userId_fkey" FOREIGN KEY ("userId")
      REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE
  );`.execute(db);

  await sql`ALTER TABLE "saved_location" ADD COLUMN IF NOT EXISTS "icon" text;`.execute(db);
  await sql`ALTER TABLE "saved_location" ADD COLUMN IF NOT EXISTS "radius" integer NOT NULL DEFAULT 50;`.execute(db);

  await sql`CREATE INDEX IF NOT EXISTS "saved_location_userId_idx" ON "saved_location" ("userId");`.execute(db);
  await sql`CREATE INDEX IF NOT EXISTS "saved_location_updateId_idx" ON "saved_location" ("updateId");`.execute(db);
  await sql`CREATE INDEX IF NOT EXISTS "IDX_saved_location_gist_earthcoord" ON "saved_location" USING gist (ll_to_earth_public("latitude", "longitude"));`.execute(db);

  await sql`
    DO $$
    BEGIN
      IF NOT EXISTS (
        SELECT 1 FROM pg_trigger WHERE tgname = 'saved_location_updatedAt'
      ) THEN
        CREATE TRIGGER "saved_location_updatedAt"
        BEFORE UPDATE ON "saved_location"
        FOR EACH ROW EXECUTE FUNCTION updated_at();
      END IF;
    END $$;
  `.execute(db);
}

export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE IF EXISTS "saved_location";`.execute(db);
}
