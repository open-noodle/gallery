# Texts of the web app that no translation reached

**Status:** implemented · **Scope:** web, Gallery's own pages

## Problem

Some texts of Gallery's pages were written into the code, so they are English in every language: "10d ago" in a space's activity, its members and the table of
spaces, "3 new · since Mar 8" above new photos, "Storage Migration" in the admin menu, "No matching photos" on the map. Dates in a space's activity follow the
browser's language, not the app's.

Counts were put together from a number and a heading: "1234 Photos", "1 Members". That is wrong for one, and in languages where the word depends on the number:
"5 Фото" fits, "5 Участники" does not, and Hungarian wants "3 tag", not "3 Tagok".

## Change

- **How long ago:** `Intl.RelativeTimeFormat` in the app's language, in its short form. English reads as before. A time ahead of this computer's
  clock counts as now.
- **Dates** in the activity and above new photos are written in the app's language, as the month cards of the timeline are.
- **Counts** use the plural texts that already exist (`space_album_photo_count`, `spaces_member_count`). In English "1234 Photos" becomes "1,234 photos".
- **Fixed texts** use the texts that already exist. Only "Storage Migration" needed a new one, `admin.storage_migration`, in English and the ten maintained
  languages.

## Not included

- Immich's own pages have a few fixed English texts too, such as the queue cards. They belong upstream.
- Counts on the face cleanup pages ("40 faces") are also a number and a word. They need new plural texts in every language.

## Tests

Each place has a test in a language other than English, or with one photo and one member. All failed before.
