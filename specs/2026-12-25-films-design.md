# Films: photos with music, as a video

A film shows 3 to 30 photos and videos, with music and a title, and is saved as an ordinary video. It is the second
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

### Videos

- **How long:** a video stays for a whole number of the steps a photo stays for, at most eight. So the pictures after it
  still change on the beat. The client sends the video, where it starts and the number of steps, in `clips`; the server
  works out the seconds. A video without an entry is shown for one step, from its start.
- **Sound:** the music drops to 30 percent while a video with sound plays, half a second down and half a second up.
  `clipSound` turns the sound of all videos on or off. Without music, the film has only the sound of the videos.
- **What the server reads:** the file that would be played in the viewer, so a trim or an encoded copy counts. HDR is
  converted, unless tone mapping is turned off. The formats and the protocol are limited to a list, for the reason under
  "Files from outside".
- **A video that cannot be read** is shown as its still picture for as long, and the film is made. One that became shorter
  since plays from its start.
- **Limits:** a film may last four minutes. Each video is decoded with one thread: 30 items with 4K videos then take
  1.8 GB of memory instead of 2.3, and 30 photos alone take 1.4 GB.

A server without this refuses videos with a 400 that says so. So an app offers videos only to a server that says
`filmVideos` in `GET /server/features`. The web app always comes with its server.

### The apps play the preview themselves

The preview is drawn on the phone, from the same arithmetic as the web's: how long a photo stays, where the fades are, how
it moves, and where a title breaks. `gallery-android/fixtures/film/` holds cases made from the web's code, which
the web and both apps replay. The music leads the preview, so a photo changes on the beat that is heard.

Only the server's film is the film. The preview is smaller, and its blur is each platform's own.

A video in the preview is played by the platform's player, which follows the film: a jump when it is more than 0.3 seconds
off, and none while it is still loading. It lies between two drawn layers, its still picture below and the next photo and
the title above. The web page keeps every video open. A phone can decode only a few at once, so the apps open those that
are seen and the next one: at most three. A video that cannot be played now stays its still picture, and is in the film
all the same.

### A film is not kept for later

A collage is a finished picture, so an app without a connection keeps it and uploads it later. A film is only a recipe, and
the server has to agree to it: that the photos may be used, and that fewer than three films are waiting. So the app sends it
at once or says that it could not.

### What was changed is kept until it is sent

Who leaves the film maker finds the title, the photos, the shape, the pace and the parts of the videos as they were, for the
same photos or the same suggestion. No question in between: there is nothing to decide. The web keeps it in the tab's
`sessionStorage`, the apps in `FilmShelf` while they run. A film that was sent starts over.

### Which app meets which server

| App     | Server                 | What one sees                                                              |
| ------- | ---------------------- | -------------------------------------------------------------------------- |
| New     | New                    | Films of photos and videos                                                 |
| New     | Films, but no videos   | Films of photos: the server does not say `filmVideos`                      |
| New     | Older, or stock Immich | No films: they are offered only once the server has answered for them      |
| Older   | New                    | Films of photos, or none to make. Those made elsewhere are ordinary videos |
| Offline | Any                    | No films until the server has answered once since the app was started      |

### A rule can suggest one

[Creations](2026-12-24-creations-design.md) suggests a film of a trip. The suggestion opens the film maker, so everything
here holds for it too. A finished film is never put into another suggested one: its row in `film` stays as long as the video
does, and the search for photos leaves those videos out. The list on the Create page still shows only recent films.
