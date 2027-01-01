import type { Kysely } from 'kysely';
import type { UpdateFacesData } from 'src/repositories/person.repository.js';
import type { DB } from 'src/schema/index.js';

export const faceReassignment = (
  db: Kysely<DB>,
  { oldPersonGroupId, faceIds, ownerId, newPersonGroupId }: UpdateFacesData,
) =>
  db
    .updateTable('asset_face')
    .from('asset')
    .whereRef('asset_face.assetId', '=', 'asset.id')
    .set({ personGroupId: newPersonGroupId })
    .$if(!!oldPersonGroupId, (qb) => qb.where('asset_face.personGroupId', '=', oldPersonGroupId!))
    .$if(!!faceIds, (qb) => qb.where('asset_face.id', 'in', faceIds!))
    .$if(!!ownerId, (qb) => qb.where('asset.ownerId', '=', ownerId!));
