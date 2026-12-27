import { searchOwnedPickerPeople } from '#lib/gallery/people/owned-picker-people.ts';
import { confirmAndMergeSpacePerson, findSpacePersonNamed } from '#lib/gallery/people/space-person-name-merge.ts';
import { executeOrThrow } from '#lib/gallery/queries/execute-or-throw.ts';
import PersonMergeSuggestionModal from '#lib/modals/PersonMergeSuggestionModal.svelte';
import { reassignFacesByIdMutation } from '#lib/queries/face.query.ts';
import { createPersonMutation, updatePersonMutation } from '#lib/queries/person.query.ts';
import { normalizeSearchString } from '#lib/utils/string-utils.ts';
import {
  attachSpacePersonFace,
  createSpacePerson,
  updateSpacePerson,
  type AssetResponseDto,
  type PersonResponseDto,
} from '@immich/sdk';
import { modalManager } from '@immich/ui';

type AssetPerson = NonNullable<AssetResponseDto['people']>[number];

/** What was chosen in the picker: somebody in the list, or a name typed for somebody new. */
export type NameChoice = { person: { id: string } } | { name: string };

/*
The writes behind "Add a name" (specs/2026-12-26-name-faces-from-info-panel-design.md). Each resolves the id of the
person who now has the name, or undefined when the user backed out of a merge, and rejects when a request fails.
*/

/** The owner names a face nobody is assigned to. */
export const assignFace = async (faceId: string, choice: NameChoice): Promise<string> => {
  const { id } =
    'person' in choice
      ? choice.person
      : await executeOrThrow(createPersonMutation, [{ personCreateDto: { name: choice.name } }]);
  await executeOrThrow(reassignFacesByIdMutation, [{ id, faceDto: { id: faceId } }]);
  return id;
};

/** A space editor does, for the space. */
export const assignSpaceFace = async (spaceId: string, faceId: string, choice: NameChoice): Promise<string> => {
  if ('person' in choice) {
    await attachSpacePersonFace({ id: spaceId, personId: choice.person.id, assetFaceId: faceId });
    return choice.person.id;
  }
  const { id } = await createSpacePerson({
    id: spaceId,
    sharedSpacePersonCreateDto: { name: choice.name, assetFaceId: faceId },
  });
  return id;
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
export const namePerson = async (person: AssetPerson, name: string): Promise<string> => {
  const { people } = await searchOwnedPickerPeople(name, {});
  const normalizedName = normalizeSearchString(name);
  const namesake = people.find(({ id, name }) => id !== person.id && normalizeSearchString(name) === normalizedName);
  const mergedId = namesake && (await mergePerson(person, namesake));
  if (mergedId) {
    return mergedId;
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
): Promise<string | undefined> => {
  const namesake = await findSpacePersonNamed(spaceId, name, personId);
  if (namesake) {
    const outcome = await confirmAndMergeSpacePerson({ spaceId, sourceId: personId, targetId: namesake.id });
    if (outcome !== 'declined') {
      return outcome === 'merged' ? namesake.id : undefined;
    }
  }
  await updateSpacePerson({ id: spaceId, personId, sharedSpacePersonUpdateDto: { name } });
  return personId;
};
