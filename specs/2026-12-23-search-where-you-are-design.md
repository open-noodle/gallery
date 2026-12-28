# Search searches the page you are on (native apps)

Status: built for iOS and Android together, 2026-12-23.

## The problem

Search in the dock means "search what I am looking at" on an album, a space, a person or a place, and on the Albums, Spaces, People
and Places lists. On every other page it closed the page and opened a search of the whole Library on the Photos tab. The map was the
worst of these: looking for a city on the map took you away from the map.

The cause was the same in both apps. One function decides what Search does on a page (`PageSearch`), it knew a fixed list of pages, and
its fallback for the rest was "the Library". A page added later fell into that fallback without anybody deciding it.

## What each page does now

| Page | Search | Matches |
| --- | --- | --- |
| Map | narrows the map | city or country |
| Memories (all, or saved) | narrows the list, reading the pages not read yet | the title a card shows |
| A space's albums, or a folder of them | albums in every folder of the space, as its own field did before | name and description |
| Shared links | narrows the list | title and description |
| Partners | narrows both lists | name and email |
| A folder | narrows its folders and its photos | folder name, file name |
| Albums on this device | narrows the list | the name a card shows |
| A person of a space (iOS) | searches that person's photos, as Android did already | the server's search |

All but the last are *list searches*: they run on the phone, work offline, and use the matcher the four existing lists use (every typed
word, one typo, no accents). A space's albums keep their own rule, which was substring matching on both apps.

### Pages where Search still opens the Library

- **Trash, a partner's photos, a device album, the locked folder.** These are photos, so a list search would not do, and the server's
  search has no scope for them. They need a server change first.
- **One photo, one memory, one shared link, an album's activity, the members of a space, forms, Cleanup, Backup and the settings.**
  There is nothing on them to narrow.
- **The Library's first page.** It is a menu; searching everything is what it should do.

### Reaching Search on Android

The iPhone keeps its tab bar over every page. On an Android phone a page covers it unless the page asks for the dock, and only albums,
spaces and a space's albums did, so the list pages had a search and no button to open it: People and Places before this change too.
Every page in the table, and People and Places, now asks for the dock through `dockedListRoom` (`ListSearching.kt`), which also says how
much room the dock, or the field while searching, takes at the bottom. A new list page calls it once. A phone lying down has its rail
instead.

While the keyboard is up, what stands in the middle of a page ("No results") moves to the middle of what is left of it (`aboveDock`), and
the map's zoom and location buttons go where the map is too short for them; they would cover the settings button.

Pages of photos ask through `dockedPhotosRoom` (same file), which also puts their Years, Months and All in the dock: Favorites, Videos,
Archive, Recently added, Recently taken and a place. A person's page asks for the dock too. The search icon a person's page had at the top
in both apps is gone: it searched the Library with that person chosen, beside a Search that searches the page. The person's header and
videos stay while the page is searched, so nothing moves when Search opens.

Both `PageSearch` functions now name every route and have no default branch, so a new page does not compile until somebody decides.

## The map

What is typed is matched against the distinct city and country names of the photos on the map. That gives a **set of names**, and
everything on the page is narrowed by that one set: the pins and clusters, the count, the places in sight and the photos listed.

- The photo list is a database query and the pins are in memory. Matching names once and passing the set to both is what keeps them the
  same photos; matching twice, in SQL and in the app, would drift.
- `nil`/`null` means nothing is typed and shows every photo, those without a place name too. An empty set means nothing matched and
  shows none. They must not be confused.
- The set is part of the timeline's scope (`TimelineScope.Map.places`, `MapTimeline`'s `places`), not of the map's filter. The filter is
  saved between visits; a search is not.
- The pins narrow at every letter. The camera waits until typing rests for 200 ms, then goes to what was found. When the text is
  cleared or the search closed it goes back where it was. Moving the map by hand in between is not undone by further letters that name
  the same places.
- A word that is no place says "No places match" and offers **Search everywhere**, which opens the Library's search with the words typed.

**Why not search the content of photos on the map ("dog")?** `GET /gallery/map/markers` takes filters such as people, tags, camera and
city, and no free text. Answering "dog" on the map needs smart search to return coordinates, or the marker endpoint to take a query.
That is a server feature with its own design. Search everywhere is the honest answer until then.

## Pairings

No server change and no new request. Old and new servers, and a stock Immich server, behave the same: every match is made on data the
app already has. A stock server names cities and countries as Gallery does. Older apps are unaffected.
