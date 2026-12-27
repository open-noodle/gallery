# Face Suggestions

Face recognition is deliberately cautious. A face assigned to the **wrong** person is far harder to untangle than one it never assigned. The mistake spreads into search results, memories, and any [Shared Space](shared-spaces.md) the photo reaches, and undoing it means finding every place it went. So recognition holds a tight threshold and leaves anything short of it unassigned.

The cost of that caution is a long tail of near-misses in every library. The profile shot, the one in bad light, the one from four years ago: all unassigned, while the person they belong to is named and obvious.

Face Suggestions is the other half of that trade. Gallery collects the faces that were _almost_ confident enough and brings them back to you on the person they most likely belong to, so you can make the call the model would not.

:::info
Suggestions handle the faces recognition **skipped**. For the ones it got **wrong** (clusters contaminated with another person's photos), see [Face Cleanup](../administration/face-cleanup.md). Both write to the same verdict layer, so a decision made in either is respected by the other.
:::

## Reviewing suggestions

Open a named person. If there are near-misses waiting, a banner sits above their photos, **Faces found that could be Anna**, with a preview of the crops and a **Review** button. **Not now** hides the banner for the session without deciding anything.

<img src={require('./img/face-suggestions-banner.webp').default} title='The face suggestion banner on a person page' />

Review shows one face at a time. Each one is presented in the photo it came from, so you keep the context a bare crop throws away, with a **Known photo** of the person beside it for comparison.

| Action               | What it does                                                                                                                                    |
| -------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------- |
| **Same person**      | Assigns the face to this person, and improves future matching                                                                                   |
| **Different person** | Records that this face is _not_ this person. The face stays unassigned and is never suggested for them again                                    |
| **Ignore face**      | Suppresses the suggestion without judging the match: for crops not worth anyone's time, like a stranger in the background or a face on a poster |

<img src={require('./img/face-suggestions-review.webp').default} title='Reviewing a single face suggestion against a known photo' />

The difference between the last two is worth knowing. **Different person** is a real verdict: it is stamped against the person's identity, so it answers "not this person" everywhere that identity is checked, including rows you were not looking at. **Ignore face** only stops the asking.

:::note
Dismissing a suggestion hides the _suggestion_, not the face. If a future, more confident match brings that same face inside the automatic-recognition threshold, it can still be auto-assigned. That is by design: saying "different person" once should never permanently block normal recognition.
:::

A face found by [scanning a whole video](facial-recognition.md) is shown on the frame it was found in, with the time in the video. If that moment has since been trimmed away, the video's thumbnail is shown instead, without a frame around the face.

Below the photo is the date it was taken and an **Open photo** link, which opens the photo in a new tab so your place in the review is kept. **Details** expands the capture time, file, place, camera, the albums the photo is in, and the people already recognised in it. Knowing who else is in the frame is often the quickest way to settle a borderline face. On a wide screen the details open beside the photo, so the photo and both faces stay in view. Details stays open or closed for the next face, and the next time you review.

### Keyboard shortcuts

Each action button shows its key. Press <kbd>?</kbd> during a review to list them all.

| Key                       | Action                      |
| ------------------------- | --------------------------- |
| <kbd>s</kbd>              | Same person                 |
| <kbd>d</kbd>              | Different person            |
| <kbd>i</kbd>              | Ignore face                 |
| <kbd>←</kbd> <kbd>→</kbd> | Previous or next face       |
| <kbd>m</kbd>              | Show or hide photo details  |
| <kbd>o</kbd>              | Open the photo in a new tab |
| <kbd>Esc</kbd>            | Close the review            |

## Reviewing everyone in one place

**People → Review faces** (in the three-dot menu on a narrow screen) puts all open questions into one queue, so you do not have to visit people one by one. It covers two kinds:

- **Whole groups without a name.** One answer names the group, or merges all of its photos into the person it belongs to.
- **Single faces**, the same suggestions as on a person's page.

The answers that are likely to sort the most photos come first. Each question shows a few of the unknown faces beside the most similar person, and the next two people as one-tap choices. Select a face to see it in its photo. When nobody is similar enough, the question is **Who is this?**, with a box for a new name that also finds existing people.

| Action           | What it does                                                                                                                        |
| ---------------- | ----------------------------------------------------------------------------------------------------------------------------------- |
| **Same**         | Merges the group into the person, or assigns the face                                                                               |
| **Different**    | Records that these faces are _not_ this person. A group stays in the queue, for the next most similar person or as **Who is this?** |
| **Someone else** | Another person, or a new name                                                                                                       |
| **Hide**         | Hides the group, as on the People page                                                                                              |
| **Ignore**       | For a single face: stops the asking without judging the match                                                                       |
| **Skip**         | Decides nothing. The question returns on your next visit                                                                            |

### Undo

A merge cannot be taken back once it is saved, so your last five answers are held back and **Undo** simply never sends them. They are saved as you go on, after a minute without an answer, and when you leave the page or switch to another app. If the browser crashes, the answers it still held are lost and those questions return.

### What is in the queue

Only your own photos and people. Groups need as many faces as the People page asks for (**Minimum faces** in your account settings), hidden people and pets are left out, and similar people are searched up to the **Suggestion max distance**. The suggestions of people in a [Shared Space](shared-spaces.md) stay on their pages. The page is not offered while face suggestions are switched off.

A match is a guess by similarity, not a fact, which is why nothing is ever merged without your answer.

| Key                       | Action                             |
| ------------------------- | ---------------------------------- |
| <kbd>s</kbd>              | Same                               |
| <kbd>d</kbd>              | Different                          |
| <kbd>1</kbd> <kbd>2</kbd> | One of the next two people         |
| <kbd>e</kbd>              | Someone else                       |
| <kbd>h</kbd>              | Hide the group, or ignore the face |
| <kbd>→</kbd>              | Skip                               |
| <kbd>u</kbd>              | Undo                               |
| <kbd>p</kbd>              | Show the whole photo               |

## Shared Spaces

People in a [Shared Space](shared-spaces.md) work the same way, whether you open the person from inside the space or from the main People view.

Owners and Editors get suggestions, because they are the members who can assign faces. **Viewers get none**, since a queue of questions they cannot answer would only be noise.

A space person is scanned only when that space has face recognition enabled.

## What gets scanned

A person is only considered if it:

- has a name,
- is not hidden, and
- is a person rather than a pet.

## Configuration

Suggestions are **on by default**. The first library scan is queued for you and there is no job to run by hand; from then on suggestions stay current as new photos are processed. You can watch the work in **Administration → Jobs**.

The toggle lives at **Administration → Settings → Machine Learning → Facial Recognition**, under **Enable face suggestions**.

:::note
**Suggestion max distance** must be greater than **Maximum recognition distance**. A smaller value can never match anything, because every candidate would already have been auto-assigned, so the settings page refuses to save it. Suggestions also require facial recognition itself to stay enabled.
:::

Widening the suggestion distance does not rescan on its own. To pick up the newly-eligible faces, run the **Face suggestion maintenance** job.

### Upgrading an existing library

The first time the server starts on a version with suggestions, it queues one library-wide catch-up scan, so an existing library does not need a trip to the Jobs page either. That scan runs once per instance on the **People backfill** queue, where it is visible and pausable like any other job.

It is safe to let it run even if you were already using suggestions: a re-scan never duplicates a pending suggestion and never re-asks about a face you have already decided.

Your existing setting is preserved:

- If you had already switched suggestions **on**, they stay on.
- If you had set a suggestion distance too low to ever match anything, that is read as "off" and left off. Turn the toggle on to start using the feature.
- Only instances that never configured the setting at all pick up the new on-by-default.

### Turning suggestions off and on again

Switching the feature off hides pending suggestions everywhere but **deletes nothing**. Every decision you have already made is durable: faces you assigned stay assigned, and faces you rejected stay rejected.

Switching it back on re-queues a scan, and your earlier decisions are still honoured: a face you said "different person" to is not proposed for that person again.

Anything left pending when you switched off is re-validated before it is shown again, so a suggestion that went stale in the meantime (the face was assigned to someone, the photo was deleted, the suggestion distance was narrowed) drops out quietly instead of coming back.

## See also

- [Facial Recognition](facial-recognition.md): how detection and clustering work, and how to tune them
- [Face Cleanup](../administration/face-cleanup.md): repairing clusters that were assigned incorrectly
- [Shared Spaces](shared-spaces.md): roles and what each one can do
