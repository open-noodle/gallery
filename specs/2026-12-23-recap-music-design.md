# Music under the recaps

A recap can play one of five short loops. It builds on `2026-12-23-recaps-design.md`; the same files and rules are meant
for the films and collages that come later.

## Decisions

### Made for Gallery

The loops were synthesised for this project (`tools/recap-music/` makes them again, not byte for byte), so there is no licence, no attribution and nothing to
download from anyone. Commercial or "royalty free" tracks would tie an AGPL project to terms that forbid handing the
files on. A user's own song is left for later: it needs a file picker, and a second player for files too long to hold in
memory.

### Off until it is turned on

The first recap is silent. The choice is then kept per device (`localStorage`, `UserDefaults`, `SharedPreferences`), not
per account: a phone in a meeting and a living room TV want different answers. On the iPhone the silent switch is
respected. On both phones another app's music gives way while the recap plays.

### One set of files

`web/src/lib/gallery/recap/music/` holds the MP3s and `tracks.json` (id, tempo, length in samples). The Android build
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
