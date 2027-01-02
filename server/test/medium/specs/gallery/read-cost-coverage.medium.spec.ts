import { HttpStatus, RequestMethod } from '@nestjs/common';
import { HTTP_CODE_METADATA, METHOD_METADATA } from '@nestjs/common/constants.js';
import { Reflector } from '@nestjs/core';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { controllers } from 'src/controllers/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { LibraryWorld } from 'test/medium/specs/gallery/read-cost.fixtures.js';
import { KnownGrowth } from 'test/medium/specs/gallery/read-cost.measure.js';
import { libraryReads } from 'test/medium/specs/gallery/read-cost.reads.js';
import { SweepContext, World } from 'test/medium/specs/gallery/space-read-sweep.fixtures.js';
import { Reads, sweepReads } from 'test/medium/specs/gallery/space-read-sweep.reads.js';

// Every route that reads is measured by the read cost gate, or says here why not. Needs no database, so it runs on every
// server pull request: a new endpoint cannot arrive unmeasured without someone noticing.

const because = (reason: string, routes: string[]) => Object.fromEntries(routes.map((route) => [route, reason]));

/** Why, by controller or by `Controller.method`. */
const NOT_MEASURED: Record<string, string> = {
  ...because('Sends a file. Its queries find one row by id.', [
    'GalleryAssetController.viewAssetDepth',
    'GalleryAssetController.playAssetVideoDataSaver',
    'GalleryFaceController',
    'GalleryPeopleController.getPersonFaceThumbnail',
    'SharedSpaceController.getSpacePersonFaceThumbnail',
    'SharedSpaceController.getSpacePersonThumbnail',
    'AssetFilesController.getAssetFile',
    'AssetFilesController.downloadAssetFile',
    'AssetMediaController.downloadAsset',
    'AssetMediaController.viewAsset',
    'AssetMediaController.playAssetVideo',
    'AssetUploadController',
    'DownloadController.downloadArchive',
    'PersonController.getPersonThumbnail',
    'UserController.getProfileImage',
    'VideoStreamController',
  ]),
  ...because('Finds one row by id, or the few of one user.', [
    'GalleryAlbumController.getAlbumStack',
    'GalleryAssetController.getAssetTrim',
    'AssetController.getAssetMetadataByKey',
    'NotificationController.getNotification',
    'SharedLinkController.getSharedLinkById',
    'SessionController',
    'ApiKeyController',
    'PasskeyController',
    'UserGroupController',
    'UserController.getMyUser',
    'UserController.getMyPreferences',
    'UserController.getUserLicense',
    'UserController.getUserOnboarding',
    'UserController.getUser',
    'WorkflowController',
    'PluginController',
  ]),
  ...because('Grows with the number of users, not photos.', ['UserController.searchUsers']),
  ...because(
    'Needs smart search or face embeddings, which the seeded server does not have. The nightly sweep does not measure them either.',
    ['GallerySearchController.searchSmartFacets', 'SearchController.searchSmart', 'FaceSuggestionController'],
  ),
  ...because('Reads the geocoding data, which is the same on every server.', [
    'MapController.reverseGeocode',
    'SearchController.searchPlaces',
  ]),
  ...because('For administrators, about the whole server: it is meant to grow with it.', [
    'FaceRepairAdminController',
    'IntegrityAdminController',
    'LibraryController',
    'MaintenanceController',
    'NotificationAdminController',
    'QueueController',
    'JobController',
    'ServerController',
    'SpatialSceneAdminController',
    'StorageMigrationController',
    'UserAdminController',
    'DatabaseBackupController',
  ]),
  ...because('Settings and state of the server. No photos involved.', [
    'AppController',
    'AuthController',
    'OAuthController',
    'ConfigUserController',
    'ConfigAdminController',
    'ConfigPublicController',
    'SystemConfigController',
    'SystemMetadataController',
    'GalleryServerController',
    'NotificationController.getAppriseTags',
  ]),
  ...because('Always answers with an empty list.', [
    'GalleryClusterGroupController',
    'PersonController.getUsersForPeople',
  ]),
  ...because('A write that answers 200.', [
    'CleanupController.commitCleanup',
    'DuplicateController.resolveDuplicates',
    'GalleryPeopleController.chooseRepresentativeFaceAutomatically',
    'PersonController.mergePeople',
    'PersonController.mergePersonLegacy',
    'SharedSpaceController.confirmSpacePersonFaceSuggestion',
    'SharedSpaceController.rejectSpacePersonFaceSuggestion',
    'SharedSpaceController.ignoreSpacePersonFaceSuggestion',
    'SharedSpaceController.dismissSpacePersonFaceSuggestion',
    'TrashController',
  ]),
};

