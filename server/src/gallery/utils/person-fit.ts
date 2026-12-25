import type { SystemConfig } from 'src/dtos/config.dto.js';
import type { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import type { FaceEmbeddingSearch, SearchRepository } from 'src/repositories/search.repository.js';

/** How many of the nearest faces to look at once a person has turned a face down. */
const NEIGHBOURS = 100;

type PersonFitInput = {
  faceId: string;
  /** The person recognition picked: the one of the nearest face that has a person. */
  personGroupId: string | null | undefined;
  /** The search recognition ran for the face, without its result limit. */
  search: Omit<FaceEmbeddingSearch, 'numResults' | 'hasPerson'>;
};

/**
Recognition hook for PersonService.handleRecognizeFaces (issue 1228). Upstream gives a face the person of its nearest
match, so one close member is enough: A joins B, C joins B, and strangers end up in one person, link by link. With
`maxPersonDistance` set, the face must also be near the average of the person's faces; if it is not, the other persons
near it are tried, nearest first. That takes a wider search: recognition itself only looks at the `minFaces` nearest
faces, the face included, so the person that turned it down is usually the only one among them.

A face that fits none of them may still start a person, but only on faces that have none yet. Counting the faces of the
persons that just turned it down would give every such face a person of its own.
*/
export const findFittingPerson = async (
  faceIdentityRepository: Pick<FaceIdentityRepository, 'getPersonsNearFace'>,
  searchRepository: Pick<SearchRepository, 'searchFaces'>,
  { facialRecognition }: SystemConfig['machineLearning'],
  { faceId, personGroupId, search }: PersonFitInput,
): Promise<{ personGroupId?: string; mayStartPerson: boolean }> => {
  const maxDistance = facialRecognition.maxPersonDistance ?? 0;
  if (!personGroupId || maxDistance <= 0) {
    return { personGroupId: personGroupId ?? undefined, mayStartPerson: true };
  }

  const picked = await faceIdentityRepository.getPersonsNearFace(faceId, [personGroupId], maxDistance);
  if (picked.has(personGroupId)) {
    return { personGroupId, mayStartPerson: true };
  }

  const { minFaces } = facialRecognition;
  const neighbours = await searchRepository.searchFaces({ ...search, numResults: Math.max(NEIGHBOURS, minFaces) });
  const others = new Set(neighbours.flatMap((neighbour) => neighbour.personGroupId ?? []));
  others.delete(personGroupId);
  const fitting = await faceIdentityRepository.getPersonsNearFace(faceId, [...others], maxDistance);
  const nearest = [...others].find((candidate) => fitting.has(candidate));
  if (nearest) {
    return { personGroupId: nearest, mayStartPerson: true };
  }

  // The face itself is one of these, as it is in recognition's own count.
  const unassigned = neighbours.filter((neighbour) => !neighbour.personGroupId).length;
  return { mayStartPerson: unassigned >= minFaces };
};

/**
The distance above which an unassigned face is suggested for a named person. Normally the recognition distance: anything
closer has been assigned already. With `maxPersonDistance` or `minFaceSize` on, a close face can have been turned down, so
close faces are suggested too; otherwise nobody would ever see them.
*/
export const suggestionMinDistance = ({ facialRecognition }: SystemConfig['machineLearning']) =>
  (facialRecognition.maxPersonDistance ?? 0) > 0 || (facialRecognition.minFaceSize ?? 0) > 0
    ? -1
    : facialRecognition.maxDistance;
