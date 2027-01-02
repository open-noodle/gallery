import { ForbiddenException } from '@nestjs/common';
import type { ShallowDehydrateObject } from 'kysely';
import type { AssetFace } from 'src/database.js';
import { AssetResponseDto } from 'src/dtos/asset-response.dto.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { SystemConfig } from 'src/dtos/config.dto.js';
import type { SpatialSceneRepository } from 'src/gallery/repositories/spatial-scene.repository.js';
import { checkAssetEditAccess } from 'src/gallery/utils/access-grants.js';
import type { PersonViewerReads } from 'src/gallery/utils/person-viewer-reads.js';
import { privateViewerOptionArgs } from 'src/gallery/utils/private-where.js';
import { isSpatialSceneEnabled, isSpatialSceneOffered } from 'src/gallery/utils/spatial-scene.js';
import {
  fillFromUploader,
  forOtherMember,
  lacksDetails,
  mayFillFromUploader,
} from 'src/gallery/utils/uploader-person-details.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import type { LinkedSpacePerson, SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { asDateString, asDateTimeString } from 'src/utils/date.js';
import { applyResolvedIdentityMetadata } from 'src/utils/person-identity.js';

type AssetResponseOverlayDependencies = {
  access: AccessRepository;
  faceIdentity: FaceIdentityRepository;
  personViewerReads: PersonViewerReads;
  sharedSpace: SharedSpaceRepository;
  spatialScene: SpatialSceneRepository;
  getConfig: () => Promise<SystemConfig>;
};

/**
Fork overlay on GET /assets/:id (AssetService.get), applied after upstream maps the asset: space-scoped people
(named in `spaceId`, or the space the server finds for the viewer; the uploader's names fill in for a viewer who also
reads the photo through an album or partner sharing), the owner's identity-resolved names and
birthdays, hidden-people filtering for album and partner viewers, `canEdit`, and `spatialScene` with
`spatialSceneChoice`. Shared-link sessions get only the two Spatial Scene fields; the rest is left as upstream
returns them.
*/
export const applyAssetResponseOverlay = async (
  deps: AssetResponseOverlayDependencies,
  {
    auth,
    id,
    spaceId,
    data,
    faces,
  }: {
    auth: AuthDto;
    id: string;
    spaceId?: string;
    data: AssetResponseDto;
    faces: ShallowDehydrateObject<AssetFace>[];
  },
): Promise<void> => {
  // Before the shared-link return: a link viewer may open the depth map like any other view of the photo.
  Object.assign(data, await resolveSpatialScene(deps, id, faces));

  if (auth.sharedLink) {
    return;
  }

  // Private mode: the owner's own fact about the photo; nobody else is served a private photo to describe.
  if (data.ownerId === auth.user.id) {
    data.isPrivate = await deps.access.assetPrivate.isMarked(id);
  }

  if (spaceId) {
    const member = await deps.sharedSpace.getMember(spaceId, auth.user.id);
    if (!member) {
      throw new ForbiddenException('Not a member of this space');
    }

    const hasSpaceAccess = await deps.access.spaceAsset.checkSpaceAccessForSpace(auth.user.id, spaceId, new Set([id]));
    // The response must carry the space it was resolved in whether the caller named the space or
    // the server inferred it (the `else` branch below sets the same field). Without this, a client
    // that re-reads WITH `spaceId` gets an asset whose `resolvedSpaceId` is suddenly absent, and
    // any affordance gated on an effective space id -- `canEditSpacePeople`, which falls back to
    // `resolvedSpaceId` when the route carries no space -- silently switches itself off. That is
    // exactly what made the People-row edit controls vanish after a face edit on /photos/:id.
    data.resolvedSpaceId = spaceId;

    if (hasSpaceAccess.size === 0 || !data.people) {
      data.people = [];
    } else {
      await resolveSpacePeople(deps, { auth, id, spaceId, data });
    }
  } else if (data.ownerId === auth.user.id) {
    // The owner is viewing their own asset with no space context. A name or birthday set in a
    // shared space is resolved at read time against the face identity and is never written back
    // to `person` (see PersonService.getById). Without overlaying that resolution here, the raw
    // person row carries a null birthDate and the asset detail view shows no age.
    // Another account's person on the photo is shown as the space shows it, or not at all (#1790).
    data.people &&= await deps.personViewerReads.peopleOnOwnPhoto(auth, id, faces, data.people);
    await applyResolvedPersonMetadata(deps, auth, data, faces);
  } else {
    // No spaceId — try to find a space containing this asset for this user
    const spaceForAsset = await deps.sharedSpace.findSpaceForAssetAndUser(id, auth.user.id);
    if (spaceForAsset) {
      await resolveSpacePeople(deps, { auth, id, spaceId: spaceForAsset.spaceId, data });
      data.resolvedSpaceId = spaceForAsset.spaceId;
    } else {
      // #796: no space contains this asset for the viewer, so they reach it through an album
      // share or partner sharing. Read access to the asset carries read access to who is in it —
      // minus anyone the owner marked hidden, which must not leak off-box.
      data.people = (data.people || []).filter((person) => !person.isHidden);
    }
  }

  // #734: resolve editability once, here, where the space context already is. Never in
  // mapAsset — it has no AuthDto and feeds list endpoints, where this would be N+1.
  const editable = await checkAssetEditAccess(deps.access, { auth, ids: [id] });
  data.canEdit = editable.has(id);
};

