import { BadRequestException, ForbiddenException, Injectable, NotFoundException } from '@nestjs/common';
import { AuthDto } from 'src/dtos/auth.dto.js';
import {
  DetachScopedPersonDto,
  MergeScopedPeopleDto,
  PeopleFaceStatisticsResponseDto,
  PeopleStatisticsResponseDto,
  PersonFacePageQueryDto,
  PersonFacePageResponseDto,
  PersonResponseDto,
  PersonSearchDto,
  RepresentativeFaceUpdateDto,
  mapPerson,
} from 'src/dtos/person.dto.js';
import { JobName, Permission } from 'src/enum.js';
import type { ScatteredPeopleResponseDto } from 'src/gallery/dtos/scattered-people.dto.js';
import { crossOwnerMergeAuthorizer, resolveMinimumFaceCount } from 'src/gallery/utils/people-config.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { BaseService } from 'src/services/base.service.js';
import type { MergeAuthorizer } from 'src/services/identity-merge-propagation.service.js';
import { asDateTimeString } from 'src/utils/date.js';
import { ImmichMediaResponse } from 'src/utils/file.js';
import { findOrFail } from 'src/utils/misc.js';

/** `PersonService.getThumbnail`'s access check: owner or shared-space reader, and never a Locked Folder crop. */
export const requireThumbnailAccess = async (accessRepository: AccessRepository, auth: AuthDto, id: string) => {
  const ids = new Set([id]);
  const ownerAccess = await accessRepository.galleryPerson.checkOwnerAccess(auth.user.id, ids);
  const isOwner = ownerAccess.has(id);
  if (!isOwner) {
    const isShared = await accessRepository.galleryPerson.checkSharedSpaceAccess(auth.user.id, ids);
    if (!isShared.has(id)) {
      throw new BadRequestException('Not found or no person.read access');
    }
  }

  // Fork (#869 follow-up): both arms above grant person.read off ANY reachable face, while the thumbnail
  // is a crop of the representative face's photo specifically. The owner needs an elevated session to be
  // handed back a crop of their own Locked Folder photo; a shared-space viewer must never receive one at
  // all — the folder belongs to the owner, so the viewer's own elevation says nothing about it.
  if (isOwner && auth.session?.hasElevatedPermission) {
    return;
  }

  const isUnlocked = await accessRepository.galleryPerson.checkUnlockedThumbnailAccess(ids);
  if (!isUnlocked.has(id)) {
    throw new BadRequestException('Not found or no person.read access');
  }
};

/**
What the Face Cleanup console calls a scattered person (specs/2026-12-22-scattered-people-design.md). 0.5 is also where
automatic identity repair stops trusting that a face belongs to a person.
*/
const SCATTERED_PERSON = { minFaces: 50, minAverageDistance: 0.5 };
const SCATTERED_PERSON_SAMPLE_SIZE = 200;
const SCATTERED_PEOPLE_LIMIT = 100;

@Injectable()
export class GalleryPeopleService extends BaseService {
  /** Lists people of every user: admin-only at the controller. */
  async getScatteredPeople(): Promise<ScatteredPeopleResponseDto> {
    const { image } = await this.getConfig({ withCache: true });
    const people = await this.galleryPersonRepository.getScatteredPeople({
      ...SCATTERED_PERSON,
      sampleSize: SCATTERED_PERSON_SAMPLE_SIZE,
      previewSize: image.preview.size,
      limit: SCATTERED_PEOPLE_LIMIT,
    });
    return { ...SCATTERED_PERSON, people };
  }

  private async crossOwnerMergeAuthorizer(dto: { confirmCrossOwner?: boolean }): Promise<MergeAuthorizer> {
    return crossOwnerMergeAuthorizer(await this.getConfig({ withCache: false }), dto);
  }

  private async resolveMinimumFaceCount(auth: AuthDto): Promise<number> {
    return resolveMinimumFaceCount(
      await this.getConfig({ withCache: false }),
      await this.userRepository.getMetadata(auth.user.id),
    );
  }

