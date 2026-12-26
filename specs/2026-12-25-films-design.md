# Films: photos with music, as a video

A film shows 3 to 30 photos, each moving slowly, with music and a title, and is saved as an ordinary video. It is the second
thing [Create](2026-12-23-create-design.md) can make, after collages.

## Decisions

### The server makes the video

A browser cannot write an MP4 reliably, and the two apps would each need their own code for it. The server has ffmpeg, so
all three get the same film. The client shows a live preview and sends the recipe.

It is a job. A 28-second Full HD film took 6 seconds with two threads on a fast laptop; a small home server needs minutes,
and a proxy in between gives up after one. The client asks how far it is, and the film arrives in the timeline like an upload.
It runs in the Editor queue: in the one for video conversion it could wait for hours behind an import.

### The client sends the music and the title

- **Music:** one of Gallery's loops or a song file of one's own, or none. The clients have the loops already, so the server
  needs no copy of them and no list to keep in step. The song is deleted once the film is made.
- **Title:** a picture with a transparent background. The client draws it with the fonts of the page, as in a collage. The
  server has no fonts for Chinese or Russian, and ffmpeg places text differently.

### Photos change on the beat

Every loop says how fast its beats are and on how many of them a page may turn: two, or three in a waltz. A photo stays
for the number of those steps closest to the chosen pace, and the middle of each cross-fade falls on a beat. Nobody knows the beat of an own song, so there the pace
is used as it is.

### Photos are cropped only a little

A photo fills the frame when that hides no more than a third of it. Otherwise all of it is shown, over a blurred copy: a
portrait photo in a landscape film would lose the heads.

The pictures are the previews the server has. They include the edits, exist for HEIC and RAW, and are large enough for a
moving Full HD picture.

### What may go in

Photos the viewer may download, like a copy of them. Locked photos are refused: the film would show them in the timeline.

### Files from outside

ffmpeg opens playlists as well as songs, and a playlist can name any file on the server. So only the audio formats of the
list are opened, and only from disk.

### The apps play the preview themselves

The preview is drawn on the phone, from the same arithmetic as the web's: how long a photo stays, where the fades are, how
it moves, and where a title breaks. `gallery-android/fixtures/film/` holds cases made from the web's code, which
the web and both apps replay. The music leads the preview, so a photo changes on the beat that is heard.

Only the server's film is the film. The preview is smaller, and its blur is each platform's own.

### A film is not kept for later

A collage is a finished picture, so an app without a connection keeps it and uploads it later. A film is only a recipe, and
the server has to agree to it: that the photos may be used, and that fewer than three films are waiting. So the app sends it
at once or says that it could not.

### Which app meets which server

| App     | Server                 | What one sees                                                              |
| ------- | ---------------------- | -------------------------------------------------------------------------- |
| New     | New                    | Films                                                                      |
| New     | Older, or stock Immich | No films: they are offered only once the server has answered for them      |
| Older   | New                    | No films to make. Those made elsewhere are ordinary videos                 |
| Offline | Any                    | No films until the server has answered once since the app was started      |

## Later

- Videos in a film, with their sound under the music.
- Films suggested by a rule (Creations).
