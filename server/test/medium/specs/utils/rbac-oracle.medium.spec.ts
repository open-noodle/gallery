/**
RBAC oracle for the viewer-scoped read surfaces: runs every surface that applies resolveViewerScope or the
space visibility rules, for a fixed cast of actors over one seeded world, and snapshots what each actor gets back
by label. An asset label ends in `*` when that surface reports it as a favourite for that actor, and a call refused
with an HTTP exception is recorded as `error:<class>`; any other error fails the test. A refactor of the scope, favourite or album-membership code must leave the
snapshot untouched; a deliberate behaviour change updates it with `-u` and says so in its commit.
*/
import { HttpException } from '@nestjs/common';
import { Reflector } from '@nestjs/core';
import { Kysely, sql } from 'kysely';
import { UserController } from 'src/controllers/user.controller.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { DownloadInfoDto } from 'src/dtos/download.dto.js';
import { FilteredMapMarkerDto } from 'src/dtos/gallery-map.dto.js';
import { MapMarkerDto } from 'src/dtos/map.dto.js';
import { PersonSearchDto } from 'src/dtos/person.dto.js';
import { MetadataSearchDto, SearchSuggestionType, SmartSearchDto, SmartSearchFacetsDto } from 'src/dtos/search.dto.js';
import { TimeBucketDto } from 'src/dtos/time-bucket.dto.js';
import {
  AlbumUserRole,
  AssetStatus,
  AssetVisibility,
  CalendarHeatmapType,
  MemoryType,
  SharedLinkType,
  TimeBucketSize,
} from 'src/enum.js';
import {
  SearchOptionsRequestDto,
  SearchOptionsResponseDto,
  searchOptionsDimensions,
} from 'src/gallery/dtos/search.dto.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { GalleryAlbumService } from 'src/gallery/services/gallery-album.service.js';
import { GalleryAssetService } from 'src/gallery/services/gallery-asset.service.js';
import { GalleryPeopleService } from 'src/gallery/services/gallery-people.service.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { getAuthenticatedOptions } from 'src/middleware/auth.guard.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ActivityRepository } from 'src/repositories/activity.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { DownloadRepository } from 'src/repositories/download.repository.js';
import { DuplicateRepository } from 'src/repositories/duplicate.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import { MapRepository } from 'src/repositories/map.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedLinkAssetRepository } from 'src/repositories/shared-link-asset.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { ViewRepository } from 'src/repositories/view-repository.js';
import { DB } from 'src/schema/index.js';
import { ActivityService } from 'src/services/activity.service.js';
import { AlbumService } from 'src/services/album.service.js';
import { AssetService } from 'src/services/asset.service.js';
import { BaseService } from 'src/services/base.service.js';
import { DownloadService } from 'src/services/download.service.js';
import { DuplicateService } from 'src/services/duplicate.service.js';
import { MapService } from 'src/services/map.service.js';
import { MemoryService } from 'src/services/memory.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SearchService } from 'src/services/search.service.js';
import { SharedLinkService } from 'src/services/shared-link.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { StackService } from 'src/services/stack.service.js';
import { TagService } from 'src/services/tag.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { UserService } from 'src/services/user.service.js';
import { ViewService } from 'src/services/view.service.js';
import { upsertTags } from 'src/utils/tag.js';
import { unlockSessions } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const TAKEN = new Date('2024-03-15T12:00:00.000Z');
// Private mode: the private photos are taken a month later, one day apart, so a cover or bucket that picks the newest
// photo would pick one of them, and the April bucket exists only for the owner on an unlocked session.
const PRIVATE_TAKEN = (day: number) => new Date(`2024-04-${String(day).padStart(2, '0')}T12:00:00.000Z`);
// One CLIP embedding for every photo, and the one the mocked encoder returns, so a smart search matches them all.
const EMBEDDING = `[${Array.from({ length: 512 }, () => '0.01').join(',')}]`;
/** Where a photo was taken and with what: strings that carry its label. */
const placeAndCamera = (name: string) => ({
  city: `city-${name}`,
  state: `state-${name}`,
  country: `country-${name}`,
  make: `make-${name}`,
  model: `model-${name}`,
});

