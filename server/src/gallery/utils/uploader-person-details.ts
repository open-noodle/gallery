import type { PersonResponseDto } from 'src/dtos/person.dto.js';
import type { AccessRepository } from 'src/repositories/access.repository.js';
import type { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';

/*
A photo's people for a viewer who reaches it both through a space and through a shared album or partner sharing (#917).
The album alone shows the uploader's names and birthdays (#796), so a space that has none for a person must not take
them away. What the space does say still wins, and nobody hidden by the space or by the uploader is shown. An uploader
who turned off **Share person names** in a space that gives the viewer the photo keeps their names out of it, also after
they left that space: nothing fills in then, although the album alone would show it.
*/

type PersonDetails = { name: string | null; birthDate: string | null };

const isBlank = (name: string | null | undefined) => !name?.trim();

/** Another account's person with `details` as name and birthday, and without that account's favorite, color or file path. */
export const forOtherMember = (response: PersonResponseDto, details?: PersonDetails): PersonResponseDto => ({
  ...response,
  name: details?.name ?? '',
  birthDate: details?.birthDate ?? null,
  isFavorite: false,
  color: undefined,
  thumbnailPath: '',
});

export const lacksDetails = ({ name, birthDate }: PersonDetails) => isBlank(name) || !birthDate;

/** What the space says, with the uploader's name and birthday each filling in where it says nothing. */
export const fillFromUploader = (space: PersonDetails, uploader: PersonDetails): PersonDetails => ({
  name: isBlank(space.name) ? uploader.name : space.name,
  birthDate: space.birthDate ?? uploader.birthDate,
});

/** True when the viewer reads the asset through a shared album or partner sharing, whatever their spaces give them. */
const readsThroughAlbumOrPartner = async (
  access: AccessRepository,
  userId: string,
  assetId: string,
): Promise<boolean> => {
  const byAlbum = await access.asset.checkAlbumAccess(userId, new Set([assetId]));
  if (byAlbum.has(assetId)) {
    return true;
  }
  const byPartner = await access.asset.checkPartnerAccess(userId, new Set([assetId]));
  return byPartner.has(assetId);
};

/** Whether the uploader's names and birthdays may fill in for a viewer who has the asset through a space. */
export const mayFillFromUploader = async (
  deps: { access: AccessRepository; sharedSpace: SharedSpaceRepository },
  userId: string,
  assetId: string,
): Promise<boolean> =>
  (await readsThroughAlbumOrPartner(deps.access, userId, assetId)) &&
  !(await deps.sharedSpace.isUploaderWithholdingNames(assetId, userId));