const resolveSpatialScene = async (
  deps: AssetResponseOverlayDependencies,
  id: string,
  faces: ShallowDehydrateObject<AssetFace>[],
): Promise<Pick<AssetResponseDto, 'spatialScene' | 'spatialSceneChoice' | 'spatialSceneDepthMapCreatedAt'>> => {
  const { machineLearning } = await deps.getConfig();
  if (!isSpatialSceneEnabled(machineLearning)) {
    return { spatialScene: false };
  }
  const scene = await deps.spatialScene.get(id);
  if (!scene) {
    // A choice can come before the map: offering it on a photo without one queues the map.
    return { spatialScene: false, spatialSceneChoice: await deps.spatialScene.getOffer(id) };
  }
  return {
    spatialScene: isSpatialSceneOffered(scene, machineLearning.spatialScene, faces),
    spatialSceneChoice: scene.offered,
    spatialSceneDepthMapCreatedAt: asDateTimeString(scene.createdAt),
  };
};

const applyResolvedPersonMetadata = async (
  deps: AssetResponseOverlayDependencies,
  auth: AuthDto,
  data: AssetResponseDto,
  faces: ShallowDehydrateObject<AssetFace>[],
) => {
  const people = data.people;
  if (!people?.length) {
    return;
  }

  const identityByPersonId = new Map<string, string>();
  for (const face of faces) {
    if (face.person?.ownerId === auth.user.id && face.person.identityId) {
      identityByPersonId.set(face.person.personGroupId, face.person.identityId);
    }
  }

  // Shared with PersonService.getFacesById, the sibling read path the Info panel uses for the
  // owner — the two have to resolve identically or the age appears on one surface only (#808).
  await applyResolvedIdentityMetadata({
    people,
    identityByPersonId,
    resolve: (identityId) =>
      deps.faceIdentity.getResolvedPersonByIdentityId(auth.user.id, identityId, ...privateViewerOptionArgs(auth)),
  });
};

/**
Replaces `data.people` with the people `spaceId` shows. A viewer who also reads the photo through a shared album or
partner sharing keeps the uploader's name, birthday or person where the space has none (#917), unless the uploader turned
off sharing person names there.
*/
const resolveSpacePeople = async (
  deps: AssetResponseOverlayDependencies,
  { auth, id, spaceId, data }: { auth: AuthDto; id: string; spaceId: string; data: AssetResponseDto },
) => {
  const people = data.people ?? [];
  const spacePersonMap = await deps.sharedSpace.findSpacePersonsByLinkedPersonIds(
    spaceId,
    people.map((person) => person.id),
  );
  // Copied before the space's profile, its `isHidden` included, replaces what the uploader set.
  const uploaderPeople = new Map(
    people.filter((person) => !person.isHidden).map((person) => [person.id, { ...person }]),
  );
  applySpacePeople(data, spacePersonMap);

  const candidates = people.filter((person) => !spacePersonMap.get(person.id)?.isHidden);
  const isLacking = candidates.some(
    (person) => uploaderPeople.has(person.id) && (!person.spacePersonId || lacksDetails(person)),
  );
  const canFill = isLacking && data.ownerId !== auth.user.id && (await mayFillFromUploader(deps, auth.user.id, id));

  data.people = candidates.flatMap((person) => {
    const uploader = canFill ? uploaderPeople.get(person.id) : undefined;
    if (!person.spacePersonId) {
      return uploader ? [forOtherMember(uploader, uploader)] : [];
    }
    return [uploader ? { ...person, ...fillFromUploader(person, uploader) } : person];
  });
};

const applySpacePeople = (data: AssetResponseDto, spacePersonMap: Map<string, LinkedSpacePerson>) => {
  for (const person of data.people || []) {
    const spacePerson = spacePersonMap.get(person.id);
    if (!spacePerson) {
      continue;
    }

    person.spacePersonId = spacePerson.id;
    person.isHidden = spacePerson.isHidden;

    const name = spacePerson.name;
    if (name !== undefined) {
      person.name = name ?? '';
    }

    person.thumbnailPath = '';

    if (spacePerson.birthDate !== undefined) {
      person.birthDate = asDateString(spacePerson.birthDate);
    }

    if (spacePerson.updatedAt !== undefined) {
      person.updatedAt = asDateTimeString(spacePerson.updatedAt);
    }

    if (spacePerson.type) {
      person.type = spacePerson.type;
    }
  }
};