const seed = async () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      ActivityRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetEditRepository,
      AssetFavoriteRepository,
      AssetRepository,
      GalleryAssetRepository,
      GalleryPersonRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      DownloadRepository,
      DuplicateRepository,
      FaceIdentityRepository,
      FilterSuggestionRepository,
      MapRepository,
      MemoryRepository,
      PartnerRepository,
      PersonRepository,
      PrivateModeRepository,
      SearchRepository,
      SharedLinkAssetRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
      SpaceAlbumRepository,
      StackRepository,
      SystemMetadataRepository,
      TagRepository,
      UserRepository,
      ViewRepository,
    ],
    mock: [
      EventRepository,
      JobRepository,
      LoggingRepository,
      MachineLearningRepository,
      ResourceRepository,
      StorageRepository,
    ],
  });

  const labels = new Map<string, string>();
  const label = <T extends string>(name: string, id: T) => {
    labels.set(id, name);
    return id;
  };

  const newUser = async (name: string) => {
    const { user } = await ctx.newUser();
    label(name, user.id);
    return user;
  };
  const owner = await newUser('owner');
  const partner = await newUser('partner');
  const spaceEditor = await newUser('spaceEditor');
  const spaceViewer = await newUser('spaceViewer');
  const spaceViewerOff = await newUser('spaceViewerOff');
  const albumEditor = await newUser('albumEditor');
  const albumViewer = await newUser('albumViewer');
  const stranger = await newUser('stranger');

  await ctx.newPartner({ sharedById: owner.id, sharedWithId: partner.id, inTimeline: true });
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  label('space', space.id);
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceEditor.id, role: 'editor' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceViewer.id, role: 'viewer' });
  await ctx.newSharedSpaceMember({
    spaceId: space.id,
    userId: spaceViewerOff.id,
    role: 'viewer',
    showInTimeline: false,
  });
  const { library } = await ctx.newLibrary({ ownerId: owner.id });
  await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });

  const assets: Record<string, string> = {};
  const newAsset = async (
    name: string,
    dto: { ownerId?: string; visibility?: AssetVisibility; trashed?: boolean; libraryId?: string; taken?: Date } = {},
  ) => {
    const { trashed, taken = TAKEN, ...rest } = dto;
    const id = label(name, newUuid());
    await ctx.newAsset({
      id,
      ownerId: owner.id,
      originalPath: `/oracle/${name}/${name}.jpg`,
      fileCreatedAt: taken,
      fileModifiedAt: taken,
      localDateTime: taken,
      // Only the Space cards read it: their mosaic lists photos with a thumbhash.
      thumbhash: Buffer.from(name),
      ...(trashed && { deletedAt: taken, status: AssetStatus.Trashed }),
      ...rest,
    });
    await ctx.newExif({
      assetId: id,
      ...placeAndCamera(name),
      latitude: 10,
      longitude: 10,
      fileSizeInByte: 1000,
    });
    assets[name] = id;
    return id;
  };

  const ownAsset = await newAsset('ownAsset');
  const ownArchived = await newAsset('ownArchived', { visibility: AssetVisibility.Archive });
  await newAsset('ownHidden', { visibility: AssetVisibility.Hidden });
  await newAsset('ownLocked', { visibility: AssetVisibility.Locked });
  await newAsset('ownTrashed', { trashed: true });
  const dupAsset = await newAsset('dupAsset');
  const dupAsset2 = await newAsset('dupAsset2');
  const stackAsset = await newAsset('stackAsset');
  const spaceAsset = await newAsset('spaceAsset');
  const spaceArchived = await newAsset('spaceArchived', { visibility: AssetVisibility.Archive });
  const spaceHidden = await newAsset('spaceHidden', { visibility: AssetVisibility.Hidden });
  const spaceLocked = await newAsset('spaceLocked', { visibility: AssetVisibility.Locked });
  const spaceTrashed = await newAsset('spaceTrashed', { trashed: true });
  const petAsset = await newAsset('petAsset');
  const libraryAsset = await newAsset('libraryAsset', { libraryId: library.id });
  const albumSpaceAsset = await newAsset('albumSpaceAsset');
  const editorAsset = await newAsset('editorAsset', { ownerId: spaceEditor.id });
  const contributedAsset = await newAsset('contributedAsset', { ownerId: spaceEditor.id });
  const strangerAsset = await newAsset('strangerAsset', { ownerId: stranger.id });

  for (const assetId of [spaceAsset, spaceArchived, spaceHidden, spaceLocked, spaceTrashed, petAsset, editorAsset]) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
  }

  const duplicateId = newUuid();
  await ctx.database.updateTable('asset').set({ duplicateId }).where('id', 'in', [dupAsset, dupAsset2]).execute();
  const { stack } = await ctx.newStack({ ownerId: owner.id }, [stackAsset, ownAsset]);
  label('stack', stack.id);

  const { album: ownAlbum } = await ctx.newAlbum({ ownerId: owner.id }, [ownAsset, ownArchived]);
  label('ownAlbum', ownAlbum.id);
  await ctx.newAlbumUser({ albumId: ownAlbum.id, userId: albumViewer.id, role: AlbumUserRole.Viewer });
  await ctx.newAlbumUser({ albumId: ownAlbum.id, userId: albumEditor.id, role: AlbumUserRole.Editor });
  const { album: spaceAlbum } = await ctx.newAlbum({ ownerId: owner.id }, [albumSpaceAsset]);
  label('spaceAlbum', spaceAlbum.id);
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: spaceAlbum.id });
  await ctx.newAlbumSpaceAsset({
    albumId: spaceAlbum.id,
    assetId: contributedAsset,
    spaceId: space.id,
    addedById: spaceEditor.id,
  });
  await ctx.newSharedSpaceAlbumHidden({ spaceId: space.id, albumId: spaceAlbum.id, userId: spaceEditor.id });

  const { person: pet } = await ctx.newPerson({ ownerId: owner.id, name: 'Rex', type: 'pet', species: 'dog' });
  label('pet', pet.personGroupId);
  await ctx.newAssetFace({ assetId: petAsset, personGroupId: pet.personGroupId });
  const { person: human } = await ctx.newPerson({ ownerId: owner.id, name: 'Ann' });
  label('human', human.personGroupId);
  const { assetFace: humanSpaceFace } = await ctx.newAssetFace({
    assetId: spaceAsset,
    personGroupId: human.personGroupId,
  });

  // #1317: people of two other accounts joined to `human`'s identity, as an automatic join leaves them. The owner's
  // person also has a face on the owner's private ownAsset; the editor's on editorAsset (in the space); the
  // stranger's on the stranger's private strangerAsset.
  const faceIdentity = ctx.get(FaceIdentityRepository);
  const humanIdentity = await faceIdentity.ensurePersonIdentity(human.personGroupId);
  // Surfaces return the joined identity either raw or as a `person:` filter token; label both so snapshots are stable.
  label('humanIdentity', humanIdentity.id);
  label('humanIdentity', `person:${humanIdentity.id}`);
  label('humanToken', `person:${human.personGroupId}`);
  const bindToHuman = (assetFaceId: string, source: 'owner-person' | 'shared-space-evidence') =>
    faceIdentity.linkFace({ assetFaceId, identityId: humanIdentity.id, source });
  await bindToHuman(humanSpaceFace.id, 'owner-person');
  const { assetFace: humanPrivateFace } = await ctx.newAssetFace({
    assetId: ownAsset,
    personGroupId: human.personGroupId,
  });
  await bindToHuman(humanPrivateFace.id, 'owner-person');
  const { person: editorHuman } = await ctx.newPerson({ ownerId: spaceEditor.id, name: 'Ann (editor)' });
  label('editorHuman', editorHuman.personGroupId);
  const { assetFace: editorFace } = await ctx.newAssetFace({
    assetId: editorAsset,
    personGroupId: editorHuman.personGroupId,
  });
  await bindToHuman(editorFace.id, 'shared-space-evidence');
  const { person: strangerHuman } = await ctx.newPerson({ ownerId: stranger.id, name: 'Ann (stranger)' });
  label('strangerHuman', strangerHuman.personGroupId);
  const { assetFace: strangerFace } = await ctx.newAssetFace({
    assetId: strangerAsset,
    personGroupId: strangerHuman.personGroupId,
  });
  await bindToHuman(strangerFace.id, 'shared-space-evidence');
  label('editorHumanToken', `person:${editorHuman.personGroupId}`);
  label('strangerHumanToken', `person:${strangerHuman.personGroupId}`);
  for (const joined of [editorHuman, strangerHuman]) {
    await faceIdentity.ensurePersonIdentity(joined.personGroupId);
  }
  await ctx.database
    .updateTable('person_identity')
    .set({ identityId: humanIdentity.id })
    .where('personGroupId', 'in', [editorHuman.personGroupId, strangerHuman.personGroupId])
    .execute();

  const newTag = async (name: string, userId: string, assetIds: string[]) => {
    const { tag } = await ctx.newTag({ userId, value: name });
    label(name, tag.id);
    await ctx.newTagAsset({ tagIds: [tag.id], assetIds });
    return tag.id;
  };
  const tagOwn = await newTag('tagOwn', owner.id, [ownAsset]);
  const tagSpace = await newTag('tagSpace', owner.id, [spaceAsset, spaceLocked, libraryAsset]);
  await newTag('tagEditor', spaceEditor.id, [editorAsset]);
  // A tag one level down on a space photo (#891): the filter lists name its parent to whoever sees the photo, and the
  // parent, which tags no photo itself, reaches no one else.
  const [tagNested] = await upsertTags(ctx.get(TagRepository), { userId: owner.id, tags: ['tagParent/tagNested'] });
  label('tagNested', tagNested.id);
  label('tagParent', (await ctx.get(TagRepository).getByValue(owner.id, 'tagParent'))!.id);
  await ctx.newTagAsset({ tagIds: [tagNested.id], assetIds: [spaceAsset] });

  const newMemory = async (name: string, ownerId: string, assetIds: string[], rule = false) => {
    const { memory } = await ctx.newMemory(
      rule ? { ownerId, type: MemoryType.Rule, data: { ruleId: 'season_recap', dedupeKey: name } } : { ownerId },
    );
    label(name, memory.id);
    for (const assetId of assetIds) {
      await ctx.newMemoryAsset({ memoryId: memory.id, assetId });
    }
    return memory.id;
  };
  const memOwner = await newMemory('memOwner', owner.id, [ownAsset, ownArchived, spaceAsset]);
  const memViewer = await newMemory('memViewer', spaceViewer.id, [spaceAsset, spaceArchived, libraryAsset, petAsset]);
  // A rule memory, which a stock client cannot decode (F5).
  await newMemory('memRule', owner.id, [ownAsset], true);
  // An Immich birthday memory, which every client here can decode (OD-3).
  const { memory: memBirthday } = await ctx.newMemory({
    ownerId: owner.id,
    type: MemoryType.Birthday,
    data: { personId: pet.personGroupId, personName: 'Rex', year: 2020 },
  });
  label('memBirthday', memBirthday.id);
  await ctx.newMemoryAsset({ memoryId: memBirthday.id, assetId: ownAsset });

  const newLink = async (name: string, dto: Parameters<typeof ctx.newSharedLink>[0]) => {
    const { sharedLink } = await ctx.newSharedLink(dto);
    label(name, sharedLink.id);
    return sharedLink.id;
  };
  const albumLink = await newLink('albumLink', { userId: owner.id, type: SharedLinkType.Album, albumId: ownAlbum.id });
  const individualLink = await newLink('individualLink', {
    userId: owner.id,
    type: SharedLinkType.Individual,
    assetIds: [ownAsset, ownArchived],
  });
  const spaceLink = await newLink('spaceLink', {
    userId: owner.id,
    type: SharedLinkType.Individual,
    spaceId: space.id,
    assetIds: [spaceAsset, editorAsset],
  });
  const spaceAlbumLink = await newLink('spaceAlbumLink', {
    userId: owner.id,
    type: SharedLinkType.Album,
    albumId: spaceAlbum.id,
    spaceId: space.id,
  });

  // Private mode (specs/2026-12-27-private-mode-design.md, Tests): photos marked private, one per way a photo
  // reaches someone. All are the owner's but `privateModeContribution`, the space editor's photo in the owner's
  // space album, which no actor here may see (the editor is not unlocked). `openStackMember` and `openStackPrimary`
  // are not private: they are the other photo of each stack. `privateModePerson` is seen only in a private photo,
  // and `privateModeMemory` holds only one. The Live Photo's video half is marked by the trigger
  // `asset_live_photo_private` when it is linked to its private still, as the metadata job links them.
  const privateModeAsset = await newAsset('privateModeAsset', { taken: PRIVATE_TAKEN(1) });
  const privateModeArchived = await newAsset('privateModeArchived', {
    visibility: AssetVisibility.Archive,
    taken: PRIVATE_TAKEN(2),
  });
  const privateModeSpaceAsset = await newAsset('privateModeSpaceAsset', { taken: PRIVATE_TAKEN(3) });
  const privateModeAlbumAsset = await newAsset('privateModeAlbumAsset', { taken: PRIVATE_TAKEN(4) });
  const privateModeLinkAsset = await newAsset('privateModeLinkAsset', { taken: PRIVATE_TAKEN(5) });
  const privateModeContribution = await newAsset('privateModeContribution', {
    ownerId: spaceEditor.id,
    taken: PRIVATE_TAKEN(6),
  });
  const privateModeStackPrimary = await newAsset('privateModeStackPrimary', { taken: PRIVATE_TAKEN(7) });
  const openStackMember = await newAsset('openStackMember');
  const openStackPrimary = await newAsset('openStackPrimary');
  const privateModeStackMember = await newAsset('privateModeStackMember', { taken: PRIVATE_TAKEN(8) });
  const privateModeLiveVideo = await newAsset('privateModeLiveVideo', {
    visibility: AssetVisibility.Hidden,
    taken: PRIVATE_TAKEN(9),
  });
  const privateModeLiveStill = await newAsset('privateModeLiveStill', { taken: PRIVATE_TAKEN(9) });

  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: privateModeSpaceAsset });
  await ctx.newAssetFace({ assetId: privateModeSpaceAsset, personGroupId: pet.personGroupId });
  await ctx.newTagAsset({ tagIds: [tagSpace], assetIds: [privateModeSpaceAsset] });
  await ctx.newAlbumAsset({ albumId: ownAlbum.id, assetId: privateModeAlbumAsset });
  await ctx.database
    .insertInto('shared_link_asset')
    .values({ sharedLinkId: individualLink, assetId: privateModeLinkAsset })
    .execute();
  await ctx.newAlbumSpaceAsset({
    albumId: spaceAlbum.id,
    assetId: privateModeContribution,
    spaceId: space.id,
    addedById: spaceEditor.id,
  });
  const { stack: privatePrimaryStack } = await ctx.newStack({ ownerId: owner.id }, [
    privateModeStackPrimary,
    openStackMember,
  ]);
  label('privatePrimaryStack', privatePrimaryStack.id);
  const { stack: privateMemberStack } = await ctx.newStack({ ownerId: owner.id }, [
    openStackPrimary,
    privateModeStackMember,
  ]);
  label('privateMemberStack', privateMemberStack.id);
  await ctx.database.updateTable('asset').set({ duplicateId }).where('id', '=', privateModeAsset).execute();
  const { person: privateModePerson } = await ctx.newPerson({ ownerId: owner.id, name: 'Private' });
  label('privateModePerson', privateModePerson.personGroupId);
  await ctx.newAssetFace({ assetId: privateModeAsset, personGroupId: privateModePerson.personGroupId });
  await ctx.newMemoryAsset({ memoryId: memOwner, assetId: privateModeAsset });
  await newMemory('privateModeMemory', owner.id, [privateModeAsset]);

  await ctx.database
    .insertInto('asset_private')
    .values(
      [
        privateModeAsset,
        privateModeArchived,
        privateModeSpaceAsset,
        privateModeAlbumAsset,
        privateModeLinkAsset,
        privateModeContribution,
        privateModeStackPrimary,
        privateModeStackMember,
        privateModeLiveStill,
      ].map((assetId) => ({ assetId })),
    )
    .execute();
  await ctx.database
    .updateTable('asset')
    .set({ livePhotoVideoId: privateModeLiveVideo })
    .where('id', '=', privateModeLiveStill)
    .execute();
  const videoMarked = await ctx.database
    .selectFrom('asset_private')
    .select('assetId')
    .where('assetId', '=', privateModeLiveVideo)
    .executeTakeFirst();
  if (!videoMarked) {
    throw new Error('asset_live_photo_private did not mark the video half');
  }

  const { session: unlockedSession } = await ctx.newSession({ userId: owner.id });
  await unlockSessions(ctx.database, unlockedSession.id);

  // Album activity: the album viewer's comments on a photo and on the private photo, the owner's like on it.
  const activity = (userId: string, assetId: string, comment: string | null) =>
    ctx.database
      .insertInto('activity')
      .values({ albumId: ownAlbum.id, userId, assetId, comment, isLiked: comment === null })
      .execute();
  await activity(albumViewer.id, ownAsset, 'on ownAsset');
  await activity(albumViewer.id, privateModeAlbumAsset, 'on privateModeAlbumAsset');
  await activity(owner.id, privateModeAlbumAsset, null);

  await ctx.database
    .insertInto('smart_search')
    .values(Object.values(assets).map((assetId) => ({ assetId, embedding: EMBEDDING })))
    .execute();
  ctx.getMock(MachineLearningRepository).encodeText.mockResolvedValue(EMBEDDING);

  const favorites: Array<[string, string[]]> = [
    [owner.id, [ownAsset, spaceAsset, editorAsset, contributedAsset, ownArchived, dupAsset, privateModeAsset]],
    [partner.id, [ownAsset, dupAsset2, privateModeAsset]],
    [spaceEditor.id, [editorAsset, spaceAsset]],
    [spaceViewer.id, [spaceAsset, spaceArchived, albumSpaceAsset, libraryAsset]],
    [spaceViewerOff.id, [spaceAsset]],
    [albumViewer.id, [ownAsset]],
    [stranger.id, [strangerAsset]],
  ];
  await ctx.database
    .insertInto('asset_favorite')
    .values(favorites.flatMap(([userId, assetIds]) => assetIds.map((assetId) => ({ userId, assetId }))))
    .execute();

  // The album covers, picked as the thumbnail job picks them.
  await ctx.get(AlbumRepository).updateThumbnails();

  const link = (id: string, dto: { albumId?: string; spaceId?: string }) =>
    factory.auth({ user: { id: owner.id }, sharedLink: { id, showExif: true, ...dto } });
  const actors = {
    // Every actor but this one is locked: `user()` gives a session with no unlock row, a link or a key none.
    owner: user(owner.id),
    ownerPrivateUnlocked: factory.auth({ user: { id: owner.id }, session: { id: unlockedSession.id } }),
    ownerElevated: user(owner.id, true),
    partner: user(partner.id),
    spaceEditor: user(spaceEditor.id),
    spaceViewer: user(spaceViewer.id),
    spaceViewerOff: user(spaceViewerOff.id),
    albumEditor: user(albumEditor.id),
    albumViewer: user(albumViewer.id),
    stranger: user(stranger.id),
    // The owner through a stock Immich or third-party client (AuthService.authenticate marks it).
    stockOwner: { ...user(owner.id), stockClient: true as const },
    albumLink: link(albumLink, { albumId: ownAlbum.id }),
    individualLink: link(individualLink, {}),
    spaceLink: link(spaceLink, { spaceId: space.id }),
    spaceAlbumLink: link(spaceAlbumLink, { albumId: spaceAlbum.id, spaceId: space.id }),
  };

  return {
    ctx,
    labels,
    actors,
    assets,
    ids: {
      owner: owner.id,
      space: space.id,
      ownAlbum: ownAlbum.id,
      spaceAlbum: spaceAlbum.id,
      tagOwn,
      stack: stack.id,
      tagSpace,
      pet: pet.personGroupId,
      people: {
        human: human.personGroupId,
        editorHuman: editorHuman.personGroupId,
        strangerHuman: strangerHuman.personGroupId,
      },
      memories: { memOwner, memViewer },
      // Keyed by what holds the private photo, not by label: the leak check reads every string in a result.
      stacks: { stack: stack.id, withPrivatePrimary: privatePrimaryStack.id, withPrivateMember: privateMemberStack.id },
      privateModeAsset,
      privateModePerson: privateModePerson.personGroupId,
      links: { albumLink, individualLink, spaceLink, spaceAlbumLink },
    },
  };
};

