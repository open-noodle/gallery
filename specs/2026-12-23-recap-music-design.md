# Music under the recaps

A recap can play one of five short loops. It builds on `2026-12-23-recaps-design.md`; the same files and rules are meant
for the films and collages that come later.

## Decisions

### Made for Gallery

The loops were synthesised for this project (`tools/recap-music/` makes them again, not byte for byte), so there is no licence, no attribution and nothing to
download from anyone. Commercial or "royalty free" tracks would tie an AGPL project to terms that forbid handing the
files on.

### A song of one's own

A music file from the device can be chosen next to the loops. It never leaves the device: nothing is uploaded, and
another device does not have it.

- Web: the file is kept in IndexedDB, because the Cache API needs HTTPS, which many home servers do not have. An audio
  element plays it; decoded for the audio context, a song would take a hundred megabytes.
- iPhone: a copy in Application Support, left out of backups. The original may be in a cloud or go away.
- Android: the file stays where it is and the app keeps the permission to read it.

One song at a time; the next takes its place. A file that cannot be played is not kept, and the list says so. Its beat
is not known, so the pages keep their five seconds.

### Streaming services: what plays, keeps playing

With "No music" a recap makes no sound and takes nothing from other apps, so whatever Spotify, Apple Music or
any other app is playing goes on under it. The list says so at "No music". That works with every service, without an
account or a key, and is as far as their rules let us go (read in December 2026, not legal advice):

- **Spotify**: its developer policy forbids syncing its recordings with visual media and names slideshows.
- **YouTube Music**: YouTube does not allow separating sound from video, or playing it in a player one cannot see.
- **Amazon Music**: its web API is a closed beta.
- **Deezer**: its native SDK is no longer supported.
- **Tidal**: has a player SDK; whether full songs are open to any app is not confirmed.
- **Apple Music**: MusicKit could play it for subscribers on iPhone, Android and the web, with a key from the project's
  Apple developer account. App Review Guideline 4.5.2 sends apps that play "a specific song at a particular moment", or
  save music into a video, to the rights holders. That doubt is too much for a feature only subscribers could use.

So no streaming service is built in, and none of them may end up in a saved film.

### It starts by itself

A recap nobody has changed begins with "Big Finish": the music is half of the mood, and hardly anyone would look for it
behind a button. This was first built the other way round, silent until a loop was chosen, so that nobody is surprised in
a quiet room. Three things keep that small: the button that stops it is on every page, "No music" is a choice that is
kept, and the iPhone's silent switch is respected.

Where another app is already playing, a recap nobody has changed stays silent. Music somebody chose does play, and the
other app gives way while it does. A browser does not tell whether something else plays, so the web always begins with
music. Opened from a link, it is silent until the first tap or key, because browsers do not allow more.

The choice is kept per device (`localStorage`, `UserDefaults`, `SharedPreferences`), not per account: a phone in a meeting
and a living room TV want different answers.

### One set of files

`web/src/lib/gallery/recap/music/` holds the MP3s and `tracks.json` (id, tempo, length in samples, after how many
beats a page turns, and the set a loop is folded into). The Android build
copies them, the iPhone app has the same files and a test that compares them byte for byte. The apps do not ask the
server for them, so music works with every server that has recaps, and offline once a recap is open.

MP3, because Chromium and Firefox builds without the proprietary codecs cannot decode AAC.

### Without a gap

A file is its loop plus half a second more of the same, and the loop is a whole number of samples. Any stretch of
exactly `samples` samples therefore leads into itself. The players cut one out a quarter of a second in, past whatever
silence the decoder adds at the start, which differs per platform:

- Web: `AudioBufferSourceNode` with `loopStart` and `loopEnd`.
- iPhone: the cut as WAV in memory, played by `AVAudioPlayer`.
- Android: the same, played by ExoPlayer, which also handles calls and headphones that are pulled out.

A test on each platform that can decode checks that a loop's end leads into its start.

### Pages turn on the beat

A page stays about five seconds. With music it ends on the nearest second beat, counted from where the loop is when the
page begins, so a page turned by hand does not put the rest out of step. The difference is less than a second.

Holding or pausing the recap pauses the music. While the picker is open it is the other way round: the pages wait and
the music is heard. It goes on under the last page and ends when the recap is closed.

## Which versions see what

Nothing reaches the server and no response changes. An app without music shows the same recap in silence.
