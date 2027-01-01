import { rememberMerge } from '#lib/gallery/people/merged-people.ts';
import { searchOwnedPickerPeople } from '#lib/gallery/people/owned-picker-people.ts';
import {
  confirmAndMergeSpacePerson,
  findSpacePersonNamed,
  mergeSpacePersonInto,
} from '#lib/gallery/people/space-person-name-merge.ts';
import { executeOrThrow } from '#lib/gallery/queries/execute-or-throw.ts';
import { deletePersonMutation } from '#lib/gallery/queries/person.query.ts';
import PersonMergeSuggestionModal from '#lib/modals/PersonMergeSuggestionModal.svelte';
import { reassignFacesByIdMutation } from '#lib/queries/face.query.ts';
import { createPersonMutation, updatePersonMutation } from '#lib/queries/person.query.ts';
import { getPeopleThumbnailUrl } from '#lib/utils.ts';
import { createCrossOwnerMergeHandlers, runMergeWithCrossOwnerConfirmation } from '#lib/utils/cross-owner-merge.ts';
import { getSpacePersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
import { normalizeSearchString } from '#lib/utils/string-utils.ts';
import {
  attachSpacePersonFace,
  createSpacePerson,
  deleteSpacePerson,
  isHttpError,
  mergePersonLegacy,
  updateSpacePerson,
  type AssetResponseDto,
  type PersonResponseDto,
} from '@immich/sdk';
import { modalManager, toastManager } from '@immich/ui';
import { t } from 'svelte-i18n';
import { get } from 'svelte/store';

type AssetPerson = NonNullable<AssetResponseDto['people']>[number];

/** What was chosen in the picker: somebody in the list, or a name typed for somebody new. */
export type NameChoice = { person: { id: string } } | { name: string };

/** Asks whether the one being named is the person who already has the typed name; undefined when the user backs out. */
export type AskSamePerson = (namesake: { name: string; thumbnailUrl: string }) => Promise<boolean | undefined>;

/*
The writes behind "Add a name" (specs/2026-12-26-name-faces-from-info-panel-design.md). Each resolves the id of the
person who now has the name, or undefined when the user backed out of a question, and rejects when a request fails.
*/

const findOwnedPersonNamed = async (name: string, excludeId?: string) => {
  const { people } = await searchOwnedPickerPeople(name, {});
  const normalizedName = normalizeSearchString(name);
  return people.find((person) => person.id !== excludeId && normalizeSearchString(person.name) === normalizedName);
};

const askSameOwnedPerson = (ask: AskSamePerson, namesake: PersonResponseDto) =>
  ask({ name: namesake.name ?? '', thumbnailUrl: getPeopleThumbnailUrl(namesake) });

const askSameSpacePerson = (
  ask: AskSamePerson,
  spaceId: string,
  { id, name, updatedAt }: { id: string; name: string; updatedAt?: string },
) => ask({ name, thumbnailUrl: getSpacePersonThumbnailUrl({ spaceId, id }, updatedAt) });

/** A person made for a face that could then neither get the face nor be deleted, for the next try to use up. */
let unusedPerson: { id: string; name: string } | undefined;

const removeUnusedPerson = async (person: { id: string; name: string }) => {
  try {
    await executeOrThrow(deletePersonMutation, [{ id: person.id, personDeleteDto: {} }]);
  } catch (error) {
    // A refusal means they are gone already; anything else, that the server could not be reached.
    if (!isHttpError(error) || error.status >= 500) {
      unusedPerson = person;
    }
  }
};

const reassignFace = (faceId: string, id: string) =>
  executeOrThrow(reassignFacesByIdMutation, [{ id, faceDto: { id: faceId } }]);

/** The owner names a face nobody is assigned to. */
export const assignFace = async (
  faceId: string,
  choice: NameChoice,
  ask: AskSamePerson,
): Promise<string | undefined> => {
  if ('person' in choice) {
    await reassignFace(faceId, choice.person.id);
    return choice.person.id;
  }

  const { name } = choice;
  const leftover = unusedPerson;
  unusedPerson = undefined;
  if (leftover && leftover.name !== name) {
    await removeUnusedPerson(leftover);
  }
  let person = leftover?.name === name ? leftover : undefined;
  if (!person) {
    const namesake = await findOwnedPersonNamed(name);
    const isSamePerson = namesake ? await askSameOwnedPerson(ask, namesake) : false;
    if (isSamePerson === undefined) {
      return;
    }
    if (namesake && isSamePerson) {
      await reassignFace(faceId, namesake.id);
      return namesake.id;
    }
    const { id } = await executeOrThrow(createPersonMutation, [{ personCreateDto: { name } }]);
    person = { id, name };
  }

  try {
    await reassignFace(faceId, person.id);
  } catch (error) {
    // Creating a person and giving them the face are two requests, so undo the first when the second fails.
    await removeUnusedPerson(person);
    throw error;
  }
  return person.id;
};

/**
A new person of the space, with this face. Asked for that on a face of somebody who has a name, the server answers with
that somebody; the person is then created without the face and gets it after. Not for a pet: created without a face, the
new one would be a human.
*/
export const createSpacePersonOnFace = async (spaceId: string, assetFaceId: string, name: string) => {
  const holder = await createSpacePerson({ id: spaceId, sharedSpacePersonCreateDto: { name, assetFaceId } });
  if (normalizeSearchString(holder.name) === normalizeSearchString(name) || holder.type === 'pet') {
    return holder;
  }

  const person = await createSpacePerson({ id: spaceId, sharedSpacePersonCreateDto: { name } });
  try {
    await attachSpacePersonFace({ id: spaceId, personId: person.id, assetFaceId });
  } catch (error) {
    // Only when the server refused: after a lost answer they may have the face.
    if (isHttpError(error) && error.status < 500) {
      await deleteSpacePerson({ id: spaceId, personId: person.id }).catch(() => {});
    }
    throw error;
  }
  return person;
};

/** A space editor does, for the space. The server creates the person and links the face in one transaction. */
export const assignSpaceFace = async (
  spaceId: string,
  faceId: string,
  choice: NameChoice,
  ask: AskSamePerson,
): Promise<string | undefined> => {
  let personId = 'person' in choice ? choice.person.id : undefined;
  if ('name' in choice) {
    const namesake = await findSpacePersonNamed(spaceId, choice.name);
    const isSamePerson = namesake ? await askSameSpacePerson(ask, spaceId, namesake) : false;
    if (isSamePerson === undefined) {
      return;
    }
    if (!namesake || !isSamePerson) {
      const { id } = await createSpacePersonOnFace(spaceId, faceId, choice.name);
      return id;
    }
    personId = namesake.id;
  }
  await attachSpacePersonFace({ id: spaceId, personId: personId!, assetFaceId: faceId });
  return personId;
};

/** The unnamed person is somebody the owner already has: asks, then merges all their photos into that person. */
export const mergePerson = async (person: AssetPerson, into: PersonResponseDto): Promise<string | undefined> => {
  const merged = (await modalManager.show(PersonMergeSuggestionModal, {
    personToMerge: person as PersonResponseDto,
    personToBeMergedInto: into,
    potentialMergePeople: [],
  })) as [PersonResponseDto, PersonResponseDto] | undefined;
  return merged?.[1].id;
};

/** Names the person, after offering to merge with one who already has that name, as the People page does. */
export const namePerson = async (
  person: AssetPerson,
  name: string,
  ask: AskSamePerson,
): Promise<string | undefined> => {
  const namesake = await findOwnedPersonNamed(name, person.id);
  const isSamePerson = namesake ? await askSameOwnedPerson(ask, namesake) : false;
  if (isSamePerson === undefined) {
    return;
  }
  if (namesake && isSamePerson) {
    const committed = await runMergeWithCrossOwnerConfirmation(
      (confirmCrossOwner) =>
        mergePersonLegacy({
          id: namesake.id,
          mergePersonDto: confirmCrossOwner ? { ids: [person.id], confirmCrossOwner: true } : { ids: [person.id] },
        }),
      createCrossOwnerMergeHandlers(),
    );
    if (!committed) {
      return;
    }
    rememberMerge([person], namesake);
    toastManager.primary(get(t)('merge_people_successfully'));
    return namesake.id;
  }
  await executeOrThrow(updatePersonMutation, [{ id: person.id, personUpdateDto: { name } }]);
  return person.id;
};

export const mergeSpacePerson = async (
  spaceId: string,
  sourceId: string,
  targetId: string,
): Promise<string | undefined> => {
  const outcome = await confirmAndMergeSpacePerson({ spaceId, sourceId, targetId });
  return outcome === 'merged' ? targetId : undefined;
};

export const renameSpacePerson = async (
  spaceId: string,
  personId: string,
  name: string,
  ask: AskSamePerson,
): Promise<string | undefined> => {
  const namesake = await findSpacePersonNamed(spaceId, name, personId);
  const isSamePerson = namesake ? await askSameSpacePerson(ask, spaceId, namesake) : false;
  if (isSamePerson === undefined) {
    return;
  }
  if (namesake && isSamePerson) {
    const isMerged = await mergeSpacePersonInto({ spaceId, sourceId: personId, targetId: namesake.id });
    return isMerged ? namesake.id : undefined;
  }
  await updateSpacePerson({ id: spaceId, personId, sharedSpacePersonUpdateDto: { name } });
  return personId;
};
