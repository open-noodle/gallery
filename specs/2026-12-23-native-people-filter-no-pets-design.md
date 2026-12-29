# No People / Pets choice where there are no pets

Discussion #1426, part 3. On the native apps' People pages, everybody's and a space's, the All / People / Pets choice shows only
while there is a pet or a choice to undo. Without pets, All and People list the same people and Pets lists nobody.

## Before

iOS always showed the row on a Gallery server. Android always showed the filter button there, and the row while searching. That
followed `specs/2026-09-04-people-pets-filter-parity-design.md`, which kept the Pets option so that the control would not change
under the user, and called that reviewable. The people picker of the native search already hides its choice by the rule below
(`PeopleSheet.showsType`); the People page now follows it. The web and the Flutter app are not changed.

## Rule

| Gallery server | choice | a pet is known | shown |
| --- | --- | --- | --- |
| no | any | any | no |
| yes | All | yes | yes |
| yes | All | no, or not known yet | no |
| yes | People or Pets | any | yes |

- **The choice is never reset.** It is one for all people pages, so a space without pets can open on Pets. The row is then there,
  above today's empty state, and goes once All is chosen.
- **A pet is known** when the page's own list has one, or the server's list of pets does.

## A pet the list of everybody does not have

The server leaves a pet without a name out of the unfiltered list while it is on fewer photos than the user's minimum (3 by
default), and waives that in the pets' list. Deciding from the first alone would hide the only way to such a pet. So when the
server's unfiltered list has no pet, the page asks for the pets' list too, once and quietly, through the lists' usual cache.

- A library with a pet in the unfiltered list asks nothing more.
- The Library's shelf of people never asks.
- Without the server, the copy of that list on the device counts. The people synced to the device are not told from pets, so
  they say nothing.
- If it cannot be read, no pet is known.

## Version pairings

| Pairing | What the user sees |
| --- | --- |
| New app, Gallery server | the rule above |
| New app, older Gallery server that ignores `type` | the same: its answer is everybody, and only those marked as pets count |
| New app, stock Immich | no choice, as before, and no request for pets |
| Older app, any server | as before; the server is not changed |

No string, setting or endpoint is added.
