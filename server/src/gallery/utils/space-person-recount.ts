import type { LoggingRepository } from 'src/repositories/logging.repository.js';
import type { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';

/**
Runs `deleteFaces`, then counts the photos of the space people who held `faceIds` again. The delete takes their links to
the faces along, so they have to be read before it. A count that fails is logged only: the faces are gone by then, and
the caller still has work to do for the new ones.
*/
export const recountSpacePeopleAfter = async <T>(
  deps: { sharedSpaceRepository: SharedSpaceRepository; logger: LoggingRepository },
  faceIds: string[],
  deleteFaces: () => Promise<T>,
): Promise<T> => {
  if (faceIds.length === 0) {
    return deleteFaces();
  }

  const spacePersonIds = await deps.sharedSpaceRepository.getPersonIdsHoldingFaces(faceIds);
  const result = await deleteFaces();
  try {
    await deps.sharedSpaceRepository.recountPersons(spacePersonIds);
  } catch (error) {
    deps.logger.error(`Failed to count the photos of space people ${spacePersonIds.join(', ')} again: ${error}`);
  }
  return result;
};
