import { BadRequestException, NotFoundException } from '@nestjs/common';
import { AuthDto } from 'src/dtos/auth.dto.js';
import type { AssetFaceResponseDto, PersonResponseDto } from 'src/dtos/person.dto.js';
import { CacheControl, Permission } from 'src/enum.js';
import type { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import type { PersonCoverRepository } from 'src/gallery/repositories/person-cover.repository.js';
import type { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import {
  fillFromUploader,
  forOtherMember,
  lacksDetails,
  mayFillFromUploader,
} from 'src/gallery/utils/uploader-person-details.js';
import type { AccessRepository } from 'src/repositories/access.repository.js';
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
  private galleryPerson: GalleryPersonRepository;
  private covers: PersonCoverRepository;
  private media: BackendMediaServer;
  private sharedSpace: SharedSpaceRepository;

  constructor(deps: {
    accessRepository: AccessRepository;
    galleryPersonRepository: GalleryPersonRepository;
    personCoverRepository: PersonCoverRepository;
    backendMedia: BackendMediaServer;
    sharedSpaceRepository: SharedSpaceRepository;
  }) {
    this.access = deps.accessRepository;
    this.galleryPerson = deps.galleryPersonRepository;
    this.covers = deps.personCoverRepository;
    this.media = deps.backendMedia;
    this.sharedSpace = deps.sharedSpaceRepository;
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

  async thumbnail(
    auth: AuthDto,
    person: ViewedPerson & { identityId: string | null; faceAssetId: string | null; thumbnailPath: string },
  ): Promise<ImmichMediaResponse | undefined> {
    if (person.ownerId === auth.user.id) {
      return person.identityId ? this.spaceCover(auth, person.personGroupId) : undefined;
    }
    if (!person.thumbnailPath) {
      return;
    }
    await this.requireShown(auth, person);
    if (!person.faceAssetId) {
      return;
    }

    const viewerId = auth.user.id;
    const personId = person.personGroupId;
    const cover = await this.galleryPerson.getRepresentativeFaceForUpdate({
      personId,
      assetFaceId: person.faceAssetId,
      viewerId,
    });
    if (cover && (await this.canReadAsset(auth, cover.assetId))) {
      return;
    }

    const [visible] = await this.galleryPerson.getRepresentativeFaces({
      personId,
      take: 1,
      skip: 0,
      scope: { memberUserId: viewerId },
      hasElevatedPermission: false,
      viewerId,
    });
    const face = visible
      ? await this.galleryPerson.getRepresentativeFaceForUpdate({ personId, assetFaceId: visible.id, viewerId })
      : undefined;
    const sourcePath = face ? await this.media.getFaceThumbnailSource(face) : undefined;
    if (!face || !sourcePath) {
      throw new NotFoundException();
    }
    return this.media.generateFaceThumbnailResponse(face, sourcePath);
  }

  private async spaceCover(auth: AuthDto, personGroupId: string): Promise<ImmichMediaResponse | undefined> {
    const faces = await this.covers.getSpaceCoversForOwner(personGroupId, auth.user.id);
    if (faces.length === 0) {
      return;
    }
    const allowed = await checkAccess(this.access, {
      auth,
      permission: Permission.AssetRead,
      ids: faces.map((face) => face.assetId),
    });
    for (const face of faces) {
      if (!allowed.has(face.assetId)) {
        continue;
      }
      const source = await this.media.getFaceThumbnailSource(face);
      if (source) {
        return this.media.generateFaceThumbnailResponse(face, source, {
          cacheControl: CacheControl.PrivateWithoutCache,
        });
      }
    }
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
