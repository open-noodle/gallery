# Saved people collections

The People page on the web, iOS and Android lets the viewer save a group and reopen it in Photos. For example, a collection
of Alice and Bob includes a photo with Alice, Bob and Carol. A photo of Alice alone does not qualify.
This is independent of the time-limited People Together memory and never merges profiles.

## Groups on the People page

The plus button in the page toolbar opens a picker. The first saved group adds a row above the
individual profiles. Each group has a landscape cover and a name overlaid at the bottom. A tap opens
Photos with every member selected. On mobile a long press offers removal with confirmation. On the
web the remove button is available on touch, hover and keyboard focus.

Each visible card requests one recent match through `POST /search/metadata` with all the saved
person filters, timeline visibility and shared spaces enabled. The web also applies the active
library view. The cover uses the normal asset thumbnail endpoint. A missing match or failed cover
load leaves the group accessible, with profile pictures or a group icon. There is no stored cover
that might outlive sharing access.

The native apps keep the server's filter token for each selected person. When a list is incomplete
or a profile has disappeared, opening a group still sends its full filter. Removing a missing
participant from a search could show unrelated photos.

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

The response field is optional. New web, iOS and Android clients hide collection controls when older Gallery or stock
Immich servers omit it. Older Gallery and stock Immich clients ignore the additional preference, and their
partial updates on Gallery preserve it. There are no new sync entity types, database objects or migrations.
A server predating the preference can discard it on a later settings write after a downgrade.

The retired Flutter app has no new People UI. The release card and image in its existing feature
message catalog feed Android's What's New assets and parity checks.
