# Face review queue

One screen for all open "who is this?" questions, reached from the People page (`/people/review`). Before it, single-face
suggestions were reviewed person by person, and an unnamed group could only be merged from its own page.

## What is asked

`POST /face-review/questions` returns one ordered list made of

- **groups**: the caller's own unnamed, visible people that are not pets and have at least the People page's minimum
  number of faces. A group that already shows a name through a space is left out;
- **faces**: the pending rows of `face_person_verdict` for the caller's own named people, the ones the person page shows.
  A face suggested for several people is asked once, about the closest.

It is a POST because the client sends the ids it already holds (`skipIds`), which do not fit a query string. There is no
cursor: every answer changes the list, so each request takes the head of the current one.

## Which person is suggested

The People page compares a group's cover face (`closestPersonId`). Measured on 2,500 labelled synthetic faces of 91
people (willalexm/synthetic-identity-faces, half of them made tiny, dark, blurred or covered, buffalo_l embeddings), the
average of up to ten faces picks better:

| Recognition distance | Right person first, cover face | Right person first, average | AUC cover  | AUC average |
| -------------------- | ------------------------------ | --------------------------- | ---------- | ----------- |
| 0.3 to 0.5           | 75 to 99 %                     | 99 to 100 %                 | .70 to .88 | .73 to .90  |

So the averages of a group (10 faces) and a person (40 faces) choose the three closest people, and the distance shown to
the ranking is the mean, over five faces of the group, of the distance to the person's five nearest known faces. A
person is suggested up to `facialRecognition.suggestions.maxDistance`, the existing setting. In the same data a
suggestion near 0.5 was right about three times in four and one near 0.7 about one time in four. The interface therefore
only ever asks, and no code path merges without an answer.

## Order

Expected photos sorted = photos × likelihood. The likelihood falls linearly from 0.9 at distance 0.4 to 0.2 at 0.7, and
is 0.1 for a group nobody resembles (`server/src/gallery/utils/face-review.ts`). It is never shown.

## Answers

| Answer    | Group                                               | Single face                                |
| --------- | --------------------------------------------------- | ------------------------------------------ |
| same      | `PersonService.mergePerson`, then clears older noes | confirm the suggestion, or reassign        |
| different | a `rejected` verdict on each of its faces           | `rejectFaceSuggestion`                     |
| name      | `PersonService.update`                              | create the person, reassign                |
| hide      | `isHidden`                                          | `ignored` for everyone it is suggested for |
| skip      | client only                                         | client only                                |

**"Different" about a group needs no migration.** It is kept per face in `face_person_verdict`, stamped with the person's
identity, which is what face suggestions and Face Cleanup already honour. It therefore survives a merge, a split and a
recognition run, none of which keep the group itself. A group is not asked about a person again if any of its faces has
a `rejected` verdict against that person or identity. An `ignored` face says nothing about its group.

An answer is about the state the user saw. If the group was named or hidden, or the face assigned, in the meantime, the
answer does nothing (`acted: false`).

## Undo

Merging deletes the source person and its group, moves identities, drops verdicts that collide, reaches into spaces and
other owners' people, and deletes a thumbnail. None of that is recorded, so a merge cannot be reversed truthfully, and
an "undo" that recreated a similar person would be a different one with other links. Instead the client holds the last
five answers (`FaceReviewManager`) and undo never sends them. That is the same for every action. They are saved in
order when a sixth is given, after a minute without one, and when the page is left or hidden (`keepalive`). A crash
loses only answers that were never saved, and their questions come back. The screen says how many are unsaved.

An answer that fails puts its question back at the front. A merge that would collapse another user's people asks for
confirmation when it is saved, as everywhere else (`merge-policy.ts`).

## Who sees what

Owner-only on both ends: the questions read rows owned by the caller, and each answer needs the group or face **and** the
named person to be the caller's own. No space role, partnership or admin right widens it
(`server/test/medium/specs/gallery/face-review-owner-matrix.medium.spec.ts`). A space person's suggestions stay on their
page, where the space role decides.

| Pairing                       | Result                                                                                      |
| ----------------------------- | ------------------------------------------------------------------------------------------- |
| new web, older server         | cannot happen (the server ships the web app); the entry needs the `faceReview` feature flag |
| native app, any server        | nothing changes; the apps do not have the screen yet                                        |
| stock Immich client           | nothing changes; it never calls the routes and ignores the added server feature             |
| stock Immich on this database | nothing changes; no schema change                                                           |

## Speed

Every page of questions computes the whole queue, nearly all of it in the group query. Measured through
`FaceReviewService.getQuestions` for 12 questions, on a generated library: unnamed groups of 3 to 6 faces, 40 faces per
named person, a quarter of the groups close to a named person, a tenth with an earlier "Different", and 800 suggested
single faces. "No statistics" is the same library before Postgres has analyzed the tables.

| Unnamed groups x named people | Postgres 14 | 14, no statistics | Postgres 19 | 19, no statistics |
| ----------------------------- | ----------- | ----------------- | ----------- | ----------------- |
| 2,000 x 40                    | 0.1 s       | 0.2 s             | 0.1 s       | 0.5 s             |
| 2,000 x 380                   | 0.3 s       | 0.4 s             | 0.2 s       | 1.0 s             |
| 5,000 x 300                   | 0.6 s       | 1.2 s             | 0.4 s       | 1.1 s             |

The first version joined the faces of groups and people as rows of their own. Postgres cannot estimate how many groups
there are, so it sorted 1.6 GB of pairs on disk or read all faces again for every group: up to 3.7 s with statistics and
163 s without. Now each group and each person is one row that carries its few faces, and each group keeps its three
closest people while it is compared. `face-review-query-cost.medium.spec.ts` counts the rows of the plan, so neither
comes back. A larger page would save little now, so a page stays at 12.

## Not done

- the native apps;
- suggestions of space people in the same queue;
- a way to show someone's further photos on the screen beside the known one.