  async getPeopleStatistics(auth: AuthDto, dto: PersonSearchDto): Promise<PeopleStatisticsResponseDto> {
    if (dto.closestPersonId || dto.closestAssetId) {
      throw new BadRequestException('closestPersonId and closestAssetId are not supported for people statistics');
    }

    const minimumFaceCount = await this.resolveMinimumFaceCount(auth);

    if (dto.withSharedSpaces) {
      return this.faceIdentityRepository.getAccessiblePeopleStatistics(auth.user.id, {
        minimumFaceCount,
      });
    }

    return this.galleryPersonRepository.getPeopleOverviewStatistics(auth.user.id, {
      minimumFaceCount,
    });
  }

  async getPeopleFaceStatistics(auth: AuthDto, dto: PersonSearchDto): Promise<PeopleFaceStatisticsResponseDto> {
    if (dto.closestPersonId || dto.closestAssetId) {
      throw new BadRequestException('closestPersonId and closestAssetId are not supported for people face statistics');
    }

    const minimumFaceCount = await this.resolveMinimumFaceCount(auth);

    if (dto.withSharedSpaces) {
      return this.faceIdentityRepository.getAccessiblePeopleFaceStatistics(auth.user.id, {
        minimumFaceCount,
      });
    }

    return this.galleryPersonRepository.getPeopleFaceStatistics(auth.user.id, {
      minimumFaceCount,
    });
  }

  /**
  The scoped merge (POST /people/same-person): merge people named by scoped refs — the actor's own people and
  any space person they can repair. The planner resolves and RBAC-checks the refs, collapses profiles that
  would land in the same scope, and propagates the identity merge everywhere it is attached (issue #733).
  
  The only thing gated here is the destructive cross-owner case: a merge that would combine two of ANOTHER
  user's people. Re-pointing another owner's single person is free — that is what recognition does on its own.
  */
  async mergeScopedPeople(auth: AuthDto, dto: MergeScopedPeopleDto): Promise<void> {
    await this.identityMergePropagationService.mergeScopedProfiles(
      auth,
      dto,
      await this.crossOwnerMergeAuthorizer(dto),
    );
  }

  async detachScopedPerson(auth: AuthDto, dto: DetachScopedPersonDto): Promise<void> {
    const resolved = await this.faceIdentityRepository.resolveDetachRef(auth.user.id, dto.profile);
    if (!resolved.accessible) {
      throw new BadRequestException('Person was not found or is not accessible');
    }
    if (!resolved.allBackingFacesRepairable) {
      throw new ForbiddenException('Cannot detach a profile whose faces also back inaccessible profiles');
    }

    await this.faceIdentityRepository.detachScopedProfile(dto.profile);
    await this.jobRepository.queue({ name: JobName.SharedSpacePersonMetadataBackfill, data: {} });
  }

  async getFacesForPicker(auth: AuthDto, id: string, dto: PersonFacePageQueryDto): Promise<PersonFacePageResponseDto> {
    await this.requireAccess({ auth, permission: Permission.PersonRead, ids: [id] });
    const person = await findOrFail(() => this.personRepository.getByGroupIdOnly(id), 'Person');
    await this.personViewerReads.requireShown(auth, person);
    const take = dto.size;
    // Fork RBAC (Slice 2 / M1): PersonRead also admits non-owner space-granted callers. Scope those
    // callers to space-reachable, shareable-visibility faces only — never the owner's Hidden/
    // never-shared faces or faces pulled in via another user's identity. The owner keeps the full,
    // unscoped list.
    const isOwner = await this.accessRepository.galleryPerson.checkOwnerAccess(auth.user.id, new Set([id]));
    const scope = isOwner.has(id) ? undefined : { memberUserId: auth.user.id };
    const rows = await this.galleryPersonRepository.getRepresentativeFaces({
      personId: id,
      take,
      skip: (dto.page - 1) * dto.size,
      scope,
      hasElevatedPermission: auth.session?.hasElevatedPermission,
      viewerId: auth.user.id,
    });
    const faces = rows.slice(0, take);

    return {
      faces: faces.map((face) => ({
        id: face.id,
        assetId: face.assetId,
        imageHeight: face.imageHeight,
        imageWidth: face.imageWidth,
        boundingBoxX1: face.boundingBoxX1,
        boundingBoxX2: face.boundingBoxX2,
        boundingBoxY1: face.boundingBoxY1,
        boundingBoxY2: face.boundingBoxY2,
        sourceType: face.sourceType,
        fileCreatedAt: asDateTimeString(face.fileCreatedAt) ?? undefined,
        isRepresentative: face.id === person.faceAssetId,
      })),
      hasNextPage: rows.length > take,
    };
  }

