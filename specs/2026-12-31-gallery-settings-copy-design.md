# A copy of Gallery's settings, put back at start

## Problem

Stock Immich keeps only the settings it knows. Its first settings save on a Gallery database rewrites the `system-config`
row without any Gallery value. The next Gallery start compared the stripped row with what it had recorded before, and:

- `ClassificationService.onConfigInit` took every category as removed: it deleted all `Auto/<name>` tag links and moved the
  photos those categories had archived back to the timeline.
- `PetRecognitionService.handleModelSwitch` took the default model as a switch, if the admin had chosen another one, and
  deleted the recognised pets with their names.

Leaving out the deletion at start does not help. The nightly pet job makes the same comparison (its drift check), and the
next settings save compares the categories again.

## Change

`system_metadata` has a second row, `gallery-settings-copy`, with the values at `galleryConfigPaths` as the
`system-config` row stores them, so only what differs from the default. `{}` is a valid copy and means that everything is
at its default. The code is `server/src/gallery/utils/gallery-settings-copy.ts`.

- **On every save** (`updateConfig`, one line there) the copy is written first, then the row.
- **At start**, in the API and the microservices worker, right after the migrations and before job workers start:

| The row                        | The copy  | What happens                                            |
| ------------------------------ | --------- | ------------------------------------------------------- |
| has a Gallery value            | any       | the copy is made equal to the row                       |
| has none                       | is absent | the copy is written as `{}`                             |
| has none                       | is `{}`   | nothing, everything is at its default                   |
| has none                       | has some  | its values are added to the row; Immich's changes stay  |

The restore must not wait for `SystemConfigService` (priority 100). `QueueService` starts the job workers at -190, so a pet
job left in the queue could read the stripped row.

An `immich-admin` command that saves settings before the first start does not run the start code, so `updateConfig` makes
the same check and adds the lost values to what it saves.

## Decisions

- **Config file and environment variables.** The copy works the same with them. Since Immich 4.0 the row still applies for
  every setting that the file does not set, and a save writes it. The copy is taken from the row, so a value from the file
  or the environment never enters the database.
- **A row with some Gallery values is left alone.** Only Gallery can have written it.
- **Defaults that change between releases.** The row stores no value that equals the default, and neither does the copy. A
  restored setting behaves as if Immich had never run.
- **Two workers at once.** Both make the same change, under the `GetSystemConfig` database lock.
- **The maintenance worker** reads only the external domain and runs no `ConfigInit`, so it does not restore.
- **A migration that renames a Gallery setting** has to rename it in both rows.

## An older Gallery in between

A release without this code neither reads nor writes the copy. After a rollback and a new upgrade:

- It saved other Gallery settings: the row has Gallery values, and the copy takes them over.
- It ran on a row that has no Gallery value left, because Immich or an admin reset everything. We cannot tell these two
  apart, so the copy is put back. That deletes nothing: old categories return and apply to new photos. An admin who wanted
  them gone removes them again. The tags and pets that the older release had already deleted do not come back.
- One value is not put back: the pet recognition model, if `pet-recognition-state` names another one. Only Gallery writes
  that state, so it shows that the older release has already switched. Switching back would delete the pets named since.

## What each side sees

| Pairing                    | Effect                                                                                                     |
| -------------------------- | ---------------------------------------------------------------------------------------------------------- |
| Stock Immich on the database | never reads the row; its settings work as before                                                         |
| Leaving Gallery            | `revert-to-immich.sql` deletes the row                                                                     |
| Apps and API               | no change                                                                                                  |

Not covered: the per-user memory type choices (`memories.types` in the user's preferences), which a save of the user's own
settings in Immich still erases, and a trial that began on a release without the copy.

## Tests

- `server/test/medium/specs/gallery/gallery-settings-copy.medium.spec.ts` runs the real services over the stripped row.
- `.github/scripts/revert-to-immich-data.sh` does the trip with a real Immich: a tagged and archived photo and its category
  must survive the settings save.
- `server/src/schema/revert-to-immich.spec.ts` fails when the revert script misses a Gallery-only `system_metadata` row.
