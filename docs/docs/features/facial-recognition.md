# Facial recognition

## Overview

Gallery recognizes faces in your photos and videos and groups them together into people. You can then assign names to these people and search for them.

The list of people is shown in the Explore page.

<img src={require('./img/facial-recognition-1.webp').default} title='Facial Recognition 1' />

Upon clicking on a person, a list of assets that contain their face will be shown.

<img src={require('./img/facial-recognition-2.webp').default} title='Facial Recognition 2' />

The asset detail view will also show the faces that are recognized in the asset.

<img src={require('./img/facial-recognition-3.webp').default} title='Facial Recognition 3' />

In the web app, the info panel of your own photo or video also shows the faces that recognition did not assign to anyone. Click **Add a name** under a face, or under a person without a name, then pick someone or type a new name. It is saved right away. On a photo in a [shared space](./shared-spaces.md), the space's Owner and Editors can do the same for the space's people.

## Actions

Additional actions you can do include:

- Changing the feature photo of the person
- Hiding the faces of a person from the Explore page and detail view
- Setting a person's date of birth, so that the age of the person can be shown at the time the photo was taken
- Merging two or more detected people into one person
- Favoriting a person to pin them to the top of the list

It can be found from the app bar when you access the detail view of a person.

<img src={require('./img/facial-recognition-4.webp').default} title='Facial Recognition 4' />

## Face Statistics

Gallery can show face count totals on the People pages, so you can see how far face recognition has got through your library.

When enabled, you will see:

- A face count next to the heading on the People page (e.g. `(124) · 8,432 faces`) and on each shared space's People page.
- A face count next to the assets count on each person's detail page.
- A small info icon next to the People page heading. Clicking it opens a panel that breaks the totals down further:
  - Detected faces: every face the face detection model has found in your library.
  - Assigned to visible people: faces that have been clustered into people you can browse.
  - Named visible people: visible people that you have given a name.
  - Assigned to hidden people: faces clustered into people you have hidden from the People list.
  - Unassigned: faces that haven't been linked to a person yet. They are either still being processed, below the _Minimum Recognized Faces_ threshold, or considered outliers.

Use them to confirm that face detection has finished running, to decide when to re-run facial recognition after changing the settings, or to work out why one face has not been clustered yet.

### Enabling face statistics

Face statistics are **off by default**. To turn them on, set the `IMMICH_PEOPLE_STATISTICS_ENABLED` environment variable on the Gallery server to `true` and restart the container.

```yaml
# docker-compose.yml
services:
  immich-server:
    environment:
      IMMICH_PEOPLE_STATISTICS_ENABLED: 'true'
```

The setting is a UI toggle: it controls whether the counts and the info panel are rendered. Turning it off deletes nothing, and you can flip it back on whenever you like.

:::tip
If you find the totals distracting, for example on a family library where the exact face count tells you nothing, leave the variable unset. The People pages then show the people count on its own.
:::

## Face Suggestions

Recognition deliberately leaves doubtful faces unassigned, because a wrong assignment is much
harder to undo than one that was never made. **Face Suggestions** brings those near-misses back
to you as a banner on the named person they most likely belong to, to be reviewed one at a time.

