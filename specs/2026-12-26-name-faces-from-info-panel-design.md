# Naming faces from the info panel

**Date:** 2026-12-26
**Scope:** web only (`web/src/lib/gallery/asset-viewer/`, with hooks in the asset viewer's info panel). No API, schema or server change, no new strings.

## Problem

The People row of the web info panel is built from the faces that have a person. A face recognition assigned to nobody (`face.person` is null) was left out without a hint: it only showed after opening **Edit people** (the pencil), marked "Unassigned", and saving there takes the pencil on the face, a person, and **Done**. A person without a name did show, but as a picture with an empty line under it; clicking it filters the timeline, and naming them meant opening their page. The native apps already offer "Add a name" on such a person.

## Behaviour

Whoever may edit the people of the photo sees, in the People row:

- **Ungrouped faces**, after the people, each with its picture and "Add a name". The biggest come first, six of them, and "Show N more" lists the rest: a crowd photo stays short, and the people the photo is of come before passers-by.
- **"Add a name"** in the place of the missing name under a person without one. The picture keeps its link.

Both open the existing person picker right away, with the face lit up in the photo. Picking somebody or typing a new name saves at once, and the panel comes back with the name on it. Cancelling gives the focus back to the button; saving moves it to the next face to name.

| Named                 | A typed name                                                        | Somebody from the list            |
| --------------------- | ------------------------------------------------------------------- | --------------------------------- |
| An ungrouped face     | Creates the person and gives them the face; asks first when the name already exists | Gives the face to that person     |
| A person without name | Names the person; offers a merge first when the name already exists | Asks, then merges the two people  |

**A typed name somebody already has** is asked about before anything is saved: "Are these the same person?", with both pictures. _Yes_ gives the face to that person, or merges the unnamed person into them. _No_ saves the name for a second person. Escape and the close button answer neither: nothing is saved and the picker stays. The merge dialogs elsewhere in the app cannot tell closing from _No_, hence the question's own `SamePersonModal.svelte`.

**A save that fails leaves nothing behind.** For the owner, a new name takes two requests: create the person, then give them the face. When the second fails, the person is deleted again. When that fails too (the connection is gone), the next try uses that person, or deletes them if another name was typed. A space editor's create is one transaction on the server.

A person is named as a whole, never by moving one face: the other photos of the same person would stay unnamed.

## Who sees it

| Viewer                                              | Ungrouped faces and "Add a name"                 | Writes through                      |
| --------------------------------------------------- | ------------------------------------------------ | ----------------------------------- |
| The photo's owner                                   | Yes                                              | The owner's person and face routes  |
| Owner or editor of the space the photo is viewed in | Yes, as the space sees them                      | The space's routes                  |
| Space viewer, album member, partner                 | No                                               |                                     |
| Shared link                                         | No (the whole People row is off, also for its owner) |                                 |

These are the gates the pencil and plus buttons already have (`isOwner`, `canEditSpacePeople`), and the picker is the one the pencil leads to, so nobody can do anything new. The server decides on every write, as before.

**A face without a person is not always ungrouped.** `GET /faces` also takes the person off a face when the space hides that person, so for an editor a hidden person looks like a face nobody is assigned to. The space's own list (`GET /shared-spaces/:id/assets/:assetId/faces`, editors only) leaves hidden people out. An editor therefore sees a face only when it is without a person in both. The other direction matters too: a person an album names for the editor has no profile in the space, and must not be listed a second time as ungrouped.

A hidden person the owner has switched on with the eye button is shown as before, without "Add a name".

## Shape

- `UngroupedFaces.svelte` lists the faces; `PersonTile.svelte` has the button for a person.
- `face-naming.svelte.ts` holds what is being named. The picker shares the open state of the Edit people panel (`isEditFacesPanelOpen`), so everything that closes that panel closes the picker.
- `FaceNamePanel.svelte` shows the owner's picker (`AssignFaceSidePanel`) or the space's (`SpacePersonPicker`, taken out of `SpacePersonSidePanel` so that both use it), and `name-face.ts` does the writes through the existing API calls and merge questions.
- Upstream files keep hooks: one line each in `DetailPanel.svelte` and `DetailPanelPeople.svelte` plus imports, and a `naming` prop on `AssignFaceSidePanel` that sets the title and drops "create without a name".

## Versions

The server is unchanged, so every pairing of app and server behaves as before. The web app ships with its server.

## Not part of this

- Removing a wrong detection stays in Edit people.
- An editor cannot merge people that belong to somebody else unless an administrator allows it (#733). The picker shows the existing message and stays open.
