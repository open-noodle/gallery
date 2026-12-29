import type { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';

/**
Runs `deleteFaces`, then counts the photos of the space people who held those faces again. The delete takes their links
to the faces along, so they have to be read before it.
*/
export const recountSpacePeopleAfter = async <T>(
  sharedSpaceRepository: SharedSpaceRepository,
  faceIds: string[],
  deleteFaces: () => Promise<T>,
): Promise<T> => {
  if (faceIds.length === 0) {
    return deleteFaces();
  }

  const spacePersonIds = await sharedSpaceRepository.getPersonIdsHoldingFaces(faceIds);
  const result = await deleteFaces();
  await sharedSpaceRepository.recountPersons(spacePersonIds);
  return result;
};
