# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project overview

Gallery is a community fork of [Immich](https://github.com/immich-app/immich), a self-hosted photo and video management solution. The fork is currently based on **Immich v4.0.1** and takes each new release as a merge commit (`make upstream-merge`, see `docs/docs/developer/upstream-rebase-process.md`). Source package names are still `immich` / `immich-web` so that merge stays clean: only branding, Docker image names, and fork-only code diverge.

Fork-specific features layered on top of upstream include: shared spaces, smart search & filters, user groups, S3-compatible storage, auto-classification, video duplicate detection, pet detection, Google Photos import, and video trimming. The image editor (crop, rotate, mirror) and JSON logging (`IMMICH_LOG_FORMAT=json`) are Immich's; Gallery adds batch rotation and video trimming to the editor. The full list is at <https://opennoodle.de/features>.

It's a monorepo managed with **pnpm workspaces** containing:

- **server/**: NestJS 12 backend (TypeScript), package name `immich`
- **web/**: SvelteKit frontend with Svelte 5 (TypeScript), package name `immich-web`
- **gallery-ios/** and **gallery-android/**: the mobile apps (Swift/SwiftUI and Kotlin/Compose), in the stores since v6.0.0; see Native apps below
- **mobile/**: the previous Flutter/Dart app, **deprecated**; see Mobile (Flutter) below
- **native/**: Immich's Rust core, used by the server and the Flutter app, not by the native apps; see Rust core below
- **machine-learning/**: Python FastAPI service (CLIP, facial recognition, OCR, YOLO pet detection via ONNX Runtime)
- **packages/**: `@immich/sdk` (generated TypeScript SDK), `@immich/cli` and the plugin packages
- **open-api/**: OpenAPI spec
- **e2e/**: End-to-end tests (Playwright + Vitest)
- **docs/**: Docusaurus site deployed to `docs.opennoodle.de` (published, user-facing content only)
- **specs/**: Internal design docs, mockups, research, and upstream-sync reports (not published)
- **branding/**: Fork branding assets and the `apply-branding` script that rewrites upstream Immich references before Docker builds
- **deployment/**: Demo, personal, and marketing deploy configs and scripts

## Gallery sits on top of Immich

Gallery is a layer on Immich, not a rewrite of it: fork data lives in fork tables and fork logic in fork files. Keeping it that way is a project objective. Follow these rules; a change that has to break one says why in its PR description and in the design doc below.

1. **Immich's tables keep Immich's meaning.** A fork fact goes in a fork table keyed to Immich ids (`asset_favorite`, `asset_video_trim`, `asset_image_adjust`, `shared_link_space`, `person_identity`, `person_pet`, `asset_face_creator`, `asset_job_status_gallery`). On an upstream table the fork adds only indexes and triggers. The two recorded exceptions are `asset.isFavorite`, which carries Immich's meaning (the owner's favorite), and the `person_personGroupId_key` unique index. List every fork foreign key onto an upstream key in `server/src/schema/gallery-upstream-fks.json`.
2. **Stock Immich keeps working.** Stock Immich apps work against a Gallery server, and a stock Immich server at the base version boots on a Gallery database and serves owners correctly. Never send a stock client data it cannot decode; gate it on `isForkAwareClient` (`src/gallery/utils/gallery-sync.streams.ts`) or the `x-gallery-app` classifier (`src/gallery/utils/client-version.ts`).
3. **Switching back stays safe.** `scripts/revert-to-immich.sql` removes every fork object (tables, functions, triggers, `migration_overrides` rows, the `gallery_migrations` ledger), and a new fork migration's `down()` moves its data back rather than dropping it (older ones do not all do this; see Downgrading below).
4. **Prefer Immich's code.** When Immich already has a feature the fork duplicates, run Immich's and add the narrowest hook Gallery needs, with Immich's behaviour as the default. Search V3 is the model: upstream's builder plus four optional hooks. When two correct options exist, take the one closer to the upstream tag, measured with `git diff --stat refs/upstream/vX.Y.Z -- <file>`. Create that ref with `git fetch https://github.com/immich-app/immich.git refs/tags/vX.Y.Z:refs/upstream/vX.Y.Z`, where `vX.Y.Z` is `upstream.version` in `branding/config.json`.
5. **Upstream files carry hooks, not new logic.** New fork code goes in the namespaces `docs/fork/ownership.yml` declares: `server/src/gallery/`, `web/src/lib/gallery/`, `mobile/lib/gallery/`, `i18n/gallery/` and `server/src/schema/migrations-gallery/`. A new change to an upstream file is a registration line, one spread or extend per DTO, or one call into a fork module. The divergences the design doc lists as kept on purpose (the person files, the timeline filter rules, the older search fields, the generated files) and the inline seams described under Architecture are recorded exceptions: do not grow them, and do not strip them without a design change. A PR that touches upstream files reports whether their diff against the upstream tag grew or shrank.
   Fork admin settings follow the same rule: a policy switch goes in `GalleryServerExtension` / `galleryServerDefaults` (`src/gallery/dtos/config.dto.ts`, next to `server.mergePeopleAcrossOwners`) or another fork schema upstream's `config.dto.ts` already spreads, so it costs no upstream line; its admin UI is a component under `web/src/lib/gallery/` rendered with one line, and indexed in `web/src/lib/gallery/admin-settings-search.svelte.ts`. List its path in `galleryConfigPaths`: the server keeps a copy of those values in the `gallery-settings-copy` row and restores them after a settings save in stock Immich (`specs/2026-12-31-gallery-settings-copy-design.md`), so a migration that renames a setting renames it in both rows.
6. **Gallery versions mix.** Users run an older Gallery app against a newer server and a newer app against an older server, sometimes for weeks. A response field or endpoint is only ever added: never renamed, removed, retyped or made required. A new client reads a field the older server lacks as absent and fails closed (hide the control, deny the action), never as an error. A new sync payload field or entity type reaches only clients that can decode it (rule 2's gates; the `gallerySyncHandlers` note under Mobile). A design doc says what each pairing (old app/new server, new app/old server, stock Immich) sees.
7. **Every authorization decision is covered by an enumerating test.** The two oracles reach only `checkAccess` and the viewer-scoped reads. A gate anywhere else (a space-role check through `requireRole` in `SharedSpaceService`, a role or setting check inside a service) gets a medium matrix that runs the real service over every combination of actor (each role from the enum, non-member, server admin who is not a member), each setting that changes the answer, and each operation. It takes its expectations from a truth table written in the spec, not from the production helper, checks the database afterwards so a denied request leaves no partial write, snapshots the outcome grid, and is mutation-checked once with the gate removed. The model is `test/medium/specs/services/shared-space-hide-timeline-role-matrix.spec.ts`. A change that widens who can do something ships off by default (opt-in through an admin or owner setting) unless its design records why not.
8. **Fork tests go in fork test files.** A test of fork code sits beside it in the fork namespace. A fork test of upstream code goes in a sibling file, never into upstream's spec: `<name>.gallery.spec.ts` (server, web), `server/test/medium/specs/gallery/**`, `mobile/test/gallery/**`, or an ML `test_<feature>.py` listed in `docs/fork/ownership.yml` (`test_pet_detection.py`, `test_metrics.py`). Fork tests still inside upstream specs move out file by file when they next conflict.

**No FUTO Backups code.** Immich bundles FUTO Backups; Gallery removes it, because its packages (`@futo-org/*`) and the `restic-proxy` image are under the Source First License (non-commercial use only, and no hiding of FUTO's payment functions). Drop it again on every Immich update: `server/src/gallery/utils/no-futo-packages.spec.ts` fails when it returns. The API keeps upstream's `rollback` action and `futoBackupsJobId`; the `futo_backups_*` tables and `backups/yucca` files earlier releases created are left alone.

Guards that fail when a rule breaks: the access and RBAC oracles (`server/test/medium/specs/utils/access-oracle.medium.spec.ts`, `rbac-oracle.medium.spec.ts`), the favorite gate (`server/src/utils/favorite-grep-gate.spec.ts`), the FK registry spec (`server/src/schema/gallery-upstream-fks.spec.ts`), the revert spec (`server/src/schema/revert-to-immich.spec.ts`), `node i18n/gallery/merge.mjs --check`, the upstream preflight (`tools/upstream-preflight`), and the Gallery Revert-to-Immich Validation workflow, which seeds a Gallery database, boots stock Immich on it and back, then runs the revert.

**Where the work stands:** `specs/2026-10-10-gallery-on-immich-layering-design.md` records what each wave moved, the owner's decisions and their reasons, and what still diverges on purpose. Read that doc before changing search, favorites, trims, migrations or the revert script.

## Common commands

### Development environment

```bash
mise dev                # Start full dev stack (Docker Compose)
mise dev-update         # Rebuild and start dev stack
mise e2e                # Run E2E test stack
```

### Building

```bash
mise //server:build        # Build server (NestJS)
mise //web:build           # Build web (SvelteKit), depends on the SDK
mise sdk:build             # Build TypeScript SDK
mise //packages/cli:build  # Build CLI, depends on the SDK
```

### Testing

```bash
# Server
cd server
pnpm test                                    # Run all unit tests (vitest)
pnpm test -- --run src/services/album.service.spec.ts  # Run a single test file
pnpm test:cov                                # Unit tests with coverage
pnpm test:medium                             # Medium tests (require DB via Docker)

# Web
cd web
pnpm test                                    # Run all unit tests (vitest)
pnpm test -- --run src/lib/components/MyComponent.spec.ts  # Single test file

# E2E
cd e2e
pnpm test                                    # API tests (vitest)
pnpm test:web                                # Playwright web tests

# Run Playwright against an already-running `mise dev` stack on :2283
make e2e-web-dev                             # web suite
make e2e-web-dev-ui                          # web suite with Playwright UI
make e2e-api-dev                             # API tests
make e2e-integration-dev                     # integration suite
```

### Linting and formatting

```bash
mise //server:lint-fix     # ESLint with --fix
mise //web:lint-fix
mise //server:format-fix   # Prettier --write
mise //web:format-fix
mise //server:check        # TypeScript type check (tsc --noEmit)
mise //web:check           # svelte-check + tsc --noEmit
```

### Code generation

```bash
mise run open-api              # Regenerate all OpenAPI clients (Dart + TypeScript) -- see OpenAPI workflow below
mise run open-api-typescript   # Regenerate TypeScript SDK only
mise run open-api-dart         # Regenerate Dart client only
mise sql                       # Sync SQL query documentation from decorated repositories
```

The Makefile's `dev`, `e2e`, `sql` and `open-api` targets only print their mise replacement.

### Database migrations (server/)

```bash
pnpm migrations:generate   # Auto-generate migration from schema changes (needs a fully migrated DB)
pnpm migrations:run        # Apply pending upstream + fork migrations (server migrator, needs `pnpm build`)
pnpm migrations:revert     # Revert the newest fork migration, or the newest upstream one if none is left
pnpm schema:reset          # Drop and recreate schema (destructive)
```

**Fork migration layout:** Gallery keeps migrations in two source folders and records them in two ledgers:

- `server/src/schema/migrations/`: upstream Immich migrations (changed only by Immich updates), recorded in `kysely_migrations`
- `server/src/schema/migrations-gallery/`: fork-only migrations (never touched by Immich updates), recorded in `gallery_migrations`

`kysely_migrations` therefore only ever holds upstream names, which is what a stock Immich server expects. All fork logic lives in `server/src/schema/gallery-migration-ledger.ts`; `DatabaseRepository.runMigrations()` calls it under the existing migration lock, inside one transaction:

1. **Bootstrap** (idempotent, a no-op on fresh databases): creates `gallery_migrations` if missing, applies the `renamedMigrations` map (rows earlier builds recorded under names with no file: the pre-rename `1776735180298-ChangeDurationToInteger`, RC-era fork names renumbered off timestamp collisions, and the dropped `1773846750001` stub), then moves every row named after a `migrations-gallery` file out of `kysely_migrations`. It logs one `Migration ledgers: … renamed, … deleted, … moved, … reordered` line (log level when anything changed, debug otherwise), and refuses an upstream row with no file, i.e. a database migrated by an Immich newer than the base, with an error naming that row and the newest upstream migration this build ships (a normal start stops earlier: `blockIncompatibleDatabase` in `main.ts` runs the same comparison before any worker, changes nothing, and keeps the container up with a page that explains it; `specs/2026-12-22-safe-switching-design.md`), and a `gallery_migrations` row with no file, naming the newer Gallery release and the rollback procedure. **The map is load-bearing**: Kysely hard-fails on boot when a recorded name has no file. `1777667825574-ChangeDurationToInteger` also keeps the fork's guard (a no-op when `asset.duration` is already integer) as defence for any database state the map does not foresee; upstream never edits a released migration, so the hunk costs nothing at rebase time. That guard and the `IF NOT EXISTS` in `1775165531374-AddPersonNameTrigramIndex` are the fork's only edits to upstream migration files. Add an entry whenever a migration that has shipped anywhere (including RC/staging) is renamed. After the run, `restoreUpstreamOrder` raises the timestamp of every upstream row recorded out of name order, renamed or not, because a stock Immich migrator (`allowUnorderedMigrations: false`) requires executed rows sorted by `(timestamp, name)` to match file order.
2. **One run in name order across both folders**, each migration recorded in its own ledger. The single order matters: a Gallery database from before upstream's `ClusterGroups` must drop its fork FKs (`1787100000000`) before `1787148183729-ClusterGroups` runs, or that migration fails with `2BP01`. Both migrators keep `allowUnorderedMigrations: true`, because rolling-branch databases recorded some migrations out of name order.

**`sql-tools` cannot drive the fork ledger**: it hardcodes `kysely_migrations`. `migrations:run` / `migrations:revert` / `schema:reset` therefore go through `server/src/bin/gallery-migrations.ts` (the server migrator), not `sql-tools`. `migrations:generate` still uses `sql-tools`; it diffs code against the database and imports all of `dist/schema`, so it only needs a database migrated by `migrations:run`. The ORDER manifests and `migrations:verify-order:gallery` are folder-scoped and unaffected. The `postbuild` hook (`server/bin/sync-gallery-migrations.mjs`) deletes compiled migrations in `dist/schema/` that no longer have a source file, because `nest build` never empties `dist/` and a stale file would be run.

**Switching and reverting:** an Immich-to-Gallery switch needs no bootstrap work; every fork migration simply runs after the upstream ones already applied. For users, leaving is `immich-admin switch-to-immich` (`src/gallery/commands/`), which checks, backs up and runs the script, shipped in the image. The version limits in the switching guides come from published releases (`.github/scripts/immich-compatibility.mjs`), so a base bump does not edit them. `scripts/revert-to-immich.sql` step 8 drops `gallery_migrations` and `gallery_migrations_lock`, and keeps its `kysely_migrations` DELETE list for databases last booted by a build from before the split.

**Downgrading** (procedure in `docs/docs/install/upgrading.md`, "Rolling back to an earlier release"): first undo every fork migration the target build does not ship, with the newer image, once per migration (`node server/dist/bin/gallery-migrations.js revert` reverts the newest fork row; with none left it reverts an upstream one). Copying `gallery_migrations` rows alone fails: the target's migrator finds recorded names with no file and aborts. A target from before the split then needs the remaining fork rows copied back into `kysely_migrations`, or it re-runs a non-idempotent fork migration and aborts with `relation "storage_migration_log" already exists`; the next boot of a split build moves them out again:

```sql
INSERT INTO "kysely_migrations" ("name", "timestamp") SELECT "name", "timestamp" FROM "gallery_migrations" ON CONFLICT ("name") DO NOTHING;
```

Tested from this layout down to `v5.8.0-rc.1` on a seeded database and back up again: every `down()` moves its data back (trims to `asset_edit`, favorites stay in `asset_favorite`, side-table rows to their old columns), and the pre-split build also re-runs the three migrations it knows under their pre-rename names in `renamedMigrations`, all safe to re-run. Every new fork migration therefore needs a `down()` that moves its data back, not one that drops it.

**Adding new fork migrations:** Create new migration files in `server/src/schema/migrations-gallery/` with a timestamp that doesn't collide with existing migrations. Number it above the newest upstream migration name in `server/src/schema/migrations/` unless it is a deliberate pre-step for a known upstream migration, like `1787100000000-DropPersonFksBeforeClusterGroups`: a fork migration numbered below an upstream one runs mid-stream on fresh installs but last on existing databases. Use round timestamps (e.g., `1798000000000`) for easy identification. Every fork foreign key onto an upstream key is listed in `server/src/schema/gallery-upstream-fks.json`, grouped by the upstream key it depends on; `src/schema/gallery-upstream-fks.spec.ts` fails until a new one is added there. An upstream migration that drops or rebuilds a listed key fails with `2BP01`, as `ClusterGroups` did, so the upstream preflight report flags any incoming upstream migration that drops or renames a listed key or changes its table or column. Plan the pre/post fork migration pair (drop the dependent FKs before the upstream migration, recreate them after it) when that batch is taken. The largest exposure is `person_group_pkey`, the key `ClusterGroups` rebuilt: five fork FKs hang off it (`face_person_verdict_personGroupId_fkey`, `face_repair_decline_personGroupId_fkey`, `face_repair_decline_suspectedOwnerId_fkey`, `person_identity_personGroupId_fkey`, `person_pet_personGroupId_fkey`; the last two came with the person sidecars), so an upstream rebuild of `person_group` needs a pair covering all five.

## Architecture

### Server (NestJS)

- **Workers**: Three worker types run as separate processes: API (HTTP), Microservices (background jobs), Maintenance
- **ORM**: Kysely (type-safe SQL query builder, NOT TypeORM). Schema defined in `server/src/schema/tables/`
- **Job Queue**: BullMQ with Redis for async tasks (thumbnails, encoding, ML, etc.)
- **Services**: All domain services extend `BaseService` (in `src/services/base.service.ts`) which provides access to ~40 injected repositories
- **Repositories**: Data access layer in `src/repositories/` with typed Kysely queries. Methods decorated with `@GenerateSqlQueries` get auto-documented
- **Controllers**: HTTP endpoints in `src/controllers/` with DTOs in `src/dtos/`
- **Middleware**: Auth guards, error interceptors, file upload handling in `src/middleware/`
- **Database**: PostgreSQL with extensions (pgvectors/vectorchord for embeddings, cube, earthdistance, pg_trgm)
- **Testing**: Vitest with `newTestService()` factory in `test/utils.ts` for auto-mocking dependencies. Medium tests use real DB via testcontainers
- **Fork-only services**: `shared-space.service.ts`, `classification.service.ts`, `pet-detection.service.ts`, and extensions to `duplicate.service.ts` (video dedup) live alongside upstream services. S3 support is wired through `storage.service.ts` / `storage.repository.ts` with both disk and S3 backends active simultaneously.
- **Fork seams in upstream server code.** `src/gallery/` mirrors upstream's `src/` layout (`controllers/`, `dtos/`, `repositories/`, `services/`, `utils/`), with `index.ts` registering its controllers, services and repositories; put a new fork file in the folder upstream would use. Upstream files keep one call into a fork module: `checkAccess` unions the widening grants in `src/gallery/utils/access-grants.ts` once, over the ids upstream did not grant (narrowing stays inline: `checkSharedLinkAccess` and the `Person*` cases), and the fork access queries live in `src/gallery/repositories/access.repository.ts`, mounted as `access.spaceAsset`, `spaceAlbum`, `galleryPerson` and `sharedSpace`. `test/medium/specs/utils/access-oracle.medium.spec.ts` snapshots the granted ids for every `Permission`; a new upstream permission adds an entry to review, then accept with `-u`. `test/medium/specs/utils/rbac-oracle.medium.spec.ts` does the same for the viewer-scoped reads (timeline, search, suggestions, explore, map, memories, folders, tags, download, shared links, asset detail, albums, duplicates, stacks): per actor it snapshots the asset labels each surface returns, with `*` where that surface reports the asset as the actor's favourite. Scope, favourite and album-membership refactors must leave it unchanged. `BaseService` builds `this.backendMedia` (`src/gallery/utils/backend-media-server.ts`: serving from disk or S3, local staging, face crops). `AssetService.get` calls `applyAssetResponseOverlay`; the favorites, editable and video-trim routes live in `GalleryAssetController`, mounted before `AssetController`. A trim lives in `asset_video_trim` and `asset.duration` stays the original's, which a stock Immich server plays; every client-facing read selects `projectedDuration` (`src/gallery/utils/projected-duration.ts`) after `asset.*` or in the sync column lists of `database.ts`, because Gallery serves the trimmed file. Trims are written only through `PUT`/`DELETE /assets/{id}/trim` in `GalleryAssetService`; trim is not an `asset_edit` action. Image colour adjustments (the editor's exposure, contrast, saturation and invert) are the same shape: `asset_image_adjust` behind `GET`/`PUT`/`DELETE /assets/{id}/adjust`, rendered after crop/rotate/mirror by `src/gallery/utils/image-adjust.ts`; adjust is not an `asset_edit` action, because every installed app fails its sync on an action it cannot decode (`specs/2026-09-20-image-adjust-tool-design.md`). Favorites: `asset_favorite` is the source of truth, one row per user, and `asset.isFavorite` is the owner's projection kept by triggers (`asset_favorite_after_insert` and `asset_favorite_after_delete` copy the overlay to the column, `asset_is_favorite_after_write` copies any write of the column back to the owner's overlay row). Gallery code never writes `asset.isFavorite`; upstream's owner-only write paths do (upload create, copy, duplicate resolve) and stay upstream text, and the reverse trigger mirrors them. A path a non-owner can reach (`AssetUpdate`, held by space editors) writes the caller's overlay row instead. `src/utils/favorite-grep-gate.spec.ts` lists the allowed writes and reads and fails on any other. Structured search runs upstream's V3 builder with four optional hooks on `AssetSearchScope` (`ownershipPredicate`, `albumConfinedPredicate`, `albumSpaceIds`, `favoriteUserId`, built by `searchScopeV3` in `src/utils/viewer-scope.ts`); each one unset means upstream behaviour. Album membership including space contributions goes through `albumMembership`, and viewer scope through `sharedWithViewer`, `ownedOrSharedWithViewer` and `albumConfinedToViewer`, all in `src/utils/shared-space-album-scope.ts`; do not hand-write those unions. `StorageService.backendFor` is the only disk/S3 resolver (an absolute path is a disk file: `isDiskPath`). Its backends live in the leaf registry `src/gallery/utils/storage-backends.ts`, which `StorageCore`'s S3 mover (`src/gallery/utils/s3-file-move.ts`, storage template moves inside S3) reads without importing `StorageService`. Fork search fields are extension shapes in `src/gallery/dtos/search.dto.ts`, one extend or spread per upstream schema; that module stays a leaf. Fork sync streams live in `src/gallery/utils/gallery-sync.streams.ts` (queries in `src/gallery/repositories/gallery-sync.repository.ts`) behind `GallerySyncStreams` (`handlers`, `order`, `cleanupAuditTables`, `isForkAwareClient`, `syncedMemoryTypes`).
- **Stock clients see the upstream base version.** `src/gallery/utils/client-version.ts` classifies each request and socket: a Gallery client sends `x-gallery-app` (web: SDK default header plus the socket.io handshake `auth`, since browsers cannot set websocket headers; mobile: Dart `ApiClient` default header plus `NetworkRepository.setHeaders`, which the native OkHttp/URLSession clients apply to every call and the websocket; CLI: SDK init). Only that header or `auth` entry counts, never the User-Agent, because Immich's own apps reach major 5 too. Everyone else (stock Immich apps, stock CLI, third-party tools, and Gallery apps before 5.9.0, which do not send it) gets the Immich base from `GET /server/version` (`Vary: X-Gallery-App`) and `on_server_version`, and never gets `on_new_release`. Socket sends that differ by client go through `WebsocketRepository.clientSendByClient`. The base comes from `immichVersion` in `server/package.json`, which `apply-branding.sh` `patch_versions` keeps from the source version before stamping the Gallery version; `verify-branding.sh` checks it equals `branding/config.json` `upstream.version`.

### Web (SvelteKit)

- **Svelte 5**: Uses `$state`, `$derived`, `$effect`, `$props` runes in newer code. Older code uses Svelte stores
- **Component library**: `@immich/ui` for shared UI primitives
- **State management patterns**:
  - **Managers** (`src/lib/managers/`): Class-based singletons using Svelte 5 runes for business logic
  - **Stores** (`src/lib/stores/`): Mix of Svelte writable stores and persisted stores
- **API client**: Generated `@immich/sdk` wrapping fetch calls
- **Real-time**: Socket.IO client for server events
- **Testing**: Vitest browser mode (headless Chromium via Playwright) with `vitest-browser-svelte`; see `web/AGENTS.md`, "Unit tests". Fork-only SDK mocking goes through `src/lib/gallery/__mocks__/sdk.mock.ts`
- **Styling**: Tailwind CSS 4 with `@immich/ui` theme system

### Mobile (Flutter), deprecated

**The Flutter app is deprecated.** Do not add features to `mobile/` or fix bugs there, and do not ask for either in a review: mobile work goes into the native apps. `mobile/` changes only when an Immich update brings a change, or when something else in the repository would stop building or passing without it. The notes below are for those cases, and for looking up how a feature behaved.

- **State management**: Riverpod (hooks_riverpod)
- **Local DB**: Drift (SQLite)
- **API client**: Generated from OpenAPI at build time (in `mobile/generated/openapi/`, gitignored)
- **Navigation**: auto_route
- **Fork seams in upstream mobile code.** Fork timeline queries live in `SharedSpaceTimelineRepository` (`shared_space_timeline.repository.dart`, a `part of` `timeline.repository.dart`, plus `data/db/main/query/shared_space_timeline.drift`). `timeline.repository.dart` keeps these fork hunks: four imports and the `part`; an optional `extraWhere` on the four album builders and the place and person builders (the temporal scope enters there); an optional `extraJoins` on `_watchRemoteBucket`, `_watchPlaceBucket` and the `joinLocal` query of `_getRemoteAssets`, real joins so `.watch()` tracks the Space tables, a joined bucket counting distinct assets, so the fork's Space, favorite, video, place and person routes call upstream's builders instead of copies (the map route keeps its own: it widens upstream's owner predicate with an OR); the `GroupAssetsBy.none` counts rewritten as joined counts so `extraWhere` and `extraJoins` apply, the remote album one adding `deletedAt IS NULL` and `watchSingle()` so it matches the grouped buckets (do not restore upstream's album-row count on a rebase); the `GroupAssetsBy.year` arms; a class comment marking the upstream-shaped routes (`main()`, `favorite()`, ...) unused, since `main()` drops Space assets. Fork sync entity types are dispatched through the `gallerySyncHandlers` map in `gallery_sync_stream.repository.dart`, which `SyncStreamService` consults for every type its upstream switch does not handle. A type with no handler is logged and skipped, and the batch is still acked, so its data is lost until a full reset: the enum-driven test in `sync_stream_service_test.dart` fails for any `SyncEntityType` that reaches neither repository.
- **Faces/people are local-first, and sync is owner-scoped.** The asset-viewer people strip (`people_details.widget.dart` → `driftPeopleAssetProvider` → `DriftPeopleRepository.getAssetPeople`) reads faces from the local Drift DB. The `person`/`asset_face` sync streams (`sync.repository.ts` `PersonSync`/`AssetFaceSync`) filter `ownerId = userId`, so a viewer never syncs faces for assets shared with them through a Space, unlike the web app, which fetches asset detail on demand (`AssetService.get`) and resolves those faces to the Space's people. For non-owned assets the mobile people strip therefore fetches from the asset-info endpoint (`PersonApiRepository.getAssetPeople`) to match web; those server-resolved people are read-only on the strip, so the inline add-a-name / rename affordance is gated to owned assets. Tapping through to a shared person's own page still hits local Drift and remains limited. The **memory lane** is the same shape: `memory`/`memory_asset` sync is owner-scoped too, so `MemoryApiRepository.getMemoryLane` reads `GET /memories` and falls back to the owner-scoped local query only on server/offline failure. `GET /memories/{id}` stays owner-only server-side, so the by-id memory deep link remains local-only; web has the same limitation.
- **One `Person` model** in `mobile/lib/domain/models/person.model.dart`. It keeps upstream's `{id, name, updatedAt?, birthDate?}` plus **three fork fields**: `spaceId` (non-null ⇒ Space-scoped; routes edits and thumbnails), `numberOfAssets` (the filter picker's per-row count) and `isFavorite` (`@Default(false)`, the "favorites first" tier of `comparePeople`). `updatedAt` is genuinely nullable. Upstream's dropped fields (`isHidden`, `ownerId`, `createdAt`, `color`, `thumbnailPath`, `faceAssetId`) are **not** re-added: hidden people are excluded at every source instead (server `withHidden:false` on both the global and space lists, local Drift `isHidden.equals(false)` in SQL). Search mode (`mobile/lib/gallery/search/`) never filters by `Person.id`: it sends the tokenized filter id (`person:<id>` / `space-person:<id>`) taken from the server's `filterId` / `primaryProfile`, a different value space. Inside a space it sends bare space-person ids as `spacePersonIds` (`specs/2026-10-23-mobile-search-redesign-design.md`, "Scope parameters").
- **The global People page is server-sourced, not local.** For the same owner-scoped-sync reason, the global People page (`DriftPeopleCollectionPage`) can't read the local Drift `person` table (empty of shared-space people). It uses a dedicated `driftGetAllPeopleWithSharedSpacesProvider` → `PeopleService.getAllPeopleWithSharedSpaces` → `PersonApiRepository.getAllPeopleWithSharedSpaces`, which pages `GET /api/people?withSharedSpaces=true` (own + timeline-enabled shared-space people, RBAC-projected server-side, the same call the web People page makes) and re-sorts client-side via the shared `comparePeople` (`mobile/lib/utils/people_sort.dart`) to honour the People-page sort. **Because that sort is client-side, `_toPerson` must carry `isFavorite` off the DTO**: dropping it silently kills "favorites first" with a clean type-check. It falls back to the owner-scoped local list only on server/offline failure. Keep this **separate** from upstream's `Store.people.all()` (local-only): it still feeds the owner-scoped, local-first surface (the library people card), which intentionally must not surface shared-space people.
- **Invalidation: local is reactive, server-backed lists are not.** `Store.people.all()` is a **`StreamProvider`** over `PeopleDatabaseRepository.watchAll()`, so the local list updates itself and **must not be invalidated**. The server-backed lists are plain `FutureProvider`s and must be, through the single helper **`ref.invalidateServerPeopleLists()`**, which walks the `serverPeopleListProviders` registry in `people.provider.dart`. Register any new server-backed people list there rather than adding another invalidate call. It is used at three sites (`gallery_bottom_nav` and both person-edit modals); the fourth, `space_people.page.dart`, deliberately keeps a family-member-scoped invalidation the argument-less helper cannot express. Search mode's People sheet does not read these lists: its people come narrowed and counted from `POST /search/options`. Tapping through to a shared person still reads the timeline from local Drift, same accepted limitation as the strip.
- **Edits are gated and routed exactly like web** (`person.service.ts` / `people/+page.svelte`): `PersonApiRepository._toPerson` carries `Person.spaceId` from `PersonResponseDto.primaryProfile` (non-null only for a `space-person` profile); a person is editable (rename / birthday / add-a-name / tap-through header + option sheet) iff it is personal/owned (null `spaceId`, always) **or** the viewer is an owner/editor of its space (`driftSpaceEditableProvider`, which reads the viewer's own row from `sharedSpacesProvider` via `spaceIsWritable`; resolved optimistically: defaults to editable until known, fails open, since the server enforces the role). `PeopleService.updateName/updateBirthday` (the fork keeps the `(Person, …)` signature because it routes on `spaceId`) branch on `spaceId`: personal → owner-only `PersonApiRepository.update` + local Drift write; space → editor-gated `SharedSpaceApiRepository.updateSpacePerson` with **no** local write (no local row exists). Never send a space-person edit to the owner-only person endpoint. Viewer-only space people render read-only (plain name, no add-a-name, no options). The face thumbnail is likewise resolved per profile via `getPersonThumbnailUrl` (used by the shared `PeopleGrid` avatar and the tap-through `PersonSliverAppBar` header): a Space person (non-null `spaceId`) routes to the membership-gated `GET /shared-spaces/{spaceId}/people/{profileId}/thumbnail`, a personal person to owner-only `GET /people/{id}/thumbnail`, mirroring web `getGlobalPersonThumbnailUrl`, because the shared-space person id has no row in the owner-only `person` table, so the owner endpoint would 404.
- **Fork `StoreKey` ids go in the 90000 block.** `StoreKey` (`mobile/lib/domain/models/store.model.dart`) addresses each stored value by a numeric id, and upstream adds new keys one by one from the low hundreds (141 on its main in 2026-10). Two keys sharing an id read each other's row without any error, so a new fork key takes the next free id from 90001 up (the search sheets use 90001-90005, the location disclosure 90006, Library Cleanup 90007, the Photos library view 90008). An id that has shipped cannot simply be renumbered: add it to `movedStoreKeys` in `mobile/lib/gallery/utils/retired_store_keys.dart`, which moves the stored value on startup (the disclosure moved there from 142, upstream's very next number). 143-145 are retired (never reuse them), and 1015 still sits among upstream's legacy 1000s.
- **Date-only query params must be hand-formatted.** The generated Dart client serialises every `DateTime` query param as a full ISO timestamp, which any endpoint validating `format: date` rejects with a 400, for example `GET /memories?for=`. Build `YYYY-MM-DD` by hand (not with `intl`, whose digits follow the ambient locale) and send it via `ApiClient.invokeAPI`. Dropping such a filter is rarely free: without `for`, `/memories` stops applying `hideAt` and returns the whole retention window (365 days by default) with every asset attached.
- **Running mobile unit tests locally** (CI no longer analyzes, tests or builds `mobile/`): read the Flutter version from `mobile/mise.toml` (the `[tools."aqua:flutter/flutter"]` table's `version`), cross-checked against `mobile/pubspec.yaml`'s `flutter:` key. Do not write a version number here: it goes stale whenever upstream moves the pin. A local `mise install` may symlink an older patch under a path that self-reports the wrong version, so if in doubt invoke the binary directly from `~/.local/share/mise/installs/aqua-flutter-flutter/<version>/flutter/bin/{flutter,dart}`. From `mobile/`: run `mise //mobile:codegen` (or `mise //mobile:install:ci` first if the OpenAPI client has not been generated) before `flutter test <path>`. **`dart analyze` is not a substitute for `flutter test`**: generated-code compile errors (for example a generator bump turning a class into a real Dart `enum`, so `.value` no longer exists) only surface when the test actually compiles.

### Native apps (iOS and Android)

`gallery-ios/` (Swift and SwiftUI: a Swift package plus an XcodeGen `project.yml`) and `gallery-android/` (Kotlin and Compose, Gradle) are the fork's own apps. They replaced the Flutter app in the stores with v6.0.0 and ship through `gallery-release-native-mobile.yml`.

- **A mobile change goes into both apps, in the same PR.** A feature, fix or behaviour change made in one native app is made in the other too: the same behaviour, the same strings and the same server calls, each in its platform's idiom. A change that only one platform can have (a platform API, a platform-only bug) says why in the PR description. Reviewing a native PR includes checking that the other app got the same change.
- **There is no shared mobile core.** Each app is written fully in its own language; the two share fixtures and strings, not code. Neither uses the Rust core in `native/`: do not link it, or another shared library, into them (see Rust core below).
- **A mobile change users will notice is listed in What's new, in the same PR.** That is a new feature, something that moved or works differently, or a fix for a problem users ran into. Refactors, tests, build changes and fixes to something not yet released are not listed; a PR that changes an app without an entry says why in its description. The page (Settings → What's new, also shown once after an update) holds one batch, for one release:
  - If the batch's release is not out yet, add to it. If it is out, start a new batch: replace the old entries and set the release to the next Gallery version, never a lower one.
  - Keep the list and the release the same in `gallery-ios/Sources/FeatureSettings/WhatsNew.swift` and `gallery-android/feature/settings/src/main/kotlin/de/opennoodle/gallery/feature/settings/WhatsNew.kt`; no test compares the two. Android's `WhatsNewTest` still compares its list with the deprecated Flutter app's, so for now add the entry there too (`mobile/lib/domain/models/feature_message_gallery.model.dart` and the enum in `feature_message.model.dart`), with a picture in `mobile/assets/feature_message/`.
  - Write a title and one or two plain sentences on what changed and where to find it, as `<entry>_title` and `<entry>_body` in the overlay (en plus the twelve locales). Combine small fixes into one entry.
- **Shared behaviour is pinned by shared fixtures.** `gallery-android/fixtures/` holds JSON cases both apps replay (sync, actions, sorting, search, what each server release has, who may do what); a change to such behaviour edits the fixture and both runners. iOS lists the fixtures it does not run yet in `Tests/FixtureTests/FixtureCoverageTests.swift`. Each app's parity ledger (`gallery-ios/parity/`, `gallery-android/parity/`) records which Flutter test each native test stands for: `node <app>/parity/ledger.mjs check`.
- **Strings** are in the shared overlay (`i18n/gallery/`, en plus the twelve locales, as under i18n below), and both apps use the same key for the same text. Where a screen genuinely differs, the iOS copy has an `_ios` suffix.
- **iOS:** from `gallery-ios/`, `node tools/openapi.mjs && node tools/strings.mjs && node tools/fetch-sqlite.mjs` (generated sources and the SQLite amalgamation, none in git), then `swift test --manifest-cache none`; `tools/build.sh [scheme ...]` builds for the simulator. `gallery-ios/README.md` has the device and simulator tooling.
- **Android:** from `gallery-android/`, `./gradlew --no-daemon check assembleDebug assembleRelease compileDebugAndroidTestKotlin` (JDK 21). `gallery-android/AGENTS.md` has the rules for the app, its devices and its benchmarks.
- **How fast the shipped apps are** with a library of 200,000 photos: the real-app benchmark measures both on a device. To run it, follow `gallery-android/tools/realbench/README.md`; it wipes Gallery Preview on the device, so ask first.
- **CI** runs on pull requests that touch an app (the iOS jobs on a maintainer's Mac while it is online, else on GitHub's hosted runner: `.github/workflows/gallery-pick-mac-runner.yml`): "Gallery iOS" runs the app's rules and the shared fixtures on Linux ("Rules on Linux", which also works in a container without a Mac), and all Swift package tests on macOS (no simulator) except the suites in `gallery-ios/tools/slow-suites.txt` and the seeded backup kills, which run nightly in "Gallery iOS backup kills" (run them locally before changing sync, HTTP or backup), "Gallery Android" runs its unit tests beside lint and the APK builds, "Gallery Android Nightly" the slower tier (`-Pscale`, more random fault runs), and "Gallery Android Ledger" checks the ledger. Tests that need a simulator, an emulator or a phone (the iOS screen tests, Android's instrumented tests, the benchmarks) do not run on pull requests: run them locally, or dispatch the iOS workflow for its screen tests.

### Rust core (`native/`)

`native/` is Immich's. The Flutter app uses it to decode images, and since Immich v4.0 the server does all its image work through it (`@immich/native-core`, in `media.repository.ts`), so it stays as long as Immich has it.

- **The native apps do not use it for now.** Immich is still developing it; whether the apps should is decided once it has settled, not in a feature PR.
- **The server may.** Gallery's image work there goes in the `gallery.rs` files `docs/fork/ownership.yml` lists, not in Immich's Rust files. They hold the editor's colour adjustments, and the grey pixels that Library Cleanup and the choice of person covers score.

### Machine learning (Python)

- **Framework**: FastAPI with Gunicorn/Uvicorn
- **Models**: ONNX Runtime inference (CLIP, InsightFace, RapidOCR)
- **Model management**: Hugging Face Hub with local caching
- **Package manager**: uv

## Code style

- **Formatting**: Prettier with 120 char line width, single quotes, trailing commas, semicolons
- **Imports**: Auto-organized by `prettier-plugin-organize-imports`
- **Linting**: ESLint with zero warnings policy (`--max-warnings 0`)
- **Server imports**: No relative imports allowed; use the `src/` path alias
- **TypeScript**: Strict mode in all packages
- **Async**: `no-floating-promises` and `no-misused-promises` enforced everywhere

## Commit messages and PR descriptions

Write PR descriptions in simple English, using the headings in `.github/pull_request_template.md`
(`gh pr create --body` skips the template, so copy them in). Keep each section short.

- **Always:** what you built, why (the problem it solves), and how it was tested.
- **When it applies, otherwise delete the heading:** screenshots or video (anything visible; test data
  only), a Mermaid architecture diagram (the change spans several parts, e.g. server and app), upstream
  files, compatibility, risk and undo, linked issue.
- **Testing** says what ran (automated, by hand, large library with its size, web, mobile), who checked it
  (a person or only an agent) and what was not tested. An agent never says a person tested something
  unless that person said so.
- **Upstream files:** how many changed, why each could not live in the fork directories, and whether the
  diff against the upstream tag grew or shrank. This counts them:

```bash
git diff --name-only origin/main...HEAD | while read -r f; do git cat-file -e "refs/upstream/vX.Y.Z:$f" 2>/dev/null && echo "$f"; done
```

### Upstream references

**Never refer to an upstream Immich PR with a form GitHub autolinks.** This repo is a **fork of
`immich-app/immich`**, so GitHub resolves a bare `#30881` against the **parent** repo and files an
"added a commit that referenced this pull request" event on Immich's PR. A branch that
is rebased and force-pushed pushes the reference again under a new SHA, and each push notifies that
upstream PR once more.

| Write this                        | Never this                                                     |
| --------------------------------- | -------------------------------------------------------------- |
| `immich-30881`                    | `#30881` · `PR#30881` · `GH-30881` · `immich-app/immich#30881` |
| `sveltejs/svelte 18546`           | `sveltejs/svelte#18546`                                        |
| `xneo1/portainer_templates PR 13` | a `github.com/<other-repo>/pull/13` URL                        |

**Our own `#NNN` stays**: a fork PR or issue number resolves inside this repo and is the normal,
useful case. Only numbers above our own PR numbering, and any explicit `owner/repo#N` or foreign
issue/PR URL, cause the problem.

This applies to **commit messages, PR titles and PR descriptions**: all three create
cross-references. Ordinary file contents do not, so `specs/upstream-reports/*.md` may cite `#30900`
freely.

To check a branch, grep its own commits; anything this prints is a reference that will notify
another repo (5+ digits, because Immich is well past 30000 while our own PR numbers are 4-digit):

```bash
git log origin/main..HEAD --format=%B | grep -nE '(^|[^0-9A-Za-z_/-])#[0-9]{5,}|[a-z0-9._-]+/[a-z0-9._-]+#[0-9]+'
```

`make commit-autolink-check` covers every autolink form GitHub honours.

**A PR with a visual change shows it.** When a change alters anything a user sees (web, iOS or Android), the PR description contains screenshots of before and after, or a video when the change is a movement, a gesture or a transition. A new screen has no before: show the new one. A change made in both native apps shows both. Reviewing such a PR includes checking that they are there.

**A PR with an architectural change has a diagram.** When a change alters how parts of the system fit together (a new service, table, job, sync stream or dependency, or moved responsibility), the PR description contains a simple, high-level diagram of the change and what it affects: the parts that are new or changed, and the parts that touch them (server, web, each app, existing data, older clients). Use a Mermaid code block, which GitHub draws, and keep it small enough to follow without having read the code. Details belong in the design doc, which the description links.

## i18n

`i18n/` at the repo root is shared by web and mobile. Grep both before deleting or renaming a key.

**`i18n/*.json` are upstream's files and stay byte-identical to the upstream tag** (`git diff refs/upstream/vX.Y.Z -- i18n/*.json` is empty). Never edit them: every fork string lives in the overlay `i18n/gallery/<locale>.json`. `i18n/gallery/merge.mjs` merges the two into the gitignored `i18n/gallery/merged/`, which is what everything reads: web's `#i18n/*` import (`web/package.json` imports and `web/tsconfig.json` paths; built by web's `prepare` script and whenever `web/vite.config.ts` loads, rebuilt on change in `vite dev`), mobile codegen (`mise //mobile:codegen`, task `i18n:merge`), and the key-checking specs in web, server and mobile. `apply-branding.sh` folds the overlay into `i18n/*.json` before branding. Design and the Weblate setup: `specs/2026-10-11-i18n-overlay-design.md`.

- **New fork string:** add the key to `i18n/gallery/en.json` and the twelve locales below.
- **Rewording an upstream string:** put the new text in the overlay (en plus the twelve) and list the key in `i18n/gallery/overrides.txt`. On any unlisted collision upstream wins. Add `exclusive` when the meaning changed, so locales the overlay does not translate drop upstream's stale translation and fall back to English.
- **Replacing only the translations of an upstream string** (English unchanged): list the key with `en:<hash>`; `--check` prints the tag. It pins upstream's English, so a rewording upstream fails the check until the translations are reviewed and the tag updated.
- `node i18n/gallery/merge.mjs --check` (CI's "Test i18n" job) fails on overlay entries upstream now defines, on `overrides.txt` lines for keys upstream removed, and on a translation-only line whose `en:` tag no longer matches upstream's English. Resolve each at rebase time: delete the overlay entry, list the key, or review the translations and update the tag.
- Brand names are not overlay strings: `branding/i18n/` rewrites keys of the folded bundle at Docker build time. Keep upstream's wording in the overlay and put brand replacements there.

**Every change that adds or edits a user-facing string must update these twelve overlay locales in the same commit, not just `i18n/gallery/en.json`:**

`de` · `fr` · `it` · `nl` · `pl` · `es` · `pt` · `pt_BR` · `ru` · `hu` · `zh_Hans` · `zh_Hant`

- **Editing an existing key counts.** When the English wording changes meaning, every translation of it is now wrong and must be rewritten. A stale translation is worse than a missing one: a missing key falls back to English, while a stale one confidently describes a UI that no longer exists: `filter_show_sections_hint` told nine locales to "click an icon above" after the icons had been deleted.
- **Match each file's existing register and terminology.** The German, Italian and Spanish files address the user informally (`du` / `tu` / `tú`); French and Russian use the formal `vous` / `вы`. `pt` is the Portuguese of Portugal, formal and without a pronoun ("Escolha", "as suas fotos"), with its own words (ficheiro, telemóvel, ecrã, reciclagem), never the Brazilian ones. `pt_BR` is a separate file for Brazil: friendly, with "você", and with its own words (arquivo, celular, tela, lixeira); `specs/2026-12-30-brazilian-portuguese-design.md` has more of them. `hu` is informal (`te`), with "tér" for a Space, "képtár" for the library and "biztonsági mentés" for the backup; a noun after a number stays singular. Reuse the word the file already uses for a concept: look up the nearest existing key instead of inventing a synonym.
- **Mind gender agreement** when the subject is a noun the file already translates: `la barre latérale` and `боковая панель` are feminine, `panel boczny` masculine, so "Always compact" inflects differently in each.
- Keys are **alphabetically sorted**, 2-space indent, unescaped Unicode. Insert in place rather than appending, then run `npx prettier --write i18n/`, which covers the overlay. CI checks the formatting.
- Gallery has no translation service of its own: fork strings in the other locales fall back to English, and only the twelve above are maintained. Upstream's strings in every locale arrive with each Immich update, translated through Immich's Weblate.

## OpenAPI workflow

When server API endpoints change:

1. Build server: `cd server && pnpm build`
2. Regenerate specs: `mise run //server:sync-open-api`
3. Regenerate clients: `mise run open-api-typescript` and `mise run open-api-dart` (or `mise run open-api` from the repo root to do both, plus steps 1–2, in one go)

The TypeScript SDK uses `oazapfts` for generation. The Dart client uses OpenAPI Generator with custom mustache templates and patches (Java required) and is generated into the gitignored `mobile/generated/openapi/` at build time; it is not committed.

## Fork branding

Upstream Immich references are rewritten to Gallery at build time by `branding/scripts/apply-branding.sh`. This runs automatically inside the Dockerfiles before `nest build` / the web build, so local `pnpm dev` and `mise dev` keep upstream names in source. **Do not commit branded output**: edit the original Immich references and let the script rewrite them during Docker builds. Skipping `apply-branding` before a Docker build will leak upstream names into deployed artifacts.

## Releases and deploys

- **Release workflows** (manual `workflow_dispatch`, triggered from `main`): the native apps (`gallery-release-native-mobile.yml`, see Native apps above) and the server release **independently**: no draft handoff, no auto-versioning (versions are always supplied manually).
  - **Release Gallery Server** (`.github/workflows/gallery-release-server-only.yml`): takes a required `version` and an optional `commit` (defaults to branch HEAD; pass the SHA the native mobile run recorded to ship a matching build). Builds + pushes `gallery-server` / `gallery-ml` / `gallery-ml:*-cuda`, moves the `vX.Y.Z` / `vX` / `release` tags, creates the GitHub Release, and flips the version endpoint self-hosted instances poll. See `specs/2026-05-18-decoupled-release-design.md`.
- **Deploy targets**: `demo.opennoodle.de` (demo), `docs.opennoodle.de` (Docusaurus). The `/deploy-gallery-*` skills are maintainer-local; they are not in this repository.
- **RC builds**: the maintainer-local `rc-personal` skill ships a tagged server image to the personal instance via a compose override; remove the override after merge, or release deploys will ship stale RC images.
- **Automatic PR RC builds**: labelling a PR `rc` builds `ghcr.io/open-noodle/gallery-server:pr-<number>-rc.<n>` from the PR head on every push and keeps one sticky PR comment with tester instructions plus a history of earlier RCs; add `rc-ml` to also build `gallery-ml` under the same tag. **Tags are immutable**: `n` increments per build (resolved from the tags already in GHCR, never from the comment), so a tester can stay on or roll back to an earlier RC. There is no floating `pr-<number>` tag. PRs from forks build too (`pull_request_target`), but only when someone with the write role applies the label, only for the commit that was labelled, and without the shared build cache; a later push to the fork builds nothing until the label is removed and re-applied after review. All of a PR's RC images are deleted from GHCR when it closes. See `.github/workflows/gallery-pr-rc-comment.yml` and `gallery-pr-rc-cleanup.yml`.

## Internal design docs (`specs/`)

`specs/` holds the fork's internal engineering record. It is deliberately **outside `docs/`** so it is
neither published to `docs.opennoodle.de`, prettier-gated, nor a trigger for the Docs Build workflow.

```
specs/                      design docs, one per feature/decision, durable
specs/mockups/              HTML mockups and visual explorations (some are cited from web/src)
specs/research/             feature research and prior-art notes
specs/upstream-reports/     per-cycle upstream rebase reports
specs/testing/              manual test plans
```

**Naming:** `YYYY-MM-DD-<topic>-design.md` for designs; keep the date of the _original_ decision when
revising, so the filename stays a stable citation target.

**What belongs here: the test is lifespan, not format.** Write a doc here when it explains _why_ the
code is shaped the way it is, and will still be true after the PR merges: designs, decision records,
diagnoses, permission matrices, research. Code may cite these by path (`grep -rn 'specs/' server/src web/src`),
which only works because they live in-tree at the same commit as the code they explain.

**What does NOT belong here:** slice-by-slice implementation plans, execution checklists, session
handoffs, task lists, and "future improvements" wishlists. They expire the moment the work lands and
then actively mislead. Write them to a scratch directory instead. If something in a plan is worth
keeping, fold it into the design doc or the PR description before you finish.

**Pruning is expected.** `git log --diff-filter=D -- specs/` retrieves anything deleted, so deleting a
doc that has gone stale loses nothing. A stale doc that stays costs every future search.

## Contributing and docs

- `CONTRIBUTING.md` and the README's Contributing section cover the dev-environment setup (`cp docker/example.env docker/.env`, `pnpm install`, `mise dev`).
- User-facing docs live in `docs/docs/` and are deployed to `docs.opennoodle.de`. Run prettier on any markdown under `docs/` before committing; CI Docs Build is strict. `specs/` is outside `docs/` precisely so it is _not_ prettier-gated and does not trigger the Docs Build workflow.
- Guides for switching to / from Gallery live under `docs/docs/guides/`; the switch-back-to-immich script is `scripts/revert-to-immich.sql`.