It is on by default, and the toggle lives under **Enable face suggestions** in the
[Configuration](#configuration) section below.

See [Face Suggestions](face-suggestions.md) for how review works, what each action means, how
Shared Spaces are handled, and the upgrade and on/off behaviour.

In a Shared Space, your people are linked to the space's people only through photos you have in
that space. See [Linking your people to space people](shared-spaces.md#linking-your-people-to-space-people).

## How Face Detection Works

Face detection sends the generated preview image to the machine learning service for processing. The service checks if it has the relevant model downloaded and downloads it if not. The image is decoded, pre-processed and passed to the face detection model (with hardware acceleration if configured). The bounding boxes and scores outputted from this model are used to crop and preprocess the image once again to be passed to a facial recognition model (also accelerated if configured). The embeddings from the recognition model, together with the bounding boxes and scores from the face detection model, are then sent back to the server to be added to the database. The embeddings in particular are indexed so they can be searched quickly during facial recognition clustering.

For a video, this uses only its poster frame, unless [Faces in Videos](video-faces.md) is turned on.

## How Facial Recognition Works

The facial recognition algorithm we use is derived from [DBSCAN](https://www.youtube.com/watch?v=RDZUdRSDOok), a popular clustering algorithm. It essentially treats each detected face as a point in a graph and aims to group points that are close to each other.

:::note
An important concept is whether something is a _core point_. A core point has a minimum number of points around it within a certain distance. A non-core point can only be assigned to a cluster if it can reach a core point; a non-core point can't be used to extend a cluster even if it's part of one. In Gallery, the _Minimum Recognized Faces_ setting controls the threshold to be considered a core point.
:::

For each face, it looks around it to find other faces within a certain distance. Faces within this distance are considered similar, so it then checks if any of these faces are associated with a person.

If there is an existing person, it assigns the person of the most similar face to the face being processed.

If there is none, then it has to determine something from the DBSCAN algorithm: whether the face is a _core point_. If there are a certain number of similar faces (by default 3, including the face being considered), then this face is a core point. A new person is created for this face and the face is assigned to it. When other faces are processed, if they're similar to this face, they'll see that it has an associated person and can be assigned to that person.

However, if there aren't enough similar faces, no new person will be created. Instead, the face will wait for all the other faces to be processed to see if any matches that previously didn't have an associated person now do. If they do, then the face will be assigned to that person. If not, this face will be considered an outlier, such as a stranger in the background of an image.

The algorithm has some subtle differences compared to DBSCAN:

- DBSCAN doesn't have a concept of incremental clustering: it clusters all points at once. In contrast, facial recognition has to evolve as more assets are added without re-clustering everything each time.
  - The algorithm described above works within a set of queued assets. Once these faces are processed and a new round of faces are detected, the behavior will not be the same as traditional DBSCAN since it preserves the clusters (people) generated from the previous round.
    - Facial recognition tries to wait for face detection and thumbnail generation to complete before starting for this reason: the larger the set of faces in the queue, the better the results will be.
    - Re-running facial recognition on all assets afterwards does behave like DBSCAN, however.
- DBSCAN is designed for range-based searches (i.e. points within a distance), but high-dimensional vector indices are generally optimized for getting the closest K results. The recognition algorithm doesn't try to get _all_ similar faces within a distance for performance reasons. Instead, it searches for a small number of matches for each face. The end result should be very similar if not identical, but with possibly different performance characteristics.
  - Because of this, part of the recognition process is handled during a nightly job to ensure that unassigned faces with potential matches can be recognized.

:::tip
If you didn't import your assets at once or if the server was able to process jobs faster than you could upload them, it's possible that the clustering was suboptimal. If you haven't put effort into the current results, it may be worth re-running facial recognition on all assets for the best starting point. If it's too late for that, you can also manually assign a selection of unassigned faces and queue _Missing_ for Facial Recognition to help it learn and assign more faces automatically.
:::

## Configuration

Navigating to Administration > Settings > Machine Learning Settings > Facial Recognition will show the options available.

:::tip
It's better to only tweak the parameters here than to set them to something very different unless you're ready to test a variety of options. If you do need to set a parameter to a strict setting, relaxing other settings can be a good option to compensate, and vice versa.

You can learn how the tune the result in this [Guide](/guides/better-facial-clusters)
:::

### Facial recognition model

There are a few different models available; the default is typically considered the best. On more constrained systems where the default is too intensive, you can choose a smaller model instead.

### Minimum detection score

This setting affects whether a result from the face detection model is filtered out as a false positive. It may seem tempting to set this low to detect more faces, but it can lead to false positives that are difficult to deal with and can harm facial recognition. It is strongly recommended not to go below 0.5 for this setting. Setting it to a very high number like 0.9 is also not recommended: the default is already biased toward precision, so a threshold that high leads to many undetected faces.

After changing this setting, it will only apply to new face detection jobs. To apply the new setting to all assets, you need to re-run face detection for all assets.

### Maximum recognition distance

The distance threshold described in How Facial Recognition Works. The default works well for most people, but it may be worth lowering it if the library has twins or otherwise very similar looking people. A threshold that's too low just means needing to merge duplicate people after facial recognition, whereas a threshold too high can produce unsalvageable results. It is strongly recommended not to go below 0.3 or above 0.7.

### Maximum distance from the whole person

By default, a face joins a person when it is close to any one of that person's faces. In some libraries this lets strangers in one after another: each new face resembles the last one, but not the person. With this setting above 0, a face must also be this close to the average of the person's faces.

It is off (0) by default. If people in your library collect faces that don't belong to them, try 0.6. Lower values are stricter: they keep more strangers out, but also split more people in two, which you then need to merge. A face that is turned down joins another person it fits, or starts a new one if enough similar faces have no person yet. Otherwise it stays unassigned, and can be offered as a suggestion if the person has a name.

0.6 comes from tests on one library, so treat it as a starting point. It does little for a mixed-up person whose faces are mostly within 0.6 of their own average. Such a person needs a lower value, for example 0.5, which also turns away more of the right faces. If you can, try a value on a copy of your library before you run recognition on everything again.

The setting applies to faces recognized from then on. It does not remove faces a person already has.

### Minimum face size

Small, blurry faces give the recognition model little to go on, and often look alike to it whoever they belong to. In some libraries they collect in people who don't exist, or bring strangers into real ones. With this setting above 0, a detected face narrower than this many pixels is not assigned to a person, and does not help to group other faces. The width is measured on the preview image, not on the original photo.

It is off (0) by default. If your mixed-up people are mostly made of tiny faces, try 60. Higher values also leave more real faces without a person. You can still name a small face by hand, and recognition goes on learning from the ones you named. A small face that closely matches a named person can also be offered as a suggestion.

The setting applies to faces recognized from then on. It does not remove faces a person already has. To see its effect on existing people, run recognition on everything again: **Reset** under **Facial recognition** on the Job Queues page. That groups all detected faces from scratch. It also removes every person who only has detected faces, along with the name you gave them.

### Minimum recognized faces

The core point threshold described in How Facial Recognition Works. This setting has a few implications. First, it takes effect immediately in that people with fewer faces than this are hidden from view. Secondly, it makes clustering more robust as it prevents loosely-related faces from being linked to each other by requiring a certain level of density.

Increasing this setting is a good idea if you increase the recognition distance or reduce the minimum detection score. Setting it to 1 effectively disables the concept of core points, but can be an option if you prefer a more hands-on approach.
