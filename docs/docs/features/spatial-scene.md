# Spatial Scene

Spatial Scene makes an ordinary photo look three-dimensional. Open a photo, press **Spatial**,
and its subject stands out from the background, which shifts behind it as you move the pointer
or tilt your phone. It is Gallery's take on the Spatial Scene option in Apple Photos.

Gallery estimates how far away each part of the photo is, once, when the photo is uploaded. That
estimate, a small greyscale **depth map**, is stored on your server next to the photo's
thumbnails. Your browser or the Gallery app does the rest: it shifts the near and far parts of the photo by
different amounts as you move. Nothing is sent to any outside service.

Spatial Scene is **disabled by default**. It is the most demanding of Gallery's machine learning
features, so read [Model Options](#model-options) before you turn it on.

Spatial Scene works in the web app, including phone and tablet browsers, and in the Gallery
mobile app.

## Viewing a Spatial Scene

### In the web app

1. Open a photo.
2. Press **Spatial** in the top bar. It only appears on photos Spatial Scene is offered for (see
   [Which photos get it](#which-photos-get-it)).
3. Move the pointer over the photo, or drag on a touch screen. On a phone or tablet you can also
   tilt the device. iPhones and iPads ask for permission to use motion first.

Press **Spatial** again, or move to another photo, to return to the normal view.

The button does not appear in browsers without WebGL 2, which the effect needs. Every current
desktop and mobile browser has it.

### In the mobile app

1. Open a photo.
2. On Android, tap the round button with the cube icon on the photo. On iPhone and iPad, open the **⋯** menu and choose
   **Show Spatial Scene**. Like the web button, it is only offered on suitable photos.
3. Tilt your phone. The scene follows how far you lean it from the way you held it when the scene
   opened. The app reads the tilt from the phone's motion sensor and needs no extra permission.

Swiping to the next photo, tapping for the controls and dragging up for the details work as usual
while the scene is showing. Tap the button again, or move to another photo, to return to the
normal view.

The button only appears when the app is connected to a Gallery server that has Spatial Scene
turned on. A server without Spatial Scene shows no button.

### Idle sway and reduced motion

If you leave the scene alone, it sways gently on its own after a few seconds. If your system is
set to reduce motion, it stays still until you move the pointer or tilt the device.

## Which photos get it

Spatial Scene looks best on a photo with a clear subject in front of a background: a person, a
pet, an object, a group, a street with buildings at different distances. It adds little to a flat
scene such as a screenshot, a document, a wall, or an open beach or field, where the effect just
looks like the photo tilting.

By default Gallery offers the **Spatial** button only on suitable photos, as Apple Photos does. A
photo counts as suitable when either of these holds:

- Its depth map has **sharp edges** where a subject is cut out against its background, or many
  sharp edges, as in a forest or a street of buildings.
- It has a detected **face of a person or a pet** that is at least 3% of the photo's height. This
  uses the faces Gallery has already found, so it costs nothing extra.

On a library of 492 iPhone photos, this offered Spatial Scene on 408 (83%). Photos of people,
pets and objects close up were offered; screenshots, documents and open landscapes were not.

### Offering it on every photo

If you would rather decide for yourself, an administrator can offer the button on **every photo**
that has a depth map. See [Configuration](#configuration).

The decision is made each time a photo is opened, from the depth map and faces already stored. So
changing this setting, or a face being found in a photo later, takes effect straight away,
without reprocessing anything.

### Choosing for one photo

If you can edit a photo (you own it, or you are an owner or editor of a space it is in), its
**⋮** menu in the web app has two more items, next to **Refresh faces**:

- **Offer Spatial Scene** adds the **Spatial** button to a photo that does not have it, whatever
  the automatic choice says. If the photo has no depth map yet, Gallery makes one first, and the
  button appears when it is ready.
- **Stop offering Spatial Scene** removes the button from a photo you do not want it on.
- **Choose Spatial Scene automatically** appears on a photo you made a choice for. It removes your
  choice, so the photo gets the button or not as described above.

Your choice applies to everyone who can see the photo, in the web app and the mobile app. It stays
when the depth map is recomputed, including when the **Spatial Scene** job is run for all photos
or the model is changed, and when the administrator changes the settings.

The same menu has **Refresh depth map**, which makes the photo's depth map again. Use it for a
photo whose depth map was never made, for example one uploaded before Spatial Scene was turned on.
Refreshing does not change whether the button is offered on a photo that already has a depth map:
the same photo gives the same depth map.

A depth map is made in the background, one photo at a time. While the **Spatial Scene** job is
processing an existing library, a photo you choose waits behind it, and its button appears the
next time you open it.

## Model Options

Three models are available. All three produce depth maps the same way, so the choice is about
quality against the time each photo takes.

| Model                                 | Download (CPU / GPU) | Best for                                              |
| ------------------------------------- | -------------------- | ----------------------------------------------------- |
| `depth-anything-v2-small` _(default)_ | 29 MB / 101 MB       | Almost everyone. Runs on any CPU.                     |
| `distill-any-depth-small`             | 29 MB / 101 MB       | The same cost as the default, from a newer method.    |
| `distill-any-depth-large`             | 1.3 GB / 1.3 GB      | Servers with a dedicated GPU. Sharper on fine detail. |

The model downloads on first use and is cached afterwards. For the two small models, a server
without [hardware acceleration](/features/ml-hardware-acceleration) downloads a smaller copy that
runs about a quarter faster on a CPU, with practically identical results. A server with hardware
acceleration downloads the full-precision copy. The large model always uses full precision: the
smaller copy changed which photos get the Spatial button too often to be worth its speed.

The two small models give very similar depth maps. The large model is noticeably sharper on thin
details such as railings, hair, instrument strings and the outlines of people standing close
together.

### How long it takes

These are times per photo on a CPU, with the machine learning service's default of two threads
per model. The Apple M2 and Intel Core i7-7700K figures are measured (the i7 as a 4-core virtual
machine, timing the whole job from preview to stored depth map); the NAS figures are an estimate.

| Model                     | Apple M2 | Intel Core i7-7700K | Typical NAS processor (estimate) |
| ------------------------- | -------- | ------------------- | -------------------------------- |
| `depth-anything-v2-small` | ~1.8 s   | ~1.9 s              | 2–5 s                            |
| `distill-any-depth-small` | ~1.8 s   | Not measured        | 2–5 s                            |
| `distill-any-depth-large` | ~11 s    | Not measured        | Too slow to be useful            |

For comparison, [Pet Detection](/features/pet-detection) takes about 0.04 seconds per photo. New
uploads add one depth map each, which is rarely noticeable. Processing an existing library is
another matter: at 3 seconds a photo, 50,000 photos take about two days. The job runs in the
background and can be paused from **Administration** > **Jobs**.

On a processor with spare cores, more threads per model help: raise
`MACHINE_LEARNING_MODEL_INTRA_OP_THREADS` (see [Environment Variables](/install/environment-variables)).
With four to eight threads the default model took 0.5 to 0.65 seconds a photo on an Apple M2. Choose
`distill-any-depth-large` only if the machine learning service runs on a dedicated GPU (see
[Machine Learning Hardware Acceleration](/features/ml-hardware-acceleration)).

### Integrated GPUs

An integrated GPU, such as the Intel graphics built into many desktop, laptop and mini PC
processors, has no memory of its own and borrows the server's. There, the depth model needs far
more memory than it does on the processor. On an Intel HD Graphics 630 (the GPU in a Core
i7-7700K), the default model took 2 to 6 GB while a photo was processed, depending on its shape,
against about 1.5 GB on the processor. With OpenVINO running on a GPU, Gallery keeps only one
photo shape ready at a time and processes one photo at a time. Switching photo shapes took one
to two seconds on the HD Graphics 630. Allow the machine learning service at least 8 GB on a
similar setup. This OpenVINO policy also covers discrete Intel GPUs such as Arc. CUDA, TensorRT-RTX,
MIGraphX and CoreML can keep several photo shapes ready.

On an older integrated GPU like that one, the processor is just as fast. To run Spatial Scene on
the processor while smart search, face recognition and OCR keep the GPU, set
`MACHINE_LEARNING_DEPTH_CPU=true` on the machine learning container. A small model then also
downloads its smaller copy.

On the tested integrated GPU, preparing `distill-any-depth-large` for a single photo shape needed
more than 12 GB and could cause the ML container to run out of memory.

## Limitations

- **Edges can stretch.** When the subject moves aside, the part of the background it was hiding
  has to come from somewhere, and Gallery fills it by stretching the nearby background. Apple
  Photos uses generative AI to paint it in. Gallery keeps the movement small and the subject
  still to make the stretching hard to notice, but you can spot it on large movements, especially
  around hair and fur.
- **Photos only.** Videos, 360° panoramas and Apple's stereo spatial photos (taken for Vision Pro)
  are not processed.
- **Edited photos.** After you crop or rotate a photo, its depth map is recomputed from the
  edited version.

## Configuration

### Admin Settings

1. Go to **Administration** > **Machine Learning Settings**.
2. Under **Spatial Scene**, turn it on and choose a model.
3. Choose **Offer it on**: **Suitable photos** (the default) or **All photos**.

The same section shows how many photos have a [choice made for them](#choosing-for-one-photo).
**Clear choices** removes every one of them, after asking you to confirm, so all photos follow
**Offer it on** again. It works while Spatial Scene is turned off, and keeps the depth maps.

Changing the model recomputes the depth map of every photo with the new model.

### Processing existing photos

Turning Spatial Scene on processes photos uploaded from then on. To process the photos already in
your library:

1. Go to **Administration** > **Jobs**.
2. Run the **Spatial Scene** job for **Missing** assets.

Running it for **All** assets recomputes every depth map. Nothing is lost by doing that, but it
takes as long as the first run did.

### Fine-tuning which photos are suitable

The thresholds behind [Which photos get it](#which-photos-get-it) can be changed in the
[config file](/install/config-file) under `machineLearning.spatialScene`. The defaults were tuned
on real photo libraries, and most servers should leave them alone.

| Setting                | Default | Meaning                                                                   |
| ---------------------- | ------- | ------------------------------------------------------------------------- |
| `minBoundarySharpness` | 0.03    | How sharp the edge around the subject must be.                            |
| `minEdgeDensity`       | 0.02    | Or: how much of the photo must be sharp depth edges.                      |
| `minForegroundRatio`   | 0.01    | The smallest share of the photo the subject may cover.                    |
| `maxForegroundRatio`   | 0.75    | The largest share of the photo the subject may cover.                     |
| `minFaceHeight`        | 0.03    | Or: the smallest face, as a share of the photo's height. 0 ignores faces. |

## Storage

Each depth map is a small PNG image, typically 50 to 120 KB, stored with the photo's thumbnails
(on S3 too, if you use [S3 storage](/features/s3-storage)). It is deleted with the photo.
A storage migration between disk and S3 moves the depth maps along with the previews.

If you [switch back](/guides/switch-back-to-immich), the depth maps stay in the thumbnails
folder, where they are ignored. They are named `<asset id>_depth.png` and can be deleted safely.