let world: Awaited<ReturnType<typeof seed>>;

type Auth = ReturnType<typeof factory.auth>;

const me = (auth: Auth) => auth.user.id;
const user = (id: string, hasElevatedPermission = false) =>
  factory.auth({ user: { id }, session: { hasElevatedPermission } });

const name = (id: string) => world.labels.get(id) ?? 'unknown';
const sorted = (values: Iterable<string>) => [...values].toSorted();
const labelsOf = (items: Array<{ id: string }>) => sorted(items.map(({ id }) => name(id)));
const assetList = (items: Array<{ id: string; isFavorite?: boolean }>) =>
  sorted(items.map(({ id, isFavorite }) => `${name(id)}${isFavorite ? '*' : ''}`));
// A timeline cell's asset list, or its refusal.
const assetsOf = (cell: unknown) => (typeof cell === 'string' ? cell : (cell as { assets: string[] }).assets);
// Fixture strings carry the asset label (`city-<label>`, `/oracle/<label>/...`), so they map back to labels.
const fromFixture = (value: string | null) =>
  value?.replaceAll(/^(city|state|country|make|model)-|^\/oracle\/|\/$/g, '');
const relabel = (value: unknown): unknown => {
  if (typeof value === 'string') {
    return world.labels.get(value) ?? value;
  }
  if (Array.isArray(value)) {
    return value.map((item) => relabel(item));
  }
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, relabel(item)]));
  }
  return value;
};

const attempt = async <T>(fn: () => Promise<T>, map: (value: T) => unknown) => {
  try {
    return map(await fn());
  } catch (error) {
    if (!(error instanceof HttpException)) {
      throw error;
    }
    return `error:${error.constructor.name}`;
  }
};

/** `attempt` keeping the value's type: the value, or `error:<class>`. */
const settle = <T>(fn: () => Promise<T>) => attempt(fn, (value) => value) as Promise<T | string>;

/** Labels of the private photos, and of a stack, person or memory a locked viewer must not learn of. */
const PRIVATE_LABEL = /privateMode\w*|privatePrimaryStack/g;
const privateLabelsIn = (value: unknown) => [...new Set(JSON.stringify(value ?? null).match(PRIVATE_LABEL))].toSorted();

/** The actors who are the owner, logged in some way: their own heatmap counts their private photos. */
const HEATMAP_OWNERS = new Set(['owner', 'ownerPrivateUnlocked', 'ownerElevated', 'stockOwner']);

/**
The private-mode truth table (specs/2026-12-27-private-mode-design.md, Tests), checked before each snapshot: no actor
but the owner on an unlocked session gets a private label (fixture strings carry the label, so a city, a make or a
folder path counts), and that actor never gets the space editor's private contribution.
*/
const expectNoPrivateLeak = (result: Record<string, unknown>) => {
  const leaks = Object.entries(result)
    .map(([actor, value]) => [
      actor,
      privateLabelsIn(value).filter((found) => actor !== 'ownerPrivateUnlocked' || found === 'privateModeContribution'),
    ])
    .filter(([, leaked]) => leaked.length > 0);
  expect(Object.fromEntries(leaks)).toEqual({});
};

/**
A stored or picked cover: the label of a private photo, or `notPrivate`. Several photos share a date, so which of them
is picked is not stable.
*/
const coverOf = (id: string | null | undefined) => {
  if (!id) {
    return 'none';
  }
  return privateLabelsIn(name(id)).length > 0 ? name(id) : 'notPrivate';
};
/** Every private photo but none other is taken in April, so a date in April counts a private photo. */
const privateDays = (days: Record<string, unknown>) => Object.keys(days).filter((day) => day.startsWith('2024-04'));

/**
Where a count and a list answer the same request, the count is the list's length, so a count cannot hold a photo the
list hides (the leak check sees labels, not numbers). `count(cell)` and `list(cell)` read them from a result cell.
*/
const expectCountsMatchLists = (
  result: Record<string, Record<string, unknown>>,
  actors: Iterable<string>,
  count: (cell: Record<string, unknown>) => unknown,
  list: (cell: Record<string, unknown>) => unknown,
) => {
  for (const actor of actors) {
    for (const [variant, cell] of Object.entries(result[actor])) {
      const [counted, listed] = [count(cell as Record<string, unknown>), list(cell as Record<string, unknown>)];
      if (typeof counted === 'number' && Array.isArray(listed)) {
        expect({ actor, variant, counted }).toEqual({ actor, variant, counted: listed.length });
      }
    }
  }
};

/** A person in a search answer, with the profile it is shown as when that is another (#1317). */
const personLabel = ({ id, primaryProfile }: { id: string; primaryProfile?: { id: string } | null }) =>
  primaryProfile && primaryProfile.id !== id ? `${name(id)} as ${name(primaryProfile.id)}` : name(id);

/** A /search/options answer as `label:count` strings. */
const optionCounts = (
  options: SearchOptionsResponseDto,
  person: (person: { id: string }) => string = ({ id }) => name(id),
) =>
  relabel({
    total: options.total,
    people: options.people!.map((each) => `${person(each)}:${each.count}`),
    tags: options.tags!.map(({ id, count }) => `${name(id)}:${count}`),
    countries: sorted(options.countries!.map(({ country, count }) => `${fromFixture(country)}:${count}`)),
    cameraMakes: sorted(options.cameraMakes!.map(({ make, count }) => `${fromFixture(make)}:${count}`)),
    availability: options.availability,
  });

