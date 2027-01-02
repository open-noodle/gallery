# Hungarian for the web app

**Status:** implemented · **Scope:** strings (`i18n/gallery/hu.json`) · **Discussion:** #1705

## Problem

With the web app in Hungarian, Immich's own text is translated and Gallery's is English: Spaces, Library Cleanup, the import, the command palette, the filters
and Gallery's part of the admin pages.

## Change

Every text of the overlay is in Hungarian that the web app reads or that no app seems to read, 1,271 in all. The Android app's texts are in #1733, and some of
them show on the web too. The texts only the iOS app reads follow in a pull request of their own.

- The words are those of #1733: a space is a "tér", Cleanup is "Rendrakás", and people are addressed informally.
- On the page for cleaning up faces, a cluster is an "arccsoport", a flagged face is "gyanús", and to apply is "végrehajtás".
- After a number the noun is singular, so both plural branches usually read the same. Both are kept, as in the English.
- The example prompts of the auto-classification stay English, because the model understands English best.

Hungarian becomes a maintained language (#1705) in a pull request of its own, once every text is translated.

## Tests

`hungarian.spec.ts` compares the values and tags of every Hungarian text with the English and renders a few of them.
