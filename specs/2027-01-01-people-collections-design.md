# Saved people collections

The web People page lets the viewer save a group and reopen it in Photos. For example, a collection
of Alice and Bob includes a photo with Alice, Bob and Carol. A photo of Alice alone does not qualify.
This is independent of the time-limited People Together memory and never merges profiles.

## What persists

The viewer saves a name and the Photos filter tokens in `people.collections` on their own preferences.
These are personal display preferences, like the existing face threshold. They have no asset rows,
thumbnail paths, permissions or background jobs. Names are editable when saving and remain as entered
if a profile is renamed. Removing a collection changes only the preference.

The preferences API replaces the list when supplied, including clearing it with `[]`. An omitted field
leaves it alone. As with other list preferences, concurrent edits to the list are last-write-wins.
The limit of 100 lists of 2–20 profiles with names of 1–100 characters bounds the preferences payload and
the length of timeline URLs. The same set in a different order is a duplicate. A bare personal UUID and
its `person:` token compare equal. A `space-person:` token stays distinct.

## Visibility

| Surface | Read | Write |
| --- | --- | --- |
| My preferences | Saved groups or an empty list | Replace my own list |
| Admin preferences for a user | Field omitted | Collection field ignored |
| Photos | Current viewer’s timeline with all selected filters | No writes |

Saving a filter makes no claim that its tokens exist or are accessible. Each open goes through the normal
Photos scope, including the viewer's library view and shared spaces. A lost or deleted profile yields no
matches instead of silently dropping a filter. The viewer can remove the collection even if no people remain.
Photos recognized later appear on the next open. A video matches at asset level, so two people can appear
at different times within it.

## Compatibility

The response field is optional. New web clients hide collection controls when older Gallery or stock
Immich servers omit it. Older Gallery and stock Immich clients ignore the additional preference, and their
partial updates on Gallery preserve it. There are no new sync entity types, database objects or migrations.
A server predating the preference can discard it on a later settings write after a downgrade.