const FOLDER = 'test/medium/specs/gallery';

type Handler = (...args: unknown[]) => unknown;
type Route = { name: string; calls: string[] };

const reflector = new Reflector();

const isRead = (handler: Handler) => {
  const method = reflector.get<RequestMethod | undefined>(METHOD_METADATA, handler);
  return (
    method === RequestMethod.GET ||
    // A read whose filters do not fit in a URL. Writes answer 201 or 204, apart from the ones listed above.
    (method === RequestMethod.POST && reflector.get<number | undefined>(HTTP_CODE_METADATA, handler) === HttpStatus.OK)
  );
};

/** The routes that read, with the service methods each one calls (`TimelineService.getTimeBuckets`). */
const readRoutes = (): Route[] =>
  [...new Set(controllers)].flatMap((controller) => {
    const names = /constructor\(([^)]*)\)/.exec(controller.toString())?.[1].split(',') ?? [];
    const types = reflector.get<{ name: string }[] | undefined>('design:paramtypes', controller) ?? [];
    const services = new Map(names.map((name, index) => [name.trim(), types[index]?.name]));
    const prototype = controller.prototype as unknown as Record<string, Handler>;
    return Object.getOwnPropertyNames(prototype)
      .filter((name) => name !== 'constructor' && isRead(prototype[name]))
      .map((name) => ({
        name: `${controller.name}.${name}`,
        calls: prototype[name]
          .toString()
          .matchAll(/this\.(\w+)\.(\w+)\(/g)
          .map(([, field, method]) => `${services.get(field)}.${method}`)
          .filter((call) => /Service\./.test(call))
          .toArray(),
      }));
  });

/** The reads per viewer, and the service methods they call, found by running them against services that only take notes. */
const measured = async () => {
  const calls = new Set<string>();
  const recorder = (service: string) =>
    new Proxy(
      {},
      {
        get: (_, method: string) => () => {
          calls.add(`${service}.${method}`);
          return Promise.resolve([]);
        },
      },
    );
  const ctx = { getService: (service: { name: string }) => recorder(service.name) } as unknown as SweepContext;
  const sync = { sut: recorder('SyncService') } as unknown as SyncTestContext;
  // Any property of a world is an id, a list of ids or another world, and none of them is looked at.
  const world: unknown = new Proxy([] as unknown[], {
    get: (target, key) => (key in target || typeof key === 'symbol' ? Reflect.get(target, key) : world),
  });
  const reads: Record<string, Reads> = {
    space: sweepReads(ctx, sync, world as World),
    ...libraryReads(ctx, sync, world as LibraryWorld),
  };
  for (const read of Object.values(reads).flatMap((all) => Object.values(all))) {
    await read();
  }
  return { reads, calls };
};

describe('read cost coverage', () => {
  it('measures every route that reads, or says why not', async () => {
    const { calls: measuredCalls } = await measured();
    const missing: string[] = [];
    const excuses = new Set(Object.keys(NOT_MEASURED));
    for (const { name, calls } of readRoutes()) {
      const excuse = [name, name.split('.', 1)[0]].find((key) => key in NOT_MEASURED);
      const isMeasured = calls.length > 0 && calls.every((call) => measuredCalls.has(call));
      if (excuse && !(isMeasured && excuse === name)) {
        excuses.delete(excuse);
      } else if (!isMeasured) {
        missing.push(`${name} (${calls.join(', ') || 'no service call found'})`);
      }
    }
    expect(
      missing,
      'These routes read, and the read cost gate does not measure them. Add a read to read-cost.reads.ts, or a reason to NOT_MEASURED in this file.',
    ).toEqual([]);
    expect([...excuses], 'These entries of NOT_MEASURED match no unmeasured route any more. Remove them.').toEqual([]);
  });

  it('has no entry in read-cost.known-growth.json for a read that is gone', async () => {
    const { reads } = await measured();
    const known = JSON.parse(readFileSync(resolve(FOLDER, 'read-cost.known-growth.json'), 'utf8')) as KnownGrowth;
    const gone = Object.entries(known).flatMap(([viewer, entries]) =>
      Object.keys(entries)
        .filter((read) => !(read in (reads[viewer] ?? {})))
        .map((read) => `${viewer}: ${read}`),
    );
    expect(gone, 'Remove or rename these entries.').toEqual([]);
  });
});
