import { Kysely, sql } from 'kysely';

// Mobile notifications (specs/2026-12-14-mobile-notifications-design.md, "Server storage"): the phones that check in,
// each user's settings that differ from a kind's default, and where each producer left off per user.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "notification_device" (
  "sessionId" uuid NOT NULL,
  "platform" character varying NOT NULL,
  "permission" character varying NOT NULL,
  "registeredAt" timestamp with time zone NOT NULL DEFAULT now(),
  "lastSeenAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "notification_device_sessionId_fkey" FOREIGN KEY ("sessionId") REFERENCES "session" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "notification_device_pkey" PRIMARY KEY ("sessionId")
);`.execute(db);
  await sql`CREATE TABLE "notification_preference" (
  "userId" uuid NOT NULL,
  "kind" character varying NOT NULL,
  "value" character varying NOT NULL,
  "updatedAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "notification_preference_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "notification_preference_pkey" PRIMARY KEY ("userId", "kind")
);`.execute(db);
  await sql`CREATE TABLE "notification_state" (
  "userId" uuid NOT NULL,
  "kind" character varying NOT NULL,
  "watermark" timestamp with time zone,
  "data" jsonb,
  CONSTRAINT "notification_state_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "notification_state_pkey" PRIMARY KEY ("userId", "kind")
);`.execute(db);
}

// Neither Immich nor an older Gallery has anywhere to keep these: an older Gallery sends no notifications, so the
// devices, settings and producer state go.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "notification_state";`.execute(db);
  await sql`DROP TABLE "notification_preference";`.execute(db);
  await sql`DROP TABLE "notification_device";`.execute(db);
}