/** Runs `run(auth, variant)` for every actor and variant and returns `{ actor: { variant: result } }`. */
const matrix = async <V>(
  variants: Record<string, (auth: Auth) => V>,
  run: (auth: Auth, variant: V) => Promise<unknown>,
) => {
  const result: Record<string, Record<string, unknown>> = {};
  for (const [actor, auth] of Object.entries(world.actors)) {
    result[actor] = {};
    for (const [variant, build] of Object.entries(variants)) {
      result[actor][variant] = await run(auth, build(auth));
    }
  }
  return result;
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
  StorageCore.setMediaLocation('/data');
  world = await seed();
  // Indexes created on the template's empty tables record them as known-empty (reltuples = 0), so plans cached
  // while seeding can keep treating them as empty; on CI the slowest case went past 5 s. ANALYZE refreshes the
  // statistics and invalidates those plans (same fix as face-repair.resolve.spec.ts).
  await sql`analyze`.execute(defaultDatabase);
});

describe('viewer-scope RBAC oracle', { timeout: 30_000 }, () => {
  it('timeline buckets and bucket contents', async () => {
    const sut = world.ctx.getService(TimelineService);
    const { owner, space, ownAlbum, spaceAlbum, tagOwn, tagSpace } = world.ids;
    const variants = {
      personal: (auth: Auth) => ({
        userId: me(auth),
        withSharedSpaces: true,
        withPartners: true,
        visibility: AssetVisibility.Timeline,
      }),
      personalPlain: (auth: Auth) => ({ userId: me(auth), visibility: AssetVisibility.Timeline }),
      personalAnyVisibility: (auth: Auth) => ({ userId: me(auth) }),
      favorites: (auth: Auth) => ({
        userId: me(auth),
        withSharedSpaces: true,
        isFavorite: true,
        visibility: AssetVisibility.Timeline,
      }),
      notFavorites: (auth: Auth) => ({
        userId: me(auth),
        withSharedSpaces: true,
        isFavorite: false,
        visibility: AssetVisibility.Timeline,
      }),
      archive: (auth: Auth) => ({ userId: me(auth), visibility: AssetVisibility.Archive }),
      hidden: (auth: Auth) => ({ userId: me(auth), visibility: AssetVisibility.Hidden }),
      locked: (auth: Auth) => ({ userId: me(auth), visibility: AssetVisibility.Locked }),
      trash: (auth: Auth) => ({ userId: me(auth), isTrashed: true }),
      // Rejected by the service; the repository cell below pins what the query itself returns.
      trashShared: (auth: Auth) => ({ userId: me(auth), isTrashed: true, withSharedSpaces: true }),
      stacked: (auth: Auth) => ({
        userId: me(auth),
        withSharedSpaces: true,
        withStacked: true,
        visibility: AssetVisibility.Timeline,
      }),
      tag: (auth: Auth) => ({
        userId: me(auth),
        withSharedSpaces: true,
        tagIds: [tagSpace],
        visibility: AssetVisibility.Timeline,
      }),
      // The tag page's single tagId is access-checked (owned or reached through a space); tagIds above are not.
      tagPageOwn: (auth: Auth) => ({ userId: me(auth), tagId: tagOwn, visibility: AssetVisibility.Timeline }),
      tagPageSpace: (auth: Auth) => ({
        userId: me(auth),
        withSharedSpaces: true,
        tagId: tagSpace,
        visibility: AssetVisibility.Timeline,
      }),
      // What the Tags page sends since #1530: visibility unset, so the caller's own archived photos stay under a tag.
      tagPageSpaceAnyVisibility: (auth: Auth) => ({ userId: me(auth), withSharedSpaces: true, tagId: tagSpace }),
      shared: (auth: Auth) => ({ userId: me(auth), withSharedSpaces: true, visibility: AssetVisibility.Timeline }),
      sharedAnyVisibility: (auth: Auth) => ({ userId: me(auth), withSharedSpaces: true }),
      partnerTimeline: () => ({ userId: owner, visibility: AssetVisibility.Timeline }),
      space: () => ({ spaceId: space }),
      spaceFavorites: () => ({ spaceId: space, isFavorite: true }),
      ownAlbum: () => ({ albumId: ownAlbum }),
      ownAlbumFavorites: () => ({ albumId: ownAlbum, isFavorite: true }),
      spaceAlbum: () => ({ albumId: spaceAlbum }),
    };

    const result = await matrix<Partial<TimeBucketDto>>(variants, (auth, dto) =>
      attempt(
        async () => {
          const buckets = await sut.getTimeBuckets(auth, { ...dto, bucketSize: TimeBucketSize.Month });
          const items: Array<{ id: string; isFavorite: boolean }> = [];
          for (const { timeBucket } of buckets) {
            const bucket = JSON.parse(
              await sut.getTimeBucket(auth, { ...dto, bucketSize: TimeBucketSize.Month, timeBucket }),
            ) as { id: string[]; isFavorite: boolean[] };
            items.push(...bucket.id.map((id, index) => ({ id, isFavorite: bucket.isFavorite[index] })));
          }
          // The Years and Months cards show photos of the same timeline, never another one's.
          const highlights = await sut.getTimeBucketHighlights(auth, {
            ...dto,
            bucketSize: TimeBucketSize.Month,
            timeBuckets: buckets.map(({ timeBucket }) => timeBucket),
            limit: 100,
          });
          expect(highlights.flatMap(({ assets }) => assets.map(({ id }) => id)).toSorted()).toEqual(
            items.map(({ id }) => id).toSorted(),
          );
          return { count: buckets.reduce((sum, { count }) => sum + count, 0), items };
        },
        ({ count, items }) => ({ count, assets: assetList(items) }),
      ),
    );

    // #1530: with shared spaces and visibility unset, what the timeline-visibility request shows plus exactly the
    // caller's own archived photos (the world's archived photos are the owner's, one of them private), never another
    // owner's.
    // #647: the Tags page still shows a member the space's photos under the owner's tag.
    for (const [actor, cells] of Object.entries(result)) {
      const auth = world.actors[actor as keyof typeof world.actors];
      const ownsArchive = auth.user.id === owner && !auth.sharedLink;
      const timeline = assetsOf(cells.shared);
      const unset = assetsOf(cells.sharedAnyVisibility);
      if (typeof timeline === 'string' || typeof unset === 'string') {
        expect({ actor, unset }).toEqual({ actor, unset: timeline });
      } else {
        // `*` marks the caller's favourite; ownArchived is the owner's.
        const added = unset.filter((asset) => !timeline.includes(asset)).map((asset) => asset.replace(/\*$/, ''));
        expect({ actor, added }).toEqual({
          actor,
          added: ownsArchive
            ? ['ownArchived', ...(actor === 'ownerPrivateUnlocked' ? ['privateModeArchived'] : []), 'spaceArchived']
            : [],
        });
        expect({ actor, dropped: timeline.filter((asset) => !unset.includes(asset)) }).toEqual({ actor, dropped: [] });
      }
      expect({ actor, tagPage: assetsOf(cells.tagPageSpaceAnyVisibility) }).toEqual({
        actor,
        tagPage: assetsOf(cells.tagPageSpace),
      });
    }
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('time buckets for trash with shared spaces, below the service check', async () => {
    const sut = world.ctx.getService(TimelineService);
    const assetRepository = world.ctx.get(AssetRepository);
    const variants = {
      trashShared: (auth: Auth) => ({ userId: me(auth), isTrashed: true, withSharedSpaces: true }),
    };
    const result = await matrix<Partial<TimeBucketDto>>(variants, (auth, dto) =>
      attempt(async () => {
        const options = await sut['buildTimeBucketOptions'](auth, { ...dto, bucketSize: TimeBucketSize.Month });
        const items: Array<{ id: string }> = [];
        for (const { timeBucket } of await assetRepository.getTimeBuckets(options, auth)) {
          const { assets } = await assetRepository.getTimeBucket(timeBucket, options, auth);
          items.push(...(JSON.parse(assets) as { id: string[] }).id.map((id) => ({ id })));
        }
        return items;
      }, assetList),
    );
    // Link actors carry the link owner's user id here; the service rejects them before this point.
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
    // Another member's trashed space asset never comes through the shared arm.
    for (const member of ['spaceEditor', 'spaceViewer', 'spaceViewerOff'] as const) {
      expect(result[member].trashShared).toEqual([]);
    }
  });

  it('legacy search: metadata, statistics, random and large assets', async () => {
    const sut = world.ctx.getService(SearchService);
    const { space, ownAlbum, spaceAlbum, tagSpace, pet } = world.ids;
    const variants = {
      default: () => ({}),
      shared: () => ({ withSharedSpaces: true }),
      favorites: () => ({ isFavorite: true }),
      sharedFavorites: () => ({ withSharedSpaces: true, isFavorite: true }),
      sharedNotFavorites: () => ({ withSharedSpaces: true, isFavorite: false }),
      archive: () => ({ withSharedSpaces: true, visibility: AssetVisibility.Archive }),
      hidden: () => ({ visibility: AssetVisibility.Hidden }),
      locked: () => ({ visibility: AssetVisibility.Locked }),
      deleted: () => ({ withDeleted: true }),
      space: () => ({ spaceId: space }),
      spaceFavorites: () => ({ spaceId: space, isFavorite: true }),
      ownAlbum: () => ({ albumIds: [ownAlbum] }),
      spaceAlbum: () => ({ albumIds: [spaceAlbum] }),
      tag: () => ({ withSharedSpaces: true, tagIds: [tagSpace] }),
      pet: () => ({ withSharedSpaces: true, personIds: [pet] }),
    };

    const result = await matrix<Partial<MetadataSearchDto>>(variants, async (auth, dto) => ({
      metadata: await attempt(
        () => sut.searchMetadata(auth, { ...dto, size: 1000 }),
        ({ assets }) => assetList(assets.items),
      ),
      statistics: await attempt(
        () => sut.searchStatistics(auth, dto),
        ({ total }) => total,
      ),
      random: await attempt(() => sut.searchRandom(auth, { ...dto, size: 1000 }), assetList),
      large: await attempt(() => sut.searchLargeAssets(auth, { ...dto, size: 1000, minFileSize: 0 }), assetList),
    }));
    expectNoPrivateLeak(result);
    // The owner's counts are where a private photo could hide; album members' legacy statistics count 0 (upstream's).
    expectCountsMatchLists(
      result,
      HEATMAP_OWNERS,
      ({ statistics }) => statistics,
      ({ metadata }) => metadata,
    );
    expect(result).toMatchSnapshot();
  });

  // Upstream's structured search (V3): the variants mirror the legacy ones above by name, so adopting V3
  // can be checked against the legacy id sets for the same actor and variant. V3 includes trash by default,
  // so `deleted` asks for the trashed rows only; `space*` record that V3 does not take a space id.
  it('search V3: metadata, statistics and random', async () => {
    const sut = world.ctx.getService(SearchService);
    const { space, ownAlbum, spaceAlbum, tagSpace, pet } = world.ids;
    const variants = {
      default: () => ({ filter: {} }),
      shared: () => ({ withSharedSpaces: true, filter: {} }),
      favorites: () => ({ filter: { isFavorite: { eq: true } } }),
      sharedFavorites: () => ({ withSharedSpaces: true, filter: { isFavorite: { eq: true } } }),
      sharedNotFavorites: () => ({ withSharedSpaces: true, filter: { isFavorite: { eq: false } } }),
      archive: () => ({ withSharedSpaces: true, filter: { visibility: { eq: AssetVisibility.Archive } } }),
      hidden: () => ({ filter: { visibility: { eq: AssetVisibility.Hidden } } }),
      locked: () => ({ filter: { visibility: { eq: AssetVisibility.Locked } } }),
      deleted: () => ({ filter: { trashedAt: { ne: null } } }),
      space: () => ({ spaceId: space, filter: {} }),
      spaceFavorites: () => ({ spaceId: space, filter: { isFavorite: { eq: true } } }),
      ownAlbum: () => ({ filter: { albumIds: { any: [ownAlbum] } } }),
      spaceAlbum: () => ({ filter: { albumIds: { any: [spaceAlbum] } } }),
      tag: () => ({ withSharedSpaces: true, filter: { tagIds: { any: [tagSpace] } } }),
      pet: () => ({ withSharedSpaces: true, filter: { personIds: { any: [pet] } } }),
    };

    const result = await matrix<Partial<MetadataSearchDto>>(variants, async (auth, dto) => ({
      metadata: await attempt(
        () => sut.searchMetadata(auth, { ...dto, size: 1000 }),
        ({ assets }) => assetList(assets.items),
      ),
      statistics: await attempt(
        () => sut.searchStatistics(auth, dto),
        ({ total }) => total,
      ),
      random: await attempt(() => sut.searchRandom(auth, { ...dto, size: 1000 }), assetList),
    }));
    expectNoPrivateLeak(result);
    expectCountsMatchLists(
      result,
      Object.keys(result),
      ({ statistics }) => statistics,
      ({ metadata }) => metadata,
    );
    expect(result).toMatchSnapshot();
  });

  it('search suggestions and filter facets', async () => {
    const sut = world.ctx.getService(SearchService);
    const { space, ownAlbum, spaceAlbum } = world.ids;
    const variants = {
      default: () => ({}),
      shared: () => ({ withSharedSpaces: true }),
      sharedFavorites: () => ({ withSharedSpaces: true, isFavorite: true }),
      space: () => ({ spaceId: space }),
      ownAlbum: () => ({ albumId: ownAlbum }),
      spaceAlbum: () => ({ albumId: spaceAlbum }),
    };

    const result = await matrix(variants, async (auth, dto) => ({
      makes: await attempt(
        () => sut.getSearchSuggestions(auth, { ...dto, type: SearchSuggestionType.CAMERA_MAKE }),
        (values) => sorted(values.map((value) => fromFixture(value) ?? 'null')),
      ),
      tags: await attempt(() => sut.getTagSuggestions(auth, dto), labelsOf),
      facets: await attempt(
        () => sut.getFilterSuggestions(auth, dto),
        (facets) =>
          relabel({
            ...facets,
            countries: sorted(facets.countries.map((value) => fromFixture(value)!)),
            cameraMakes: sorted(facets.cameraMakes.map((value) => fromFixture(value)!)),
          }),
      ),
    }));
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('search options with counts', async () => {
    const sut = world.ctx.getService(GallerySearchService);
    const { owner, space, ownAlbum, spaceAlbum } = world.ids;
    const variants: Record<string, (auth: Auth) => SearchOptionsRequestDto> = {
      photos: () => ({ withSharedSpaces: true, withPartners: true, visibility: AssetVisibility.Timeline }),
      // visibility unset: own archive plus the spaces as the timeline shows them, as /timeline/buckets does (#1530)
      shared: () => ({ withSharedSpaces: true }),
      sharedFavorites: () => ({ withSharedSpaces: true, visibility: AssetVisibility.Timeline, isFavorite: true }),
      favorites: () => ({ isFavorite: true }),
      space: () => ({ spaceId: space }),
      ownAlbum: () => ({ albumIds: [ownAlbum] }),
      spaceAlbum: () => ({ albumIds: [spaceAlbum] }),
      archive: (auth: Auth) => ({ visibility: AssetVisibility.Archive, ownerId: me(auth) }),
      ownerArchive: () => ({ visibility: AssetVisibility.Archive, ownerId: owner }),
    };

    // The invariant the endpoint exists for: in browse mode every total is the count /timeline/buckets returns for the
    // same request (albumIds[0] as its albumId), and a request one refuses the other refuses too.
    const timeline = world.ctx.getService(TimelineService);
    const totals = await matrix(variants, async (auth, dto) => {
      const { albumIds, ...rest } = dto;
      return {
        options: await attempt(
          () => sut.getSearchOptions(auth, { ...dto, dimensions: ['total'] }),
          ({ total }) => total,
        ),
        results: await attempt(
          () => timeline.getTimeBuckets(auth, { ...(rest as Partial<TimeBucketDto>), albumId: albumIds?.[0] }),
          (buckets) => buckets.reduce((sum, { count }) => sum + count, 0),
        ),
      };
    });
    for (const [actor, byVariant] of Object.entries(totals)) {
      for (const [variant, { options, results }] of Object.entries(
        byVariant as Record<string, Record<string, unknown>>,
      )) {
        // a shared link may browse the timeline but never reaches this route (it is not `sharedLink: true`)
        if (!world.actors[actor as keyof typeof world.actors].sharedLink) {
          expect({ actor, variant, total: options }).toEqual({ actor, variant, total: results });
        }
      }
    }

    const result = await matrix(variants, async (auth, dto) =>
      attempt(() => sut.getSearchOptions(auth, { ...dto, dimensions: [...searchOptionsDimensions] }), optionCounts),
    );
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('explore and places', async () => {
    const sut = world.ctx.getService(SearchService);
    const assetRepository = world.ctx.get(AssetRepository);
    const result = await matrix({ default: () => ({}) }, async (auth) => ({
      // getExploreData's city strip needs five assets per city; the builder is driven with the same scope here.
      cities: await attempt(
        async () => {
          const { timelineSpaceIds } = await sut.resolveViewerScope(auth, 'search', { withSharedSpaces: true });
          return assetRepository.getAssetIdByCity(auth.user.id, {
            maxFields: 100,
            minAssetsPerField: 1,
            timelineSpaceIds,
          });
        },
        ({ items }) => sorted(items.map(({ data }) => name(data))),
      ),
      explore: await attempt(
        () => sut.getExploreData(auth),
        (fields) =>
          Object.fromEntries(
            fields.map(({ fieldName, items }) => [fieldName, assetList(items.map(({ data }) => data))]),
          ),
      ),
      places: await attempt(() => sut.getAssetsByCity(auth), assetList),
    }));
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('map markers', async () => {
    const mapService = world.ctx.getService(MapService);
    const spaceService = world.ctx.getService(SharedSpaceService);
    const albumService = world.ctx.getService(AlbumService);
    const { space, ownAlbum, spaceAlbum } = world.ids;

    const plain = await matrix<MapMarkerDto>(
      {
        default: () => ({}),
        shared: () => ({ withSharedSpaces: true }),
        partners: () => ({ withPartners: true }),
        sharedAlbums: () => ({ withSharedAlbums: true }),
        favorites: () => ({ isFavorite: true }),
        sharedFavorites: () => ({ withSharedSpaces: true, isFavorite: true }),
        sharedArchived: () => ({ withSharedSpaces: true, isArchived: true }),
      },
      (auth, dto) => attempt(() => mapService.getMapMarkers(auth, dto), labelsOf),
    );
    const filtered = await matrix<FilteredMapMarkerDto>(
      {
        default: () => ({}),
        shared: () => ({ withSharedSpaces: true }),
        sharedFavorites: () => ({ withSharedSpaces: true, isFavorite: true }),
        space: () => ({ spaceId: space }),
        spaceFavorites: () => ({ spaceId: space, isFavorite: true }),
        ownAlbum: () => ({ albumId: ownAlbum }),
        spaceAlbum: () => ({ albumId: spaceAlbum }),
      },
      (auth, dto) => attempt(() => spaceService.getFilteredMapMarkers(auth, dto), labelsOf),
    );
    const scoped = await matrix({ default: () => ({}) }, async (auth) => ({
      ownAlbum: await attempt(() => albumService.getMapMarkers(auth, ownAlbum), labelsOf),
      spaceAlbum: await attempt(() => albumService.getMapMarkers(auth, spaceAlbum), labelsOf),
      space: await attempt(() => spaceService.getMapMarkers(auth, space), labelsOf),
    }));
    for (const cell of [plain, filtered, scoped]) {
      expectNoPrivateLeak(cell);
    }
    expect({ plain, filtered, scoped }).toMatchSnapshot();
  });

  it('memories', async () => {
    const sut = world.ctx.getService(MemoryService);
    const { memOwner, memViewer } = world.ids.memories;
    const result = await matrix({ default: () => ({}) }, async (auth) => ({
      search: await attempt(
        () => sut.search(auth, {}),
        (memories) => Object.fromEntries(memories.map(({ id, assets }) => [name(id), assetList(assets)])),
      ),
      memOwner: await attempt(
        () => sut.get(auth, memOwner),
        ({ assets }) => assetList(assets),
      ),
      memViewer: await attempt(
        () => sut.get(auth, memViewer),
        ({ assets }) => assetList(assets),
      ),
      statistics: await attempt(
        () => sut.statistics(auth, {}),
        (stats) => stats,
      ),
    }));
    expectNoPrivateLeak(result);
    // The owner's: a link's list leaves out a memory with no photo the link may see, and its count does not.
    expectCountsMatchLists(
      result,
      HEATMAP_OWNERS,
      ({ statistics }) => (statistics as { total?: number }).total,
      ({ search }) => (typeof search === 'object' ? Object.keys(search as object) : search),
    );
    expect(result).toMatchSnapshot();
  });

  it('folders', async () => {
    const sut = world.ctx.getService(ViewService);
    const result = await matrix({ default: () => ({}) }, (auth) =>
      attempt(
        async () => {
          const paths = await sut.getUniqueOriginalPaths(auth);
          const assets = [];
          for (const path of paths) {
            assets.push(...(await sut.getAssetsByOriginalPath(auth, path)));
          }
          return { paths, assets };
        },
        ({ paths, assets }) => ({ paths: sorted(paths.map((path) => fromFixture(path)!)), assets: assetList(assets) }),
      ),
    );
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  // #1317: the representative-face picker lists faces reached through a joined identity only when the actor can read
  // the asset. Labels are the faces' assets. This world's space runs no face recognition, so it shows no person and
  // every other account is refused; the faces a member sees through a space person are pinned in
  // test/medium/specs/gallery/representative-face-identity-access.medium.spec.ts.
  it('representative face picker', async () => {
    const sut = world.ctx.getService(GalleryPeopleService);
    const result = await matrix(
      Object.fromEntries(Object.entries(world.ids.people).map(([key, id]) => [key, () => id])),
      (auth, personId) =>
        attempt(
          () => sut.getFacesForPicker(auth, personId, { page: 1, size: 100 }),
          ({ faces }) => sorted(faces.map(({ assetId }) => name(assetId))),
        ),
    );
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('tags', async () => {
    const sut = world.ctx.getService(TagService);
    const result = await matrix({ default: () => ({}) }, (auth) => attempt(() => sut.getAll(auth), labelsOf));
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('download info', async () => {
    const sut = world.ctx.getService(DownloadService);
    const { owner, space, ownAlbum, spaceAlbum } = world.ids;
    const result = await matrix<DownloadInfoDto>(
      {
        ownAlbum: () => ({ albumId: ownAlbum }),
        spaceAlbum: () => ({ albumId: spaceAlbum }),
        space: () => ({ spaceId: space }),
        me: (auth: Auth) => ({ userId: me(auth) }),
        partnerTimeline: () => ({ userId: owner }),
      },
      (auth, dto) =>
        attempt(
          () => sut.getDownloadInfo(auth, dto),
          ({ archives }) => sorted(archives.flatMap(({ assetIds }) => assetIds.map((id) => name(id)))),
        ),
    );
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('shared links', async () => {
    const sut = world.ctx.getService(SharedLinkService);
    const links = world.ids.links;
    const result: Record<string, unknown> = {};
    for (const [actor, auth] of Object.entries(world.actors)) {
      const entry: Record<string, unknown> = {
        mine: await attempt(
          () => sut.getMine(auth, []),
          ({ assets, album }) => ({ assets: assetList(assets), album: album ? name(album.id) : null }),
        ),
      };
      for (const [linkName, id] of Object.entries(links)) {
        entry[linkName] = await attempt(
          () => sut.get(auth, id),
          ({ assets }) => assetList(assets),
        );
      }
      result[actor] = entry;
    }
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('asset detail, statistics, albums, duplicates and stacks', async () => {
    const assetService = world.ctx.getService(AssetService);
    const albumService = world.ctx.getService(AlbumService);
    const duplicateService = world.ctx.getService(DuplicateService);
    const stackService = world.ctx.getService(StackService);
    const { ownAlbum, spaceAlbum } = world.ids;
    const result: Record<string, unknown> = {};
    for (const [actor, auth] of Object.entries(world.actors)) {
      const detail: string[] = [];
      const canEdit: string[] = [];
      for (const id of Object.values(world.assets)) {
        const asset = await attempt(
          () => assetService.get(auth, id),
          (dto) => dto,
        );
        if ((asset as { canEdit?: boolean }).canEdit) {
          canEdit.push(name(id));
        }
        if (typeof asset === 'object' && asset) {
          detail.push(...assetList([asset as { id: string; isFavorite?: boolean }]));
        }
      }
      result[actor] = {
        detail: sorted(detail),
        canEdit: sorted(canEdit),
        statistics: await attempt(
          () => assetService.getStatistics(auth, {}),
          (stats) => stats,
        ),
        favoriteStatistics: await attempt(
          () => assetService.getStatistics(auth, { isFavorite: true }),
          (stats) => stats,
        ),
        albums: await attempt(
          () => albumService.getAll(auth, {}),
          (albums) => Object.fromEntries(albums.map(({ id, assetCount }) => [name(id), assetCount])),
        ),
        ownAlbum: await attempt(
          () => albumService.get(auth, ownAlbum),
          ({ assetCount }) => assetCount,
        ),
        spaceAlbum: await attempt(
          () => albumService.get(auth, spaceAlbum),
          ({ assetCount }) => assetCount,
        ),
        duplicates: await attempt(
          () => duplicateService.getDuplicates(auth),
          (groups) =>
            groups.map(({ assets }) => assetList(assets)).toSorted((a, b) => a.join(',').localeCompare(b.join(','))),
        ),
        stacks: await attempt(
          () => stackService.search(auth, {}),
          (stacks) =>
            stacks
              .map(({ id, assets }) => ({ stack: name(id), assets: assetList(assets) }))
              .toSorted((a, b) => a.stack.localeCompare(b.stack)),
        ),
      };
    }
    // No list sits beside the owner's statistics, so their numbers are written here: eight private photos, one of them a
    // favourite, are counted only on an unlocked session.
    for (const actor of HEATMAP_OWNERS) {
      const unlocked = actor === 'ownerPrivateUnlocked';
      const { statistics, favoriteStatistics } = result[actor] as Record<string, unknown>;
      expect({ actor, statistics, favoriteStatistics }).toEqual({
        actor,
        statistics: unlocked ? { images: 20, videos: 0, total: 20 } : { images: 12, videos: 0, total: 12 },
        favoriteStatistics: unlocked ? { images: 5, videos: 0, total: 5 } : { images: 4, videos: 0, total: 4 },
      });
    }
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('spaces showing each asset (thumbnail badge)', async () => {
    const sut = world.ctx.getService(GalleryAssetService);
    const assetIds = Object.values(world.assets);
    const result: Record<string, unknown> = {};
    for (const [actor, auth] of Object.entries(world.actors)) {
      result[actor] = await attempt(
        () => sut.getSpaces(auth, { assetIds }),
        ({ assets }) =>
          Object.fromEntries(
            assets
              .map(({ assetId, spaceIds }) => [name(assetId), sorted(spaceIds.map((id) => name(id)))] as const)
              .toSorted(([a], [b]) => a.localeCompare(b)),
          ),
      );
    }
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  // GET /albums/{id}/stacks/{stackId}: a stack narrowed to an album's members, so it must never show an actor more
  // than GET /stacks/{id} (the `stacks` cell above) does.
  it('album stacks', async () => {
    const sut = world.ctx.getService(GalleryAlbumService);
    const { ownAlbum, spaceAlbum, stack } = world.ids;
    const result: Record<string, unknown> = {};
    for (const [actor, auth] of Object.entries(world.actors)) {
      result[actor] = {
        ownAlbum: await attempt(
          () => sut.getStack(auth, ownAlbum, stack),
          ({ assets }) => assetList(assets),
        ),
        spaceAlbum: await attempt(
          () => sut.getStack(auth, spaceAlbum, stack),
          ({ assets }) => assetList(assets),
        ),
      };
    }
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  // Private mode: the surfaces specs/2026-12-27-private-mode-design.md (Tests) adds to this oracle.
  it('smart search and smart facets', async () => {
    const { database } = world.ctx;
    const sut = world.ctx.getService(SearchService);
    const gallerySearch = world.ctx.getService(GallerySearchService);
    const { space, ownAlbum, spaceAlbum, privateModeAsset } = world.ids;
    const query = 'oracle';
    // Every private photo is taken where ownAsset is and with its camera here, so one leaking into a place or camera
    // list carries no private label: only the per-country, per-city, per-make and per-model counts show it.
    const privatePhotos = Object.entries(world.assets).filter(([label]) => privateLabelsIn(label).length > 0);
    await database
      .updateTable('asset_exif')
      .set(placeAndCamera('ownAsset'))
      .where(
        'assetId',
        'in',
        privatePhotos.map(([, assetId]) => assetId),
      )
      .execute();
    try {
      const variants = {
        default: () => ({}),
        shared: () => ({ withSharedSpaces: true }),
        sharedFavorites: () => ({ withSharedSpaces: true, isFavorite: true }),
        space: () => ({ spaceId: space }),
        ownAlbum: () => ({ albumIds: [ownAlbum] }),
        spaceAlbum: () => ({ albumIds: [spaceAlbum] }),
      };
      const result = await matrix<Partial<SmartSearchDto>>(variants, async (auth, dto) => ({
        smart: await attempt(
          () => sut.searchSmart(auth, { ...dto, query, size: 1000 } as SmartSearchDto),
          ({ assets }) => assetList(assets.items),
        ),
        facets: await attempt(
          () => sut.searchSmartFacets(auth, { ...dto, query } as SmartSearchFacetsDto),
          (facets) =>
            relabel({
              ...facets,
              people: sorted(facets.people.map((person) => personLabel(person))),
              tags: labelsOf(facets.tags),
            }),
        ),
        // /search/options in query mode, which reads the smart-facet builder
        options: await attempt(
          () =>
            gallerySearch.getSearchOptions(auth, {
              ...dto,
              query,
              dimensions: [...searchOptionsDimensions],
            } as SearchOptionsRequestDto),
          (options) => ({
            ...(optionCounts(options, personLabel) as Record<string, unknown>),
            cities: sorted(
              options.countries!.flatMap(({ cities }) =>
                cities.map(({ city, count }) => `${fromFixture(city)}:${count}`),
              ),
            ),
            cameraModels: sorted(
              options.cameraMakes!.flatMap(({ models }) =>
                models.map(({ model, count }) => `${fromFixture(model)}:${count}`),
              ),
            ),
          }),
        ),
      }));
      // Searching by a private photo's embedding is a by-id read of that photo.
      for (const [actor, auth] of Object.entries(world.actors)) {
        result[actor].similar = await attempt(
          () => sut.searchSmart(auth, { queryAssetId: privateModeAsset, size: 1000 } as SmartSearchDto),
          ({ assets }) => assetList(assets.items),
        );
      }
      expectNoPrivateLeak(result);
      expect(result).toMatchSnapshot();
    } finally {
      for (const [label, assetId] of privatePhotos) {
        await database.updateTable('asset_exif').set(placeAndCamera(label)).where('assetId', '=', assetId).execute();
      }
    }
  });

  it('people', async () => {
    const sut = world.ctx.getService(PersonService);
    const { pet, privateModePerson } = world.ids;
    const statistics = async (auth: Auth) => ({
      seenOnlyInPrivatePhotoStatistics: await attempt(
        () => sut.getStatistics(auth, privateModePerson),
        (counts) => counts,
      ),
      petStatistics: await attempt(
        () => sut.getStatistics(auth, pet),
        (counts) => counts,
      ),
    });
    const result = await matrix({ default: () => ({}) }, async (auth) => ({
      list: await attempt(
        () => sut.getAll(auth, { page: 1, size: 100 } as PersonSearchDto),
        ({ people, total, hidden }) => ({ people: labelsOf(people), total, hidden }),
      ),
      shared: await attempt(
        () => sut.getAll(auth, { page: 1, size: 100, withSharedSpaces: true } as PersonSearchDto),
        ({ people, total, hidden }) => ({ people: labelsOf(people), total, hidden }),
      ),
      ...(await statistics(auth)),
    }));
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('timeline bucket covers and bucket stack counts', async () => {
    const sut = world.ctx.getService(TimelineService);
    const { space, ownAlbum, spaceAlbum } = world.ids;
    const variants = {
      personal: (auth: Auth) => ({
        userId: me(auth),
        withSharedSpaces: true,
        withPartners: true,
        visibility: AssetVisibility.Timeline,
      }),
      archive: (auth: Auth) => ({ userId: me(auth), visibility: AssetVisibility.Archive }),
      stacked: (auth: Auth) => ({
        userId: me(auth),
        withSharedSpaces: true,
        withStacked: true,
        visibility: AssetVisibility.Timeline,
      }),
      space: () => ({ spaceId: space }),
      ownAlbum: () => ({ albumId: ownAlbum }),
      spaceAlbum: () => ({ albumId: spaceAlbum }),
    };
    const result = await matrix<Partial<TimeBucketDto>>(variants, (auth, dto) =>
      attempt(
        async () => {
          const request = { ...dto, bucketSize: TimeBucketSize.Month };
          const buckets = await sut.getTimeBuckets(auth, request);
          const covers = await sut.getTimeBucketCovers(auth, {
            ...request,
            timeBuckets: buckets.map(({ timeBucket }) => timeBucket),
          });
          const stacks: string[] = [];
          for (const { timeBucket } of buckets) {
            const bucket = JSON.parse(await sut.getTimeBucket(auth, { ...request, timeBucket })) as {
              id: string[];
              stack?: Array<[string, string] | null>;
            };
            for (const [index, entry] of (bucket.stack ?? []).entries()) {
              if (entry) {
                stacks.push(`${name(bucket.id[index])} in ${name(entry[0])} of ${entry[1]}`);
              }
            }
          }
          return {
            covers: Object.fromEntries(
              covers.map(({ timeBucket, representativeAssetId }) => [timeBucket, coverOf(representativeAssetId)]),
            ),
            stacks: sorted(stacks),
          };
        },
        (value) => value,
      ),
    );
    for (const [actor, cells] of Object.entries(result)) {
      for (const [variant, cell] of Object.entries(cells)) {
        if (typeof cell !== 'object' || actor === 'ownerPrivateUnlocked') {
          continue;
        }
        const { covers } = cell as { covers: Record<string, string> };
        expect({ actor, variant, april: privateDays(covers) }).toEqual({ actor, variant, april: [] });
      }
    }
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('calendar heatmap', async () => {
    const sut = world.ctx.getService(UserService);
    const result = await matrix({ taken: () => CalendarHeatmapType.Taken }, (auth, type) =>
      attempt(
        () => sut.getCalendarHeatmap(auth, { type, from: new Date('2024-03-01'), to: new Date('2024-04-30') }),
        ({ series, totalCount }) => ({
          totalCount,
          days: Object.fromEntries(series.filter(({ count }) => count > 0).map(({ date, count }) => [date, count])),
        }),
      ),
    );
    // The heatmap counts the caller's own photos, the Locked Folder's too, so it counts their private photos whatever
    // the lock: never stricter than the Locked Folder (the owner's rule, 2026-12-27). Links can't call the route, so
    // their cells are skipped below.
    expect(getAuthenticatedOptions(new Reflector(), [UserController.prototype.getMyCalendarHeatmap])).toMatchObject({
      sharedLink: false,
    });
    const ownersDays = privateDays((result.ownerPrivateUnlocked.taken as { days: Record<string, number> }).days);
    expect(ownersDays.length).toBeGreaterThan(0);
    for (const [actor, { taken }] of Object.entries(result)) {
      if (typeof taken !== 'object' || actor.endsWith('Link')) {
        continue;
      }
      const { days } = taken as { days: Record<string, number> };
      // The space editor owns one private photo here, `privateModeContribution`, taken on the 6th.
      const expected = HEATMAP_OWNERS.has(actor) ? ownersDays : actor === 'spaceEditor' ? ['2024-04-06'] : [];
      expect({ actor, april: privateDays(days) }).toEqual({ actor, april: expected });
    }
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  it('album activity', async () => {
    const sut = world.ctx.getService(ActivityService);
    const { ownAlbum } = world.ids;
    const result = await matrix({ default: () => ({}) }, async (auth) => {
      const activity = await attempt(
        () => sut.getAll(auth, { albumId: ownAlbum }),
        (items) =>
          sorted(items.map(({ assetId, comment, type }) => `${assetId ? name(assetId) : 'album'}:${comment ?? type}`)),
      );
      const statistics = await attempt(
        () => sut.getStatistics(auth, { albumId: ownAlbum }),
        (counts) => counts,
      );
      // The counts are of what the list shows, so a private photo's activity is not counted either.
      if (Array.isArray(activity) && typeof statistics === 'object') {
        expect(statistics).toEqual({
          comments: activity.filter((item) => !item.endsWith(':like')).length,
          likes: activity.filter((item) => item.endsWith(':like')).length,
        });
      }
      return { activity, statistics };
    });
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  // The counts beside the covers are the viewer's.
  it('album covers and Space cards', async () => {
    const albumService = world.ctx.getService(AlbumService);
    const spaceService = world.ctx.getService(SharedSpaceService);
    const timeline = world.ctx.getService(TimelineService);
    const { space } = world.ids;
    const covers: Record<string, unknown> = {};
    const counts: Record<string, unknown> = {};
    for (const [actor, auth] of Object.entries(world.actors)) {
      const albums = await settle(() => albumService.getAll(auth, {}));
      const cards = await settle(() => spaceService.getAll(auth));
      const card = await settle(() => spaceService.get(auth, space));
      const buckets = await settle(() => timeline.getTimeBuckets(auth, { spaceId: space }));
      // The Space's count is its timeline's, so it cannot hold a photo the timeline hides (the leak check sees labels).
      if (typeof card !== 'string' && Array.isArray(buckets)) {
        const shown = buckets.reduce((sum, { count }) => sum + count, 0);
        expect({ actor, assetCount: card.assetCount }).toEqual({ actor, assetCount: shown });
      }
      covers[actor] = {
        albums: Array.isArray(albums)
          ? Object.fromEntries(
              albums.map(({ id, albumThumbnailAssetId }) => [name(id), coverOf(albumThumbnailAssetId)]),
            )
          : albums,
        cards: Array.isArray(cards)
          ? Object.fromEntries(
              cards.map(({ id, recentAssetIds, thumbnailAssetId }) => [
                name(id),
                {
                  recent: sorted((recentAssetIds ?? []).map((assetId) => coverOf(assetId))),
                  cover: coverOf(thumbnailAssetId),
                },
              ]),
            )
          : cards,
        space: typeof card === 'string' ? card : coverOf(card.thumbnailAssetId),
      };
      counts[actor] = {
        cards: Array.isArray(cards)
          ? Object.fromEntries(
              cards.map(({ id, assetCount, newAssetCount }) => [name(id), { assetCount, newAssetCount }]),
            )
          : cards,
        space: typeof card === 'string' ? card : card.assetCount,
      };
    }
    // A stored cover may be private (the owner's choice); everyone but the unlocked owner gets a stand-in.
    expectNoPrivateLeak(covers);
    expectNoPrivateLeak(counts);
    expect({ covers, counts }).toMatchSnapshot();
  });

  it('stack children: asset detail and stacks by id', async () => {
    const assetService = world.ctx.getService(AssetService);
    const stackService = world.ctx.getService(StackService);
    const result: Record<string, unknown> = {};
    for (const [actor, auth] of Object.entries(world.actors)) {
      const detail: string[] = [];
      for (const [assetLabel, id] of Object.entries(world.assets)) {
        const asset = await settle(() => assetService.get(auth, id));
        if (typeof asset === 'string' || !('stack' in asset) || !asset.stack) {
          continue;
        }
        const { stack } = asset;
        detail.push(`${assetLabel} in ${name(stack.id)}: primary ${name(stack.primaryAssetId)} of ${stack.assetCount}`);
      }
      const byId: Record<string, unknown> = {};
      for (const [holding, id] of Object.entries(world.ids.stacks)) {
        byId[holding] = await attempt(
          () => stackService.get(auth, id),
          ({ primaryAssetId, assets }) => ({ primary: name(primaryAssetId), assets: assetList(assets) }),
        );
      }
      result[actor] = { detail: sorted(detail), byId };
    }
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });

  // Found by this oracle and fixed: AssetRepository.getById's stack join kept a private primary's id and counted it.
  // A locked viewer now gets a stand-in primary, and with one photo left, as here, no stack at all
  // (src/gallery/utils/stack-stand-in.ts; the spec's "Counts and covers").
  it('stack children: a stack whose primary is private is left out of its other photo for locked viewers', async () => {
    const assetService = world.ctx.getService(AssetService);
    const result: Record<string, unknown> = {};
    for (const [actor, auth] of Object.entries(world.actors)) {
      const asset = await settle(() => assetService.get(auth, world.assets.openStackMember));
      if (typeof asset === 'string') {
        result[actor] = asset;
        continue;
      }
      result[actor] =
        'stack' in asset && asset.stack
          ? { stack: name(asset.stack.id), primary: name(asset.stack.primaryAssetId), count: asset.stack.assetCount }
          : null;
    }
    expectNoPrivateLeak(result);
    for (const actor of ['owner', 'partner'] as const) {
      expect({ actor, stack: result[actor] }).toEqual({ actor, stack: null });
    }
    expect(result.ownerPrivateUnlocked).toEqual({
      stack: 'privatePrimaryStack',
      primary: 'privateModeStackPrimary',
      count: 2,
    });
  });

  // Found by this oracle and fixed: PersonService.getStatistics passed no private viewer, so the unlocked owner's
  // counts left out their own private photos. The pet has a face on petAsset and on privateModeSpaceAsset; locked, the
  // owner counts petAsset only.
  it('people: the unlocked owner counts their own private photos in a person', async () => {
    const sut = world.ctx.getService(PersonService);
    const { pet, privateModePerson } = world.ids;
    const { owner, ownerPrivateUnlocked } = world.actors;
    expect(await sut.getStatistics(ownerPrivateUnlocked, pet)).toEqual({ assets: 2, faces: 2 });
    expect(await sut.getStatistics(ownerPrivateUnlocked, privateModePerson)).toEqual({ assets: 1, faces: 1 });
    expect(await sut.getStatistics(owner, pet)).toEqual({ assets: 1, faces: 1 });
    expect(await sut.getStatistics(owner, privateModePerson)).toEqual({ assets: 0, faces: 0 });
  });

  // The People page list (withSharedSpaces) and the face picker read faces through an identity, and no private face
  // above has one. This links privateModePerson's face and a face of `human` on privateModeSpaceAsset, asks the
  // locked and the unlocked owner, and unlinks them again.
  it('people: a private face joined to an identity is shown to the unlocked owner only', async () => {
    const faceIdentity = world.ctx.get(FaceIdentityRepository);
    const people = world.ctx.getService(PersonService);
    const picker = world.ctx.getService(GalleryPeopleService);
    const { privateModePerson } = world.ids;
    const { human } = world.ids.people;
    const privateFace = await world.ctx.database
      .selectFrom('asset_face')
      .select('id')
      .where('personGroupId', '=', privateModePerson)
      .executeTakeFirstOrThrow();
    const { assetFace: humanFace } = await world.ctx.newAssetFace({
      assetId: world.assets.privateModeSpaceAsset,
      personGroupId: human,
    });
    const identityOf = (personId: string) => faceIdentity.ensurePersonIdentity(personId).then(({ id }) => id);
    const links = [
      { assetFaceId: privateFace.id, identityId: await identityOf(privateModePerson) },
      { assetFaceId: humanFace.id, identityId: await identityOf(human) },
    ];
    for (const link of links) {
      await faceIdentity.linkFace({ ...link, source: 'owner-person' });
    }
    const seen = async (auth: Auth) => {
      const shared = await people.getAll(auth, { page: 1, size: 100, withSharedSpaces: true } as PersonSearchDto);
      const { faces } = await picker.getFacesForPicker(auth, human, { page: 1, size: 100 });
      return { shared: labelsOf(shared.people), picker: sorted(faces.map(({ assetId }) => name(assetId))) };
    };
    try {
      const locked = await seen(world.actors.owner);
      expect(locked.shared).toContain('human');
      expect(privateLabelsIn(locked)).toEqual([]);
      expect(await seen(world.actors.ownerPrivateUnlocked)).toEqual({
        shared: sorted([...locked.shared, 'privateModePerson']),
        picker: sorted([...locked.picker, 'privateModeSpaceAsset']),
      });
    } finally {
      await faceIdentity.unlinkFaces(links.map(({ assetFaceId }) => assetFaceId));
      await world.ctx.database.deleteFrom('asset_face').where('id', '=', humanFace.id).execute();
    }
  });

  // Private fixtures the world above leaves out, added here and taken away again: the two private stacks in an album,
  // a tag on a private photo only, and a private Space cover.
  it('album stacks, a tag and a Space cover reached only through a private photo', async () => {
    const { database } = world.ctx;
    const albumService = world.ctx.getService(GalleryAlbumService);
    const searchService = world.ctx.getService(SearchService);
    const spaceService = world.ctx.getService(SharedSpaceService);
    const { ownAlbum, space, stacks } = world.ids;
    const {
      privateModeStackPrimary,
      openStackMember,
      openStackPrimary,
      privateModeStackMember,
      privateModeSpaceAsset,
    } = world.assets;
    const stacked = [privateModeStackPrimary, openStackMember, openStackPrimary, privateModeStackMember];
    await database
      .insertInto('album_asset')
      .values(stacked.map((assetId) => ({ albumId: ownAlbum, assetId })))
      .execute();
    const { tag } = await world.ctx.newTag({ userId: world.ids.owner, value: 'privateModeTag' });
    world.labels.set(tag.id, 'privateModeTag');
    await world.ctx.newTagAsset({ tagIds: [tag.id], assetIds: [privateModeSpaceAsset] });
    const { thumbnailAssetId } = await database
      .selectFrom('shared_space')
      .select('thumbnailAssetId')
      .where('id', '=', space)
      .executeTakeFirstOrThrow();
    await database
      .updateTable('shared_space')
      .set({ thumbnailAssetId: privateModeSpaceAsset })
      .where('id', '=', space)
      .execute();
    try {
      const result: Record<string, Record<string, unknown>> = {};
      for (const [actor, auth] of Object.entries(world.actors)) {
        result[actor] = {
          withPrivatePrimary: await attempt(
            () => albumService.getStack(auth, ownAlbum, stacks.withPrivatePrimary),
            ({ assets }) => assetList(assets),
          ),
          withPrivateMember: await attempt(
            () => albumService.getStack(auth, ownAlbum, stacks.withPrivateMember),
            ({ assets }) => assetList(assets),
          ),
          tags: await attempt(() => searchService.getTagSuggestions(auth, { withSharedSpaces: true }), labelsOf),
          spaceTags: await attempt(() => searchService.getTagSuggestions(auth, { spaceId: space }), labelsOf),
          spaceCover: await attempt(
            () => spaceService.get(auth, space),
            ({ thumbnailAssetId }) => coverOf(thumbnailAssetId),
          ),
        };
      }
      expectNoPrivateLeak(result);
      // Locked, each stack keeps one photo, a plain photo and no stack (src/gallery/utils/stack-stand-in.ts), and the
      // Space shows a stand-in cover; the member's suggestions still list the Space's other tags.
      const { owner, ownerPrivateUnlocked, spaceViewer } = result;
      expect(owner).toMatchObject({
        withPrivatePrimary: 'error:BadRequestException',
        withPrivateMember: 'error:BadRequestException',
        spaceCover: 'notPrivate',
      });
      expect(spaceViewer.spaceTags).toContain('tagSpace');
      expect(ownerPrivateUnlocked).toEqual({
        withPrivatePrimary: ['openStackMember', 'privateModeStackPrimary'],
        withPrivateMember: ['openStackPrimary', 'privateModeStackMember'],
        tags: sorted([...(owner.tags as string[]), 'privateModeTag']),
        spaceTags: sorted([...(owner.spaceTags as string[]), 'privateModeTag']),
        spaceCover: 'privateModeSpaceAsset',
      });
    } finally {
      await database
        .deleteFrom('album_asset')
        .where('albumId', '=', ownAlbum)
        .where('assetId', 'in', stacked)
        .execute();
      await database.deleteFrom('tag').where('id', '=', tag.id).execute();
      world.labels.delete(tag.id);
      await database.updateTable('shared_space').set({ thumbnailAssetId }).where('id', '=', space).execute();
    }
  });

  // The one write surface here: which assets each actor can put its own tag on through PUT /tags/assets. #734 lets a
  // space Owner/Editor tag a member's space asset (AssetUpdate plus the space edit grant); a viewer, a non-member and
  // a shared link tag nothing. Runs last because it writes; each actor's tag is deleted again.
  it('tag writes', async () => {
    const sut = world.ctx.getService(TagService);
    world.ctx.getMock(EventRepository).emit.mockResolvedValue();
    const result: Record<string, unknown> = {};
    for (const [actor, auth] of Object.entries(world.actors)) {
      const { tag } = await world.ctx.newTag({ userId: me(auth), value: `write-${actor}` });
      const bulk = await attempt(
        () => sut.bulkTagAssets(auth, { tagIds: [tag.id], assetIds: Object.values(world.assets) }),
        ({ count }) => count,
      );
      const tagged = await world.ctx.database
        .selectFrom('tag_asset')
        .select('assetId as id')
        .where('tagId', '=', tag.id)
        .execute();
      result[actor] = { bulk, tagged: labelsOf(tagged) };
      await world.ctx.database.deleteFrom('tag').where('id', '=', tag.id).execute();
    }
    expectNoPrivateLeak(result);
    expect(result).toMatchSnapshot();
  });
});
