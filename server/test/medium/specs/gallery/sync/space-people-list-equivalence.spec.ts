import { Kysely } from 'kysely';
import { AssetVisibility, SharedSpaceRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { SyncTestContext, newMediumService } from 'test/medium.factory.js';
import {
  newFaceIdentity,
  newSpacePerson,
  newSpacePersonFace,
  syncAuthFor,
} from 'test/medium/specs/gallery/sync/space-people.fixtures.js';
import { getKyselyDB } from 'test/utils.js';

// specs/2026-12-04-space-people-sync-design.md, "What the app does": a reference implementation of the client rules,
// fed only by the synced rows (plus photo membership and state read from the database, since those streams are not
// part of this change), must give the same list as SharedSpaceService.getSpacePeople.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

const MIN_FACES = 3;

const types = [
  SyncRequestType.PeopleV1,
  SyncRequestType.SharedSpacePeopleV1,
  SyncRequestType.SharedSpaceAssetFacesV1,
  SyncRequestType.SharedSpacePersonFacesV1,
  SyncRequestType.SharedSpacePersonAliasesV1,
  SyncRequestType.SpacePersonFavoritesV1,
];

type Event = { type: string; data: Record<string, any> };

/** What a phone holds after applying the streams in order. */
class LocalStore {
  persons = new Map<string, Record<string, any>>();
  links = new Map<string, { personId: string; assetFaceId: string }>();
  faces = new Map<string, Record<string, any>>();
  aliases = new Map<string, string>();
  favoriteIdentities = new Set<string>();
  identityLinks = new Map<string, { personId: string; identityId: string }>();
  ownPeople = new Map<string, { isFavorite: boolean }>();

  apply(events: Event[]) {
    for (const { type, data } of events) {
      switch (type) {
        case SyncEntityType.PersonV1: {
          this.ownPeople.set(data.id, { isFavorite: data.isFavorite });
          break;
        }
        case SyncEntityType.PersonDeleteV1: {
          this.ownPeople.delete(data.personId);
          break;
        }
        case SyncEntityType.SharedSpacePersonV1:
        case SyncEntityType.SharedSpacePersonBackfillV1: {
          this.persons.set(data.id, data);
          break;
        }
        case SyncEntityType.SharedSpacePersonDeleteV1: {
          this.persons.delete(data.personId);
          for (const [key, link] of this.links) {
            if (link.personId === data.personId) {
              this.links.delete(key);
            }
          }
          break;
        }
        case SyncEntityType.SharedSpacePersonFaceV1:
        case SyncEntityType.SharedSpacePersonFaceBackfillV1: {
          this.links.set(`${data.personId}|${data.assetFaceId}`, {
            personId: data.personId,
            assetFaceId: data.assetFaceId,
          });
          break;
        }
        case SyncEntityType.SharedSpacePersonFaceDeleteV1: {
          this.links.delete(`${data.personId}|${data.assetFaceId}`);
          break;
        }
        case SyncEntityType.SharedSpaceAssetFaceCreateV1:
        case SyncEntityType.SharedSpaceAssetFaceUpdateV1:
        case SyncEntityType.SharedSpaceAssetFaceBackfillV1: {
          this.faces.set(data.id, data);
          break;
        }
        case SyncEntityType.SharedSpacePersonAliasV1: {
          this.aliases.set(data.personId, data.alias);
          break;
        }
        case SyncEntityType.SharedSpacePersonAliasDeleteV1: {
          this.aliases.delete(data.personId);
          break;
        }
        case SyncEntityType.FaceIdentityFavoriteV1: {
          this.favoriteIdentities.add(data.identityId);
          break;
        }
        case SyncEntityType.FaceIdentityFavoriteDeleteV1: {
          this.favoriteIdentities.delete(data.identityId);
          break;
        }
        case SyncEntityType.PersonIdentityV1: {
          this.identityLinks.set(`${data.personId}|${data.identityId}`, {
            personId: data.personId,
            identityId: data.identityId,
          });
          break;
        }
        case SyncEntityType.PersonIdentityDeleteV1: {
          this.identityLinks.delete(`${data.personId}|${data.identityId}`);
          break;
        }
      }
    }
  }

  /** identityFavorite: the owned person's flag when the user owns one linked to the identity, else the fallback row. */
  isFavorite(identityId: string | null) {
    if (!identityId) {
      return false;
    }
    const owned = this.identityLinks.values().find((link) => link.identityId === identityId);
    const person = owned && this.ownPeople.get(owned.personId);
    return person ? person.isFavorite : this.favoriteIdentities.has(identityId);
  }
}

/** The photos of a space by any of the three ways, with their state; the app's space timeline holds this. */
const spacePhotos = async (spaceId: string) => {
  const direct = db.selectFrom('shared_space_asset').select('assetId').where('spaceId', '=', spaceId);
  const library = db
    .selectFrom('asset')
    .innerJoin('shared_space_library', 'shared_space_library.libraryId', 'asset.libraryId')
    .select('asset.id as assetId')
    .where('shared_space_library.spaceId', '=', spaceId);
  const album = db
    .selectFrom('album_asset')
    .innerJoin('shared_space_album', 'shared_space_album.albumId', 'album_asset.albumId')
    .innerJoin('album', 'album.id', 'album_asset.albumId')
    .select('album_asset.assetId')
    .where('shared_space_album.spaceId', '=', spaceId)
    .where('album.deletedAt', 'is', null);
  const rows = await db
    .selectFrom('asset')
    .select('asset.id')
    .where('asset.id', 'in', direct.union(library).union(album))
    .where('asset.deletedAt', 'is', null)
    .where('asset.isOffline', '=', false)
    .where('asset.visibility', 'in', [AssetVisibility.Timeline, AssetVisibility.Archive])
    .execute();
  return new Set(rows.map(({ id }) => id));
};

const trimName = (name: string) => name.trim() || null;

const listFromSyncedRows = async (store: LocalStore, spaceId: string) => {
  const space = await db.selectFrom('shared_space').selectAll().where('id', '=', spaceId).executeTakeFirstOrThrow();
  const photos = await spacePhotos(spaceId);
  const shown = (person: Record<string, any>) =>
    store.links.values().some((link) => {
      const face = link.personId === person.id ? store.faces.get(link.assetFaceId) : undefined;
      return !!face && face.isVisible && face.deletedAt === null && photos.has(face.assetId);
    });
  return store.persons
    .values()
    .filter((person) => person.spaceId === spaceId && !person.isHidden)
    .filter((person) => person.type !== 'pet' || space.petsEnabled)
    .filter((person) => person.name !== '' || person.assetCount >= MIN_FACES)
    .filter((person) => shown(person))
    .map((person) => ({
      person,
      isFavorite: store.isFavorite(person.identityId),
      name: trimName(person.name),
    }))
    .toArray()
    .toSorted((a, b) => {
      if (a.isFavorite !== b.isFavorite) {
        return a.isFavorite ? -1 : 1;
      }
      if (a.name !== b.name) {
        if (a.name === null) {
          return 1;
        }
        if (b.name === null) {
          return -1;
        }
        return a.name < b.name ? -1 : 1;
      }
      if (a.name === null && a.person.assetCount !== b.person.assetCount) {
        return b.person.assetCount - a.person.assetCount;
      }
      return a.person.id < b.person.id ? -1 : 1;
    })
    .map(({ person, isFavorite }) => ({
      id: person.id,
      name: person.name,
      alias: store.aliases.get(person.id) ?? null,
      isFavorite,
    }));
};

const setup = async () => {
  const ctx = new SyncTestContext(db);
  const { ctx: serviceCtx, sut } = newMediumService(SharedSpaceService, {
    database: db,
    real: [
      AccessRepository,
      AssetRepository,
      GalleryAssetRepository,
      GalleryPersonRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      PersonRepository,
      FilterSuggestionRepository,
      SearchRepository,
      FaceSearchRepository,
      SmartFacetRepository,
      SharedSpaceRepository,
    ],
    mock: [JobRepository, LoggingRepository, QueueMaintenanceRepository, SystemMetadataRepository],
  });
  clearConfigCache();
  serviceCtx
    .getMock(SystemMetadataRepository)
    .get.mockResolvedValue({ machineLearning: { facialRecognition: { minFaces: MIN_FACES } } } as any);

  const { user: owner } = await ctx.newUser();
  const { user: viewer } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id, role: SharedSpaceRole.Viewer });
  const auth = await syncAuthFor(ctx, viewer);

  /** A photo carrying one visible face linked to `personId`. */
  const photoWithFace = async (personId: string, asset: { libraryId?: string } = {}) => {
    const { asset: photo } = await ctx.newAsset({ ownerId: owner.id, ...asset });
    const { assetFace: face } = await ctx.newAssetFace({ assetId: photo.id });
    await newSpacePersonFace(db, { personId, assetFaceId: face.id });
    return { photo, face };
  };

  // Direct: Ada (favorite through the viewer's own person) and an unnamed person under minFaces.
  const { identity: adaIdentity } = await newFaceIdentity(db);
  const { person: ada } = await newSpacePerson(db, { spaceId: space.id, name: 'Ada', identityId: adaIdentity.id });
  const { photo: direct } = await photoWithFace(ada.id);
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: direct.id });
  const { person: fewFaces } = await newSpacePerson(db, { spaceId: space.id, assetCount: 1 });
  const { assetFace: fewFace } = await ctx.newAssetFace({ assetId: direct.id });
  await newSpacePersonFace(db, { personId: fewFaces.id, assetFaceId: fewFace.id });
  const { person: ownAda } = await ctx.newPerson({ ownerId: viewer.id, isFavorite: true });
  await db
    .insertInto('person_identity')
    .values({ personGroupId: ownAda.personGroupId, ownerId: viewer.id, identityId: adaIdentity.id })
    .execute();

  // Library: Bob, with the viewer's alias and a fallback favorite.
  const { library } = await ctx.newLibrary({ ownerId: owner.id });
  await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
  const { identity: bobIdentity } = await newFaceIdentity(db);
  const { person: bob } = await newSpacePerson(db, { spaceId: space.id, name: 'Bob', identityId: bobIdentity.id });
  const { photo: libraryPhoto } = await photoWithFace(bob.id, { libraryId: library.id });
  await db
    .insertInto('shared_space_person_alias')
    .values({ personId: bob.id, userId: viewer.id, alias: 'Bobby' })
    .execute();
  await db.insertInto('face_identity_favorite').values({ userId: viewer.id, identityId: bobIdentity.id }).execute();

  // Linked album: an unnamed person over minFaces, and Cleo, whose only face is hidden.
  const { person: unnamed } = await newSpacePerson(db, { spaceId: space.id, assetCount: 5 });
  const { photo: albumPhoto } = await photoWithFace(unnamed.id);
  const { album } = await ctx.newAlbum({ ownerId: owner.id }, [albumPhoto.id]);
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
  const { person: cleo } = await newSpacePerson(db, { spaceId: space.id, name: 'Cleo' });
  const { photo: cleoPhoto, face: cleoFace } = await photoWithFace(cleo.id);
  await ctx.newAlbumAsset({ albumId: album.id, assetId: cleoPhoto.id });
  await db.updateTable('asset_face').set({ isVisible: false }).where('id', '=', cleoFace.id).execute();

  // A hidden person.
  const { person: hidden } = await newSpacePerson(db, { spaceId: space.id, name: 'Dora', isHidden: true });
  const { photo: hiddenPhoto } = await photoWithFace(hidden.id);
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: hiddenPhoto.id });

  const store = new LocalStore();
  const sync = async () => {
    const events = (await ctx.syncStream(auth, types)) as Event[];
    store.apply(events);
    await ctx.syncAckAll(auth, events as any);
  };
  const serverList = async () => {
    const people = await sut.getSpacePeople(auth, space.id);
    return people.map(({ id, name, alias, isFavorite }) => ({
      id,
      name,
      alias,
      isFavorite,
    }));
  };

  return {
    ctx,
    store,
    sync,
    serverList,
    space,
    viewer,
    ada,
    bob,
    cleo,
    cleoFace,
    unnamed,
    direct,
    libraryPhoto,
    album,
    adaIdentity,
    ownAda,
  };
};

