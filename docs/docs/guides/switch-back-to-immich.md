import ImmichCompatibility from '../../src/components/immich-compatibility';

# Switching Back to Immich

There are two ways back to [Immich](https://github.com/immich-app/immich):

- **[Try Immich again](#try-immich-again)** on the same database, and return to Gallery whenever you like. Nothing is removed.
- **[Leave Gallery](#leave-gallery)** for good. One command removes what Gallery added and leaves a standard Immich database.

Your photos and videos stay in both cases.

## Try Immich again

Upstream Immich also starts on a Gallery database without any cleanup. You can use that to try Immich for a while and then go back to Gallery with nothing lost, as long as you avoid the three actions listed after the steps. Gallery's automated tests run this round trip and check that the data is intact afterwards.

1. Back up your database:

   ```bash
   docker exec immich_postgres pg_dump -U postgres -d immich \
     > gallery-before-trying-immich-$(date +%F).sql
   ```

2. Open **Administration > Job Queues** and wait until no queue has active or waiting jobs. Then stop the Gallery containers and clear the job queue, so Immich does not start with jobs only Gallery knows how to run:

   ```bash
   docker compose stop immich-server immich-machine-learning
   docker exec immich_redis redis-cli FLUSHALL
   ```

3. [Switch your compose file to Immich](#switch-your-compose-file-to-immich) and start the stack. Set `IMMICH_VERSION` to exactly the Immich release your Gallery release is built on, not a floating tag such as `v3`. The table below lists it for current releases. For any other, it is `upstream.version` in `branding/config.json` at your release's tag, for example `https://github.com/open-noodle/gallery/blob/v5.4.0/branding/config.json`. A newer Immich changes the database, and Gallery then cannot open it until a Gallery release supports that Immich.

<ImmichCompatibility />

Immich shows each user their own photos and videos, with their own favorites. Workflow steps with a Gallery action, such as adding uploads to a space, do nothing while Immich runs. If Immich's server stops at startup with `cannot resolve import "extism:host/user" "gallery"`, your Gallery release is older than this guide: update Gallery, start it once and stop it again before you switch, so it replaces its workflow plugin with one Immich can load. A trimmed video plays at full length and shows its full duration, but its thumbnail is still taken from the trimmed part. Immich's schema check warns about Gallery's database functions and about Gallery's rows in `migration_overrides` (for functions, triggers and indexes); those warnings are expected here.

While you try Immich, do not do any of these, or going back to Gallery loses data:

- **Do not change settings in Immich**, neither under **Administration > Settings** nor in a user's own settings. Immich saves only the settings it knows, so the first save erases every Gallery setting: classification categories, pet detection and recognition, memory settings and the other Gallery-only options. A user's settings save erases their Gallery memory type choices the same way. Back on Gallery, those settings are back at their defaults, and classification categories have no other copy.
- **Do not share a person with another user.** Immich's person sharing fails with a server error on a Gallery database, because of an index Gallery keeps on the `person` table. Nothing is saved. After you leave Gallery it works.
- **Do not run face detection again in Immich**: no **Refresh faces** on a photo, no photo edits, and no **Refresh** or **Reset** for **Face Detection** under **Administration > Job Queues** (**Missing** is safe). Gallery stores pet faces as faces, and Immich deletes every face its own detection does not find again, so the pet faces on those photos are lost. Back on Gallery, they come back only when pet detection runs on those photos again.

Never run Gallery and Immich on the same database at the same time. If both change the favorite on the same photo at the same moment, the database can stop one of the two changes with a deadlock error.

To go back to Gallery, wait until Immich's job queues are empty, stop Immich, flush Redis again, switch the image back to Gallery and start the stack. Favorites you changed in Immich carry over.

To stay on Immich, [leave Gallery](#leave-gallery) properly. Without that, these problems remain, and they also apply while you try Immich:

- Share links made from a space keep showing other members' photos, even after those members leave the space.
- Files stored in S3 do not load.
- The Immich mobile app stops syncing when it receives a rule memory, which it cannot read.
- Pets show up as people.

## Leave Gallery

This cannot be undone, except by restoring the backup the command makes. Everything you uploaded stays. These exist only in Gallery and are removed:

- Shared spaces (members, assets, person clusters, libraries, activity, audit history), unless you [keep them as shared albums](#what-happens-to-shared-spaces)
- User groups and memberships
- Classification categories and prompts
- Pet detection results, and every individual pet you named through pet recognition. Pets are removed completely, so they do not come back as people.
- Rule memories. Immich only has "On this day" and birthday memories.
- Video trims. Trimmed videos go back to their full length.
- Spatial Scene depth maps. Immich has no equivalent. The depth map files stay in the thumbnails folder.
- Photos in share links that the link creator could not have shared in plain Immich. Links that are left with no photos are deleted, and so are album links made from a space to albums the link creator neither owns nor was added to as an editor.
- Asset duplicate checksums
- Library sync state
- Library Cleanup progress: keep decisions, reviewed dates and quality-analysis scores
- Favorites belonging to anyone other than the asset's owner ([details](#what-was-removed))

### Before you start

- **Files in S3:** Immich reads files from disk only. If you use [S3 storage](/features/s3-storage), move every file back first with the [Storage Migration](/features/storage-migration) tool (**Administration > Storage Migration**, direction **S3 → Disk**, all file types selected). The command stops if any file is still in S3.
- **Background jobs:** open **Administration > Job Queues** and wait until no queue has active or waiting jobs. Jobs left over are discarded.

### Run the command

Stop Gallery, but leave the database and Redis running:

```bash
docker compose stop immich-server immich-machine-learning
```

See what would be removed, without changing anything:

```bash
docker compose run --rm immich-server "immich-admin switch-to-immich --dry-run"
```

Then switch:

```bash
docker compose run --rm immich-server "immich-admin switch-to-immich"
```

Keep the quotes: the image needs the whole command as one argument.

The command first checks that Gallery is stopped, that no file is in S3 and that this Gallery version ran last on the database. It shows how much it will remove, asks whether to keep your shared spaces and whether to move private photos to the Locked Folder, and waits until you type `leave gallery`. It then saves a database backup in the `backups` folder of your upload location, removes Gallery's data and clears the job queues. If a step fails before the end, your database stays as it was.

| Option                  | Effect                                                                                    |
| ----------------------- | ----------------------------------------------------------------------------------------- |
| `--dry-run`             | Check and show what would be removed, then stop                                           |
| `--yes`                 | Do not ask anything. Shared spaces are kept as albums, private photos go to Locked Folder |
| `--discard-spaces`      | Delete shared spaces instead of keeping them                                              |
| `--keep-favorites`      | Keep favorites on other people's photos, as a private album for each such user            |
| `--private-as-ordinary` | Leave private photos as ordinary photos instead of moving them to the Locked Folder       |

If your release does not have the command yet, update Gallery first, or [run the script by hand](#run-the-script-by-hand).

### Switch your compose file to Immich

Replace both Gallery images in your `docker-compose.yml`:

```yaml title="docker-compose.yml"
services:
  immich-server:
    # image: ghcr.io/open-noodle/gallery-server:${IMMICH_VERSION:-release}
    // highlight-next-line
    image: ghcr.io/immich-app/immich-server:${IMMICH_VERSION:-release}
...
  immich-machine-learning:
    #image: ghcr.io/open-noodle/gallery-ml:${IMMICH_VERSION:-release}
    // highlight-next-line
    image: ghcr.io/immich-app/immich-machine-learning:${IMMICH_VERSION:-release}
```

Set `IMMICH_VERSION` in your `.env` file to the version the command printed. A newer Immich release also works after you leave Gallery.

Gallery uses Immich's own [postgres image](https://github.com/immich-app/base-images), so the database image stays.

Remove any Gallery-only environment variables from your `.env` file, such as `IMMICH_STORAGE_BACKEND` and the `IMMICH_S3_*` settings. Upstream Immich ignores variables it does not know without any warning, so they do no harm today. They share Immich's `IMMICH_` prefix, though, and a later Immich release could give one of those names a meaning.

Then start the stack and watch the log:

```bash
docker compose up -d
docker compose logs -f immich-server
```

A successful start ends with the usual Immich startup banner and no migration errors. If Immich reports `corrupted migrations`, stop it, restore the backup the command made and open an issue on the Gallery repository with the full error.

### What happens to shared spaces

- Each space becomes one album with the same name and description. It holds the space's photos, the photos of its linked libraries as they are now (the album does not follow the library any more), the photos of its linked albums shown in the space, and the photos members added to those albums. Trashed photos are left out.
- The space creator owns the album. If that account was deleted, the longest-standing member takes over, space owners first. Space owners and editors become album editors, viewers stay viewers. A space whose members have all been deleted is skipped.
- Every member also gets direct access to the space's linked albums, as an editor if they owned or edited any space that linked the album, else as a viewer. Someone who already had access to such an album keeps their role.
- Workflow steps that add photos to a space now add them to that space's album. Steps that add photos to an album inside a space have no Immich equivalent and are deleted.
- A space person's name and birthday are copied to the matching person in each member's own people, if that person has none yet.
- Not kept: space colours, folders, hidden albums, activity, nicknames for people.

Gallery lets members favorite each other's photos; Immich only keeps favorites on your own photos. With `--keep-favorites`, each such member gets a private album called "Favorites from shared spaces" with the photos they can still reach. The owners of those photos cannot see or remove them from that album, which is why this is off unless you ask for it.

The Immich mobile app picks up the new albums as shared albums on its next sync.

### What happens to private photos

Immich has no [private mode](/features/private-mode). By default each private photo goes to its owner's Locked Folder, as if the owner had moved it there: it leaves every album and share link, and only the owner sees it, with the Locked Folder PIN. A Live Photo's video goes with it. With `--private-as-ordinary`, or by answering `n`, private photos become ordinary photos, and everyone they are shared with sees them again.

### Should I restore my old backup instead?

Only if you switched to Gallery very recently. A `pg_dump` from before the switch takes you back to exactly that moment: photos uploaded since then stay on disk, but Immich does not list them any more, and albums and edits made since then are gone.

## Run the script by hand

The command runs `revert-to-immich.sql`, which every Gallery release also has as a download. Use it if you cannot run the command.

**Use the script attached to the release you are actually running, not the copy on the `main` branch.** Each script fits the tables and migrations of its own release. Find your version with [`immich-admin version`](/administration/server-commands#examples) or in the About dialog.

1. Move files out of S3 and let background jobs finish, as in [Before you start](#before-you-start).
2. Stop Gallery, back up the database and clear the job queue. Leave `immich_postgres` running:

   ```bash
   docker compose stop immich-server immich-machine-learning
   docker exec immich_postgres pg_dump -U postgres -d immich \
     > gallery-pre-revert-$(date +%F).sql
   docker exec immich_redis redis-cli FLUSHALL
   ```

3. Download the script of your version, here `v5.4.0`:

   ```bash
   curl -LO https://github.com/open-noodle/gallery/releases/download/v5.4.0/revert-to-immich.sql
   ```

4. Run it:

   ```bash
   docker cp revert-to-immich.sql immich_postgres:/tmp/
   docker exec immich_postgres psql -U postgres -d immich \
     -v ON_ERROR_STOP=1 \
     -c "SET gallery.revert_token = 'i_accept_data_loss';" \
     -c "SET gallery.convert_spaces = 'on';" \
     -f /tmp/revert-to-immich.sql
   ```

   The first setting confirms that you accept the data loss; the script refuses to run without it. The second keeps shared spaces as albums; leave that line out to delete them. To also keep favorites on other people's photos, add `-c "SET gallery.convert_favorites = 'on';"`. Private photos go to the Locked Folder; to leave them as ordinary photos instead, add `-c "SET gallery.private_photos = 'ordinary';"`.

   On success the last line reads `NOTICE: revert-to-immich: cleanup finished.` The script is one transaction, so a failure rolls everything back.

5. [Switch your compose file to Immich](#switch-your-compose-file-to-immich). Set `IMMICH_VERSION` to the Immich release your Gallery release is built on, or a newer one.

## What was removed

Here is what the command, and the script it runs, change:

- It drops the Gallery-only tables `shared_space*`, `album_space_asset*`, `library_user`, `library_audit`, `library_asset_audit`, `shared_space_library*`, `face_identity*`, `face_repair*`, `pet_search`, `user_group`, `user_group_member`, `classification_category`, `classification_prompt_embedding`, `storage_migration_log`, `asset_duplicate_checksum`, `asset_favorite`, `asset_favorite_audit`, `asset_video_trim`, `asset_image_adjust`, `asset_spatial_scene`, `asset_spatial_scene_offer`, `face_person_verdict`, `cleanup_decision`, `cleanup_day_review`, `asset_quality`, `shared_link_space`, `asset_face_creator`, `person_identity`, `person_pet` and `asset_job_status_gallery`. The last five hold data that older Gallery releases kept in extra columns on Immich tables: which space a share link came from, who drew a face, a person's face identity, which people are pets, and the pet detection and classification progress of each asset.
- On a database last run by an older Gallery release, it also drops the columns that release added to Immich tables: `person.type`, `person.species`, `person.identityId`, `asset_job_status.petsDetectedAt`, `asset_job_status.classifiedAt`, `library.createId`, `shared_link.spaceId` and `asset_face.createdBy`. Current releases add no columns to Immich tables, only indexes and triggers, which the script also drops.
- It keeps `asset.isFavorite`, the upstream Immich column that holds each owner's favorites, and drops `asset_favorite`, the overlay Gallery uses so each space member can favorite independently. On a database last run by a Gallery release that had removed the column, it first restores the column and fills it from the overlay, for the asset's owner only. Favorites belonging to anyone else (for example, a shared-space viewer who favorited another member's photo) have no equivalent in plain Immich's single-favorite-flag model and are discarded. Your own favorites on your own assets are preserved.
- It deletes pets: their people, the faces detected on them and their recognition data. Without this they would show up as people.
- It deletes rule memories, which the Immich mobile app cannot read.
- It moves private photos to their owners' Locked Folders, out of every album and share link, unless you chose to leave them as ordinary photos, and drops the private mode tables `asset_private`, `asset_private_audit`, `session_private_unlock` and `user_private_mode`.
- It drops the record of each photo's [Spatial Scene](/features/spatial-scene) depth map, and the per-photo choices of whether to offer it. The depth maps themselves, named `<asset id>_depth.png`, stay in the thumbnails folder, where Immich ignores them. They can be deleted.
- It undoes video trims: the full-length video comes back, and the trim and its trimmed video and thumbnails are no longer referenced. On a database last run by an older Gallery release, which stored the trimmed length as the video's duration, it also restores the original duration. Those files stay on disk. The blurred placeholder Immich shows while a thumbnail loads is cleared and rebuilt from the original by the nightly missing thumbnails task.
- It undoes photo adjustments (exposure, contrast, saturation and invert), which Immich has no equivalent for. Crops, rotations and mirroring stay. The adjusted thumbnails are no longer referenced and stay on disk; Immich's nightly missing thumbnails task rebuilds them from the remaining edits, or from the original when the adjustment was the photo's only edit.
- It removes from share links every photo the link creator could not share in plain Immich. The creator keeps their own photos, and a partner's photos only while that partner still shares with them, the partner's account is not deleted, and the photo is not archived or locked. Gallery hid the other photos once they left the space; Immich would keep showing them. Links left with no photos are deleted.
- It deletes album links made from a space to albums the link creator neither owns nor was added to as an editor, the same rule Immich uses for sharing an album. Being a member of the space is not enough: Immich does not know about spaces. Album links made outside a space are kept.
- It removes Gallery-only settings rows from `system_metadata` and Gallery-only permissions from API keys.
- It drops the Gallery-only functions and triggers that reference the dropped tables.
- It strips every Gallery setting out of the `system-config` row in `system_metadata`, including the classification categories, and Gallery's memory type choices out of each user's preferences.
- It deletes the sync checkpoints of Gallery's own sync streams from `session_sync_checkpoint`.
- It resets the `jit = off` setting Gallery puts on the database to the PostgreSQL default.
- It drops Gallery's own migration history table, `gallery_migrations`, and deletes fork rows from `kysely_migrations` (where older Gallery versions recorded them) and `migration_overrides`, so upstream Immich's migrator does not see them as unknown migrations.
- Where needed, it rolls back upstream migrations that Gallery pulled in after the currently supported Immich tag. Gallery may be rebased onto upstream commits newer than the Immich release you switch back to, so the script also removes those migration rows and reverses their schema changes before vanilla Immich starts.

The script header documents each step in detail.
