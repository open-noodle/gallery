# Upload selected photos from an iPhone album

In Collections → On this device, an iPhone user with automatic backup off
could browse an album but could not upload several photos at once (#1603).
The Android app already supports this workflow.

## Selection and upload

A tap opens a photo. Touching and holding a photo starts selection. The
album uses the existing selection bar and manual upload queue, so the user
can select all or clear the selection without changing backup settings.

| Context | Selection | Upload |
| --- | --- | --- |
| Device album with local photos selected | Enabled | Queue the selected local photos together |
| Mixed selection | Enabled | Skip the photos already on the server |
| Only server copies selected | Enabled | Hidden |
| Read-only mode or album preview in Backup | Disabled | Hidden |

The upload action filters out rows with a remote ID before it calls the
queue. Uploading photos leaves automatic backup settings unchanged.
Clearing the selection leaves the album open.

## Compatibility

This uses the existing device album timeline and upload API. No server,
sync, database or permission changes are required. The selection bar is
optional so lists that only display photos keep their existing behavior.
