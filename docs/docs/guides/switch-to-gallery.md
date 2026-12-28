import ImmichCompatibility from '../../src/components/immich-compatibility';

# Switching from Immich to Gallery

Gallery runs on your existing Immich database, media and configuration. You change two image names, and on first start Gallery adds its own tables, plus database functions, triggers and indexes. It adds no columns to Immich's tables. Your photos and videos stay where they are.

## Check your Immich version first

Each Gallery release is built on one Immich release. It cannot open a database that a newer Immich has already changed, so right after an Immich release you may have to wait for Gallery to catch up. That usually takes a few days.

<ImmichCompatibility />

Find your Immich version in the Immich web app, or in the image tag of `immich-server` in your `docker-compose.yml` and `.env`. Then pick a Gallery release that opens it:

- If a stable release does, use that one.
- If only a pre-release does, you can wait for the stable release or use the pre-release. Pre-releases are for testing: back up first, and set its exact version.
- If none does, stay on Immich for now. Your version will appear here once Gallery supports it.

From v6.0.0 on, your database image also needs **VectorChord 0.4 or newer**. If its tag in your `docker-compose.yml` contains `vectorchord0.3`, follow the PostgreSQL steps in the [v6.0.0 release notes](https://github.com/open-noodle/gallery/releases/tag/v6.0.0) first, or Gallery does not start.

## If Gallery says it can't open this database yet

You started a Gallery release that is older than your Immich. Gallery noticed before changing anything, and your photos and database are fine. Go back in two steps:

1. Restore the two Immich image names in `docker-compose.yml`, and your old `IMMICH_VERSION` in `.env`.
2. Run `docker compose up -d`.

You do not need to restore a backup. Some older Gallery releases show no page and restart over and over instead, with `migrated by a newer Immich release` in the server log. The way back is the same.

## 1. Back up your database

Take a `pg_dump` before you switch. It is your safety net if anything goes wrong.

```bash
docker exec immich_postgres pg_dump -U postgres -d immich \
  > immich-pre-gallery-$(date +%F).sql
```

Use your own container name, user and database name if they differ. Keep the file outside your install directory.

## 2. Change the images

Set the Gallery version in your `.env` file. Use the exact version you picked from the [table above](#check-your-immich-version-first), for example:

```bash
IMMICH_VERSION=v6.0.1
```

Once Gallery runs, you can change it to the major version, such as `v6`, to get updates within that version.

Change the two image names in your `docker-compose.yml`:

```diff
services:
  immich-server:
-   image: ghcr.io/immich-app/immich-server:${IMMICH_VERSION:-release}
+   image: ghcr.io/open-noodle/gallery-server:${IMMICH_VERSION:-release}

  immich-machine-learning:
-   image: ghcr.io/immich-app/immich-machine-learning:${IMMICH_VERSION:-release}
+   image: ghcr.io/open-noodle/gallery-ml:${IMMICH_VERSION:-release}
```

Keep any hardware acceleration suffix on the machine learning tag, for example `-cuda`.

## 3. Restart

```bash
docker compose pull
docker compose up -d
```

On first start Gallery applies the Immich migrations up to its base, if your database is older, and then its own. It records its own migrations in a separate `gallery_migrations` table and leaves the Immich migration history in `kysely_migrations` as Immich wrote it.

## Switching back

You can try Immich again on the same database, or remove Gallery from it with one command. Both are in [Switching Back to Immich](./switch-back-to-immich.md).