  async getFaceThumbnail(auth: AuthDto, personId: string, faceId: string): Promise<ImmichMediaResponse> {
    await this.requireAccess({ auth, permission: Permission.PersonRead, ids: [personId] });
    const person = await findOrFail(() => this.personRepository.getByGroupIdOnly(personId), 'Person');
    await this.personViewerReads.requireShown(auth, person);
    const face = await this.galleryPersonRepository.getRepresentativeFaceForUpdate({
      personId,
      assetFaceId: faceId,
      viewerId: auth.user.id,
    });
    if (!face) {
      throw new NotFoundException();
    }

    await this.requireAccess({ auth, permission: Permission.AssetRead, ids: [face.assetId] });
    const sourcePath = await this.backendMedia.getFaceThumbnailSource(face);
    if (!sourcePath) {
      throw new NotFoundException();
    }

    return this.backendMedia.generateFaceThumbnailResponse(face, sourcePath);
  }

  async updateRepresentativeFace(
    auth: AuthDto,
    id: string,
    dto: RepresentativeFaceUpdateDto,
  ): Promise<PersonResponseDto> {
    // Setting the representative face manages the person's thumbnail, which shared-space Editors
    // can also do — so gate on person.read (owner | shared space) rather than owner-only
    // person.update. The chosen face is still gated on asset.read below.
    await this.requireAccess({ auth, permission: Permission.PersonRead, ids: [id] });
    const current = await findOrFail(() => this.personRepository.getByGroupIdOnly(id), 'Person');

    // Fork RBAC (Slice 3 / M2): PersonRead only proves reachability (viewers included). Mutating the
    // owner's GLOBAL representative face must be limited to the owner or an Editor/Owner of a space
    // the person is shared through — mirror album writes. A viewer is denied.
    const ids = new Set([id]);
    const isOwner = await this.accessRepository.galleryPerson.checkOwnerAccess(auth.user.id, ids);
    if (!isOwner.has(id)) {
      const canEdit = await this.accessRepository.galleryPerson.checkSharedSpaceEditAccess(auth.user.id, ids);
      if (!canEdit.has(id)) {
        throw new ForbiddenException('Not authorized to change this person');
      }
    }
    // #1317: a space editor changes the cover only of a person their space shows, and before writing anything.
    await this.personViewerReads.requireShown(auth, current);

    const face = await this.galleryPersonRepository.getRepresentativeFaceForUpdate({
      personId: id,
      assetFaceId: dto.assetFaceId,
      viewerId: auth.user.id,
    });
    if (!face) {
      throw new BadRequestException('Representative face must belong to the person');
    }

    await this.requireAccess({ auth, permission: Permission.AssetRead, ids: [face.assetId] });
    const person = await this.personRepository.update({
      ownerId: current.ownerId,
      personGroupId: id,
      faceAssetId: face.id,
    });
    await this.personCoverRepository.recordHandPick(id, face.id);
    if (current.identityId) {
      await this.faceIdentityRepository.updateRepresentativeFace({
        identityId: current.identityId,
        assetFaceId: face.id,
      });
    }

    await this.jobRepository.queue({
      name: JobName.PersonGenerateThumbnail,
      data: { ownerId: current.ownerId, personGroupId: id },
    });
    // Another member gets back what their space shows, never the owner's private row.
    return this.personViewerReads.person(auth, person, mapPerson(person));
  }

  /** Any member may favorite: the favorite is theirs alone. A person with no identity has nowhere to be stored. */
  async setSpacePersonFavorite(auth: AuthDto, spaceId: string, personId: string, isFavorite: boolean): Promise<void> {
    const member = await this.sharedSpaceRepository.getMember(spaceId, auth.user.id);
    if (!member) {
      throw new ForbiddenException('Not a member of this space');
    }

    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId || !person.identityId) {
      throw new BadRequestException('Person not found');
    }

    await this.galleryPersonRepository.setIdentityFavorite(auth.user.id, person.identityId, isFavorite);
  }
}
