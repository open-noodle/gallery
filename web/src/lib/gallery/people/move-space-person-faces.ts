import { attachSpacePersonFace, createSpacePerson, deleteSpacePerson, getSpaceAssetFaces } from '@immich/sdk';

type Move = {
  spaceId: string;
  /** The person the photos were wrongly matched to. */
  personId: string;
  assetIds: string[];
  /** Somebody in the space, or the name of somebody new. */
  to: { id: string } | { name: string };
};

/**
"Fix incorrect match" for a space: gives the person's faces on each photo to somebody else. Every face the person has on
a photo moves, as in the owner's version (`PersonService.reassignFaces`). There is no request for several photos, so
they go one by one, and one that fails does not stop the rest.

`movedIds` are the photos that no longer show the person. The others failed, with the first `error`, or have no face of
the person.
*/
export const moveSpacePersonFaces = async ({ spaceId, personId, assetIds, to }: Move) => {
  // Not created from a face: the server would answer with the person that face already belongs to.
  const target =
    'id' in to ? to : await createSpacePerson({ id: spaceId, sharedSpacePersonCreateDto: { name: to.name } });

  const movedIds: string[] = [];
  let error: unknown;
  let isTargetUsed = 'id' in to;
  for (const assetId of assetIds) {
    try {
      const faces = await getSpaceAssetFaces({ id: spaceId, assetId });
      const wrongFaces = faces.filter(({ spacePersonId }) => spacePersonId === personId);
      for (const { id: assetFaceId } of wrongFaces) {
        await attachSpacePersonFace({ id: spaceId, personId: target.id, assetFaceId });
        isTargetUsed = true;
      }
      if (wrongFaces.length > 0) {
        movedIds.push(assetId);
      }
    } catch (error_) {
      error ??= error_;
    }
  }

  if (!isTargetUsed) {
    try {
      await deleteSpacePerson({ id: spaceId, personId: target.id });
    } catch (error_) {
      error ??= error_;
    }
  }
  return { movedIds, error };
};
