import { BadRequestException, NotFoundException } from '@nestjs/common';
import { AuthDto } from 'src/dtos/auth.dto.js';
import type { AssetFaceResponseDto, PersonResponseDto } from 'src/dtos/person.dto.js';
import { Permission } from 'src/enum.js';
import type { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import type { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import { privateViewerOptionArgs } from 'src/gallery/utils/private-where.js';
import {
  fillFromUploader,
  forOtherMember,
  lacksDetails,
  mayFillFromUploader,
} from 'src/gallery/utils/uploader-person-details.js';
import type { AccessRepository } from 'src/repositories/access.repository.js';
import type { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import type { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { checkAccess } from 'src/utils/access.js';
import type { ImmichMediaResponse } from 'src/utils/file.js';

/*
What a member reads about a person another account owns (#1317). `person` is the owner's private row. A member reads
the person only through a profile one of their spaces shows: a visible space person for it, which the owner has not
hidden. They then get the name and birthday that profile shows, and never the
owner's favorite, color or file path. Shared albums and partner sharing have no space to show a name, so `GET /faces`
keeps #796's behaviour for them, and the person itself stays closed to them. A member who also has the photo through one
of those keeps the owner's name and birthday on `GET /faces` where the space has none (#917), unless the owner turned off
sharing person names there.

A viewer's own photo can carry another account's person too: a space editor may put theirs on it (#992). The viewer reads
that person only while a space shows it to them, so without one the face has no person (#1790).
*/
const denied = () => new BadRequestException('Not found or no person.read access');

type ViewedPerson = { personGroupId: string; ownerId: string; isHidden: boolean };
type FaceRow = { person?: { personGroupId: string; ownerId: string } | null };
/** Built once per service by `GalleryBaseService.initGallery`, as `this.personViewerReads`. */
export class PersonViewerReads {
  private access: AccessRepository;
  private faceIdentity: FaceIdentityRepository;
  private galleryPerson: GalleryPersonRepository;
  private media: BackendMediaServer;
  private sharedSpace: SharedSpaceRepository;

  constructor(deps: {
    accessRepository: AccessRepository;
    faceIdentityRepository: FaceIdentityRepository;
    galleryPersonRepository: GalleryPersonRepository;
    backendMedia: BackendMediaServer;
    sharedSpaceRepository: SharedSpaceRepository;
  }) {
    this.access = deps.accessRepository;
    this.faceIdentity = deps.faceIdentityRepository;
    this.galleryPerson = deps.galleryPersonRepository;
    this.media = deps.backendMedia;
    this.sharedSpace = deps.sharedSpaceRepository;
  }

  /** The identity-wide person the reader holds a row for, counted and named for them under private mode. */
  resolvedPerson(auth: AuthDto, identityId: string) {
    return this.faceIdentity.getResolvedPersonByIdentityId(auth.user.id, identityId, ...privateViewerOptionArgs(auth));
  }

  /** The person a profile the reader may open shows, under private mode. */
  accessiblePerson(auth: AuthDto, profileId: string) {
    return this.faceIdentity.getAccessiblePersonByProfileId(auth.user.id, profileId, ...privateViewerOptionArgs(auth));
  }

  /** An identity's photo and face counts as the reader sees them, under private mode. */
  accessibleStatistics(auth: AuthDto, identityId: string) {
    return this.faceIdentity.getAccessiblePersonStatistics(auth.user.id, identityId, ...privateViewerOptionArgs(auth));
  }

  /**
  The profile a space shows another member for `person`, or undefined for its owner. Refuses a member when the owner
  hid the person or none of their spaces shows it, the same way for every person read.
  */
  async requireShown(auth: AuthDto, person: ViewedPerson) {
    if (person.ownerId === auth.user.id) {
      return;
    }
    if (person.isHidden) {
      throw denied();
    }
    const metadata = await this.galleryPerson.getSpaceMetadataForViewer({
      viewerId: auth.user.id,
      personIds: [person.personGroupId],
      privateViewer: privateViewer(auth),
    });
    const shown = metadata.get(person.personGroupId);
    if (!shown) {
      throw denied();
    }
    return shown;
  }

  /** `GET /people/:id` for a reader who does not own the person. */
  async person(auth: AuthDto, person: ViewedPerson, response: PersonResponseDto): Promise<PersonResponseDto> {
    const shown = await this.requireShown(auth, person);
    if (!shown) {
      return response;
    }
    return {
      ...forOtherMember(response, shown),
      // Clients open the person through this profile, which is what scopes their photos, thumbnail and edits.
      primaryProfile: { type: 'space-person', id: shown.spacePersonId, spaceId: shown.spaceId },
      filterId: `space-person:${shown.spacePersonId}`,
    };
  }

  /**
  `GET /faces`: replaces another member's person on each face with what the asset's space shows them, and leaves a
  face whose person the space does not show without a person. A viewer who also reads the photo through a shared album
  or partner sharing keeps what that shows where the space has nothing, except for a person hidden in the space or an
  uploader who does not share person names there. On the viewer's own photo there is no uploader to fall back to.
  */
  async faces(auth: AuthDto, assetId: string, rows: FaceRow[], faces: AssetFaceResponseDto[]): Promise<void> {
    const ownerByPersonId = new Map(
      rows.flatMap(({ person }) => (person ? [[person.personGroupId, person.ownerId]] : [])),
    );
    const others = faces.filter((face) => face.person && ownerByPersonId.get(face.person.id) !== auth.user.id);
    if (others.length === 0) {
      return;
    }
    const [space, ownsPhoto] = await Promise.all([
      this.sharedSpace.findSpaceForAssetAndUser(assetId, auth.user.id),
      this.ownsAsset(auth, assetId),
    ]);
    if (!space) {
      if (ownsPhoto) {
        for (const face of others) {
          face.person = null;
        }
      }
      return;
    }
    const metadata = await this.galleryPerson.getSpaceMetadataForViewer({
      viewerId: auth.user.id,
      spaceId: space.spaceId,
      personIds: others.map((face) => face.person!.id),
      privateViewer: privateViewer(auth),
    });
    const lacking = others.filter((face) => {
      const shown = metadata.get(face.person!.id);
      return !shown || lacksDetails(shown);
    });
    const canFill =
      !ownsPhoto &&
      lacking.length > 0 &&
      (await mayFillFromUploader({ access: this.access, sharedSpace: this.sharedSpace }, auth.user.id, assetId));
    // `metadata` leaves out people hidden in the space, so ask which of the rest have a profile there at all.
    const profiles = canFill
      ? await this.sharedSpace.findSpacePersonsByLinkedPersonIds(
          space.spaceId,
          lacking.map((face) => face.person!.id),
        )
      : undefined;
    for (const face of others) {
      const person = face.person!;
      const shown = metadata.get(person.id);
      if (shown) {
        face.person = forOtherMember(person, canFill ? fillFromUploader(shown, person) : shown);
      } else if (profiles && !profiles.has(person.id)) {
        face.person = forOtherMember(person, person);
      } else {
        // A person the space does not show stays off the face: its id leads only to reads that refuse the member.
        face.person = null;
      }
    }
  }

  /**
  `GET /assets/:id` for the photo's owner: the same answer as `faces` for the people on it. Another account's person
  stays only as the space shows them.
  */
  async peopleOnOwnPhoto(
    auth: AuthDto,
    assetId: string,
    rows: FaceRow[],
    people: PersonResponseDto[],
  ): Promise<PersonResponseDto[]> {
    const otherIds = new Set<string>();
    for (const { person } of rows) {
      if (person && person.ownerId !== auth.user.id) {
        otherIds.add(person.personGroupId);
      }
    }
    if (otherIds.size === 0) {
      return people;
    }
    const space = await this.sharedSpace.findSpaceForAssetAndUser(assetId, auth.user.id);
    const metadata = space
      ? await this.galleryPerson.getSpaceMetadataForViewer({
          viewerId: auth.user.id,
          spaceId: space.spaceId,
          personIds: [...otherIds],
          privateViewer: privateViewer(auth),
        })
      : undefined;
    const visible: PersonResponseDto[] = [];
    for (const person of people) {
      const shown = person.isHidden ? undefined : metadata?.get(person.id);
      if (!otherIds.has(person.id)) {
        visible.push(person);
      } else if (shown) {
        visible.push(forOtherMember(person, shown));
      }
    }
    return visible;
  }

  /**
  `GET /people/:id/thumbnail`. A person's stored thumbnail is one crop for every reader. When the reader cannot open the
  photo it was cut from (another member, or the owner while a private photo is locked away), this returns a crop of the
  same person's face on a photo they can open: the largest, then the newest (specs/2026-12-27-private-mode-design.md,
  "Counts and covers"). Undefined means the stored thumbnail is fine to serve; no such face is a 404.
  */
  async thumbnail(
    auth: AuthDto,
    person: ViewedPerson & { faceAssetId: string | null },
  ): Promise<ImmichMediaResponse | undefined> {
    const isOwner = person.ownerId === auth.user.id;
    await this.requireShown(auth, person);
    if (!person.faceAssetId) {
      return;
    }

    const viewerId = auth.user.id;
    const personId = person.personGroupId;
    const viewer = privateViewer(auth);
    if (isOwner) {
      // The owner's own Locked Folder rules are requireThumbnailAccess's (#869); here only private mode decides. The
      // stored crop was cut from the face's photo whatever state that photo is in now (trashed, offline), so the
      // photo is read without those filters.
      const coverAssetId = await this.galleryPerson.getFaceAssetIdAnyState(person.faceAssetId);
      const hidden =
        coverAssetId && (await this.access.assetPrivate.getDeniedIds(viewer, 'asset', new Set([coverAssetId])));
      if (!hidden || hidden.size === 0) {
        return;
      }
    } else {
      const cover = await this.galleryPerson.getRepresentativeFaceForUpdate({
        personId,
        assetFaceId: person.faceAssetId,
        viewerId,
        privateViewer: viewer,
      });
      if (cover && (await this.canReadAsset(auth, cover.assetId))) {
        return;
      }
    }

    const [visible] = await this.galleryPerson.getRepresentativeFaces({
      personId,
      take: 1,
      skip: 0,
      scope: isOwner ? undefined : { memberUserId: viewerId },
      hasElevatedPermission: isOwner ? auth.session?.hasElevatedPermission : false,
      viewerId,
      privateViewer: viewer,
      order: 'largest',
    });
    const face = visible
      ? await this.galleryPerson.getRepresentativeFaceForUpdate({
          personId,
          assetFaceId: visible.id,
          viewerId,
          privateViewer: viewer,
        })
      : undefined;
    const sourcePath = face ? await this.media.getFaceThumbnailSource(face) : undefined;
    if (!face || !sourcePath) {
      throw new NotFoundException();
    }
    return this.media.generateFaceThumbnailResponse(face, sourcePath);
  }

  private async ownsAsset(auth: AuthDto, assetId: string) {
    const owned = await this.access.asset.checkOwnerAccess(
      auth.user.id,
      new Set([assetId]),
      auth.session?.hasElevatedPermission,
    );
    return owned.has(assetId);
  }

  private async canReadAsset(auth: AuthDto, assetId: string) {
    const allowed = await checkAccess(this.access, { auth, permission: Permission.AssetRead, ids: [assetId] });
    return allowed.has(assetId);
  }
}