describe('space people list from synced rows', () => {
  it('matches getSpacePeople through every change', async () => {
    const s = await setup();
    const check = async (step: string) => {
      await s.sync();
      const server = await s.serverList();
      expect({ step, list: await listFromSyncedRows(s.store, s.space.id) }).toEqual({ step, list: server });
      return server;
    };

    const initial = await check('initial');
    expect(initial.map(({ name }) => name)).toEqual(['Ada', 'Bob', '']);

    await db.updateTable('asset_face').set({ isVisible: true }).where('id', '=', s.cleoFace.id).execute();
    await check('face shown');
    await db.updateTable('asset_face').set({ isVisible: false }).where('id', '=', s.cleoFace.id).execute();
    await check('face hidden');

    await db
      .updateTable('shared_space_person_alias')
      .set({ alias: 'Robert' })
      .where('personId', '=', s.bob.id)
      .execute();
    await check('alias changed');

    await db.deleteFrom('face_identity_favorite').where('userId', '=', s.viewer.id).execute();
    await db
      .updateTable('person')
      .set({ isFavorite: false })
      .where('personGroupId', '=', s.ownAda.personGroupId)
      .execute();
    await check('favorites removed');

    await db.updateTable('asset').set({ deletedAt: new Date() }).where('id', '=', s.libraryPhoto.id).execute();
    await check('library photo trashed');
    await db.updateTable('asset').set({ deletedAt: null }).where('id', '=', s.libraryPhoto.id).execute();
    await check('library photo restored');

    await db.deleteFrom('shared_space_asset').where('assetId', '=', s.direct.id).execute();
    await check('photo removed from the space');

    await db.deleteFrom('shared_space_album').where('albumId', '=', s.album.id).execute();
    const last = await check('album unlinked');
    expect(last.map(({ name }) => name)).toEqual(['Bob']);
  });
});
