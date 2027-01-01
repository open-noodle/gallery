# Hungarian for the Android app

**Status:** implemented · **Scope:** strings (`i18n/gallery/hu.json`) · **Discussion:** #1705

## Problem

With the app in Hungarian, Immich's own text is translated and Gallery's is English. The four location notices were translated, but from before
their English was reworded (#1445, #1448): they did not say that the location is not sent to the server.

## Change

Every text of the overlay that the Android app reads is in Hungarian, and the four notices follow the current English. Most of the iOS app's texts are among
them. The rest of iOS, the web app and the admin pages have pull requests of their own.

- Informal address, as in Immich's Hungarian, and its words where it has them ("Képtár", "Idővonal", "Lomtár", "köteg").
- A space is a "tér". Its suffixes come naturally ("a térben", "térhez"), and storage is "tárhely", so nothing clashes.
- After a number the noun is singular, so both plural branches usually read the same. Both are kept, as in the English.
- Sentences are arranged so that names and numbers need no suffix, because it would depend on the name's vowels.

The web app (#1742) and the iOS app (#1743) went in first, so this change completes Hungarian and makes it a maintained language (#1705): `AGENTS.md`,
`fork-locales.ts` and the tests that look for missing texts list it.

## Tests

`StringsTest` renders a Hungarian text of the overlay. It also parses every text of every language, and `DisclosureCopyTest` checks the notices.
