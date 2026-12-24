# Create: a sentence or a selection becomes a collage

**Create** is a page on the web where photos become something new. It starts from one of three places: a sentence ("Ben
at the beach last summer"), one of today's memories, or photos somebody selected. This first part makes collages. Films
with music, the native apps and creations the server suggests build on it later.

## Decisions

### The sentence is read by rules, on the server

`POST /search/describe` takes the sentence and returns a title, what it understood and up to 60 photos, 24 by default.
It looks for names the viewer's own search offers (people, cities, states, countries), then dates, then "favorites".
What is left over goes to the smart search, which already compares words with pictures.

No language model. One on the server would be a new and large download for every self-hosted machine. Those in phones and
browsers (Apple's, Android's, Chrome's) exist on some devices only and would each understand something else. Rules give
the same answer in every client, take no time, and can say exactly what they used. A model in a client can later turn
free text into the same kind of sentence without a change here.

Tried on 23 December 2026 with Apple's model on a Mac and 21 sentences: it is good at telling who, where and what apart in
loose wording, and bad at dates. It put "last summer" and "five years ago" in the wrong year, and added times nobody asked
for ("sunsets" became "sunsets, last month"). So dates stay with the rules in any client, and a model may only point at
words that were typed.

Times counted from today are understood too: "three years ago" is that calendar year, "the last five years" goes back
from today to the day, "the summer before last", "since 2015" and "2015 till now" mean what they say, and "2019 or 2020" is
both. "Around 2019" is 2019.

The words for dates are written out for the ten languages the app is maintained in. In another language names and years
still work, and the rest is searched for as it is. English is always understood too.

### It says what it understood

Each part comes back with the words it was found in and whether it was used, and the page shows them as chips. A name
that fits several people is not guessed: the answer lists them and the page asks. Without machine learning the leftover
words are shown as not used instead of being dropped in silence. An ordinary word that is also a city (Nice, Bath) needs
its capital letter, and a month that is also a word or a person's name needs a year or "in" next to it.

If no photo fits everything, the photos of each person and each place are used instead: "Anna and Ben in Paris and London"
rarely means one photo with all four.

### The photos are a spread, not the top of a list

The first few photos of the answer are meant to fill a page. So the best photo of each stretch of time comes before a
second one of the same moment, and any number of photos from the start is a sensible choice.

### It sees what the viewer's search sees

The service asks `SearchService` for everything and has no query of its own, so it cannot widen anything. A place only
somebody else has photos of is not even recognized. `describe-viewer-matrix.medium.spec.ts` holds the truth table.
Shared links are refused.

### The preview is the saved photo

One function draws a collage at any size (`collage-draw.ts`). The page shows it small and saving draws it again, 3200
pixels on the longer side, from the large versions of the photos. Nothing is drawn by the server: the browser has the
photos already, and what is saved cannot look different from what was seen.

The result is uploaded like any other photo, dated now. The photos in it are not changed. The arrangement is not kept, so
a saved collage cannot be opened for editing again. That would need a table of its own and is worth it only if people
ask for it.

### Layouts

Three grids for each number of photos from two to six, then prints, a photo booth strip and portholes. The page starts with
the grid that cuts the least off these photos and puts each photo in the frame that suits it. Choosing another layout
does that again; swapping two photos by hand stays until then.

A page stays at six photos: more are too small on a phone.

### The same collage on the phones

The iPhone and Android apps work out frames, crops and drags themselves, so that a drag follows the finger. The three
versions (`collage.ts`, `Collage.swift`, `Collage.kt`) must agree, or a collage would change with the device it is made
on. The web exports what it computes to `gallery-android/fixtures/collage`, and all three replay it. A layout added to one
of them fails the others' tests.

A finished collage goes the way of a picture shared into the app from another one: the uploader both apps already have,
with its retries and its place in the list of uploads. It is not written to the phone's own photo library.

### The phone's own model is an extra

The apps send the sentence to `POST /search/describe` as the web does. Only if a long, loose remainder is left does the
phone's model, where there is one, copy out the words that name something visible, and the server is asked again with
those in `look`. A word that was not typed is dropped, so the model cannot add anything, whatever the sentence tells it.
Dates stay with the server's rules, because the model gets them wrong. Without a model, when it takes longer than four
seconds, or when its words find fewer than two photos, the first answer stands, so no phone is without the feature.

"Long" is three words or more. The model answers in about half a second, and it is not asked for "red car".

On the iPhone this is Apple's `SystemLanguageModel`. On the Mac it was tried on, it knew eight of the ten languages, not
Polish or Russian. Android's counterpart (ML Kit GenAI, on some newer phones) needs a Google library, and the app has none
so far. That is the maintainers' decision, so Android uses the server's rules alone for now.

## Upstream files

Two hooks: the item in `UserSidebar.svelte`, and one line in the selection menu of the Photos page.

## Which versions see what

The endpoint is new and no response changes. Older apps, stock Immich apps and the Flutter app see a collage as the photo it
is. The native apps say that a server without the endpoint cannot describe photos; picked photos and memories still work
there. A server from before `look` ignores it and answers as it does for the web.
