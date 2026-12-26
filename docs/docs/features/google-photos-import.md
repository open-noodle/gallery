# Google Photos Import

Gallery imports a Google Photos Takeout export straight from the web app. The importer runs in your browser: it reads the archives or Takeout folder you add, matches Google's metadata sidecars to the media files, and uploads each item through the normal upload API. It can recreate albums from the Takeout folders too.

## Get your photos from Google

1. In [Google Takeout](https://takeout.google.com), choose **Deselect all**, then tick only **Google Photos**.
2. Choose `.zip` as the file type and 50 GB as the size, so there are fewer files to download. `.tgz` works too, but takes longer to read.
3. Wait for Google's email. An export can take hours, sometimes days.
4. Download every part. You don't need to unzip them.

Metadata for a photo can be in a different part than the photo itself, so add all the parts to the same import.

## Import flow

Open **Import** in the web app.

1. **Add files**: drop your `.zip` or `.tgz` files or an extracted Takeout folder anywhere on the page, or select them. Each one is read as soon as you add it, and can be removed again. If a numbered part seems to be missing, Gallery names it.
2. **Review**: check the number of photos, videos, locations, favorites and archived items, see which items have no date, and choose the albums to create. You also choose whether to import favorites, archived state and descriptions.
3. **Import**: Gallery uploads the items one by one, then fills the albums you selected.

You can use the rest of Gallery while the import runs. A small panel shows its progress on every page. Keep the browser tab open until it finishes.

When the import is done, Gallery lists every photo and album that failed, with the reason. **Retry failed** tries only those again.

## Pause, stop and resume

- **Pause** holds the import until you resume it.
- **Stop import** ends it after the current item. You can still continue it while the tab stays open. Albums are filled at the end, so a stopped import has not filled them yet.
- If the tab was closed, open **Import** again and add the same files. Photos that were already uploaded are recognized and not uploaded again.

## Preserved metadata

When a matching Takeout sidecar is available, Gallery imports:

- original taken date
- GPS coordinates
- description
- favorite state
- archived state
- album membership derived from Takeout folder names

If an item has no date metadata, Gallery warns you at the review step and falls back to the file date when uploading.

## Album detection

Takeout albums are detected from paths shaped like:

```text
Takeout/<Google Photos root>/<Album name>/<file>
```

Gallery recognizes localized Google Photos root folders such as `Google Fotos` and `Google フォト`, alongside the English `Google Photos`. Non-English Takeout exports therefore keep their album structure through the scan.

Auto-generated Takeout folders like **Photos from 2023** are listed separately, and not selected by default. Every photo is imported, whether or not its album is selected.

If you already own an album with the same name, the photos are added to it instead of to a second album, so an import can be repeated safely. Such albums are marked in the review step. When yours is shared, the people it is shared with will see the added photos: deselect the album if you don't want that.

## Sidecar matching

Google has changed Takeout sidecar naming several times. Gallery matches the common forms, including:

| Sidecar shape                                      | Example                                                              |
| -------------------------------------------------- | -------------------------------------------------------------------- |
| Classic appended `.json`                           | `IMG_1234.jpg.json`                                                  |
| 2024+ supplemental metadata suffix                 | `IMG_1234.jpg.supplemental-metadata.json`                            |
| Truncated supplemental suffixes                    | `IMG_1234.jpg.supplemental-me.json`                                  |
| Duplicate-index variants                           | `IMG_1234.jpg(1).json`, `IMG_1234.jpg.supplemental(1).json`          |
| Sidecars missing the media extension               | `Peanut Butter Balls.supplemental-metadata.json`                     |
| Edited copies sharing the original sidecar         | `IMAG0061.JPG.supplemental-metadata.json` plus `IMAG0061-edited.JPG` |
| Localized edited suffixes confirmed by Google data | `-edited`, `-modifié`, `-bearbeitet`, `-modificato`                  |

A sidecar is only matched to media files in the same folder. Non-Takeout JSON files such as `metadata.json`, `print-subscriptions.json`, shared album comments, or JSON from other Takeout services are ignored.

## Duplicate behavior

Before uploading a photo, Gallery checks whether your library already has the same file. If so, it is not uploaded again and counts as **already in library**. It can still go into the selected albums.

If that file is in your trash, it counts as **in your trash** instead. It stays there, and is deleted for good when the trash is emptied, so restore it if you want to keep it.

## Limits

- The import runs in the browser, so very large Takeouts are limited by browser memory and tab lifetime.
- Large videos are unpacked to your computer's disk while they upload, so leave a few GB free. Private browser windows can't do that and fail on videos over about 2 GB.
- A `.tgz` file can only be read from start to finish, so continuing or retrying an import may have to read it again up to the photo it needs.
- Uploads run one at a time, and closing the tab stops the import.
- Live Photo edge cases, where the video sidecar uses a different duplicate index than the still photo, may still need manual review.
