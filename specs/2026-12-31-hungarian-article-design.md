# "a" or "az": the Hungarian article in texts with a number or a name

**Status:** implemented · **Scope:** both native apps, two texts of the web · **Discussion:** #1705

## Problem

Hungarian has two forms of "the", by the sound that follows: "a 132 fotó" (százharminckettő), but "az 1001 fotó" (ezeregy); "a Béla", but "az Anna". A translation cannot
know the number or name that will be filled in. So it says "a(z)", as Hungarian software often does, which is correct and ugly, or it goes around the article. ICU messages
cannot help: a plural knows single numbers and `one`/`other`, no ranges and no names.

## Change

A Hungarian translation says `a(z) ` before a placeholder. When the text is filled in, "a" or "az" takes its place, and "A" or "Az" that of `A(z) `.

- **Before a number,** by its whole part: "az" if it begins with 5 (öt, ötven, ötszáz, ötezer), or with 1 and has 1, 4, 7, … digits (egy, ezer, egymillió). Otherwise "a".
- **Before a word,** by its first letter: "az" before a vowel, with or without an accent.
- **Quotes, brackets, tags and pictures** before it are passed over: "az „Erdély” album".
- **Where it cannot be told,** as before a name in another script, "a(z)" stays.
- **Only what the translation says is replaced,** never an "a(z)" inside a name.
- **Only in Hungarian.** Other languages do not run it.

**Known limits:** abbreviations read by their letters ("az SMS", "az MTA") and names with a silent first letter come out wrong, as do words that begin with a y said as i.

## How

- **Both apps:** `Strings` marks the article with a private-use character when it reads the pattern, as it already does with tags, and puts the right one after formatting
  (`HungarianArticle`). These characters are taken out of the values. So it works for every text, Immich's own included ("Hozzáadva a(z) „{album}” albumhoz").
  Two texts of the backup, which avoided the article until now, use it ("Mind a 132 fotó mentve van").
- **Web:** `withArticle($t(…), $locale)` at the two of Gallery's texts that have an article before a number ("See all" in the search box, and moving a whole face group). It replaces
  the first `a(z)` of the finished text, which is always the translation's.

## Why not something else

- **All texts of the web:** `$t` comes from svelte-i18n and is used in several hundred files. Changing what it returns is a bigger step than two texts are worth.
- **A plural branch for each number:** ICU has no ranges, and it would do nothing for names.
- **Nothing:** "Mind a(z) 5 megtekintése" is understood. This is a matter of polish.

## Tests

`gallery-android/fixtures/hungarian_article` holds the cases, and both apps and the web replay it. Android also compares the rule with the numbers written in words by ICU, up to
9 trillion. The texts are tested where they are filled in, on all three.
