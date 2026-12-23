import { uploadTag } from '#lib/gallery/import/takeout-metadata.ts';
import { takeoutMetadataManager } from '#lib/gallery/managers/takeout-metadata-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { uploadRequest } from '#lib/utils.ts';
import { hashFile } from '#lib/utils/file-uploader.ts';
import type { TakeoutMediaItem } from '#lib/utils/google-takeout-parser.ts';
import { uploadTakeoutItem } from '#lib/utils/google-takeout-uploader.ts';
import { factory } from '#test/unit/factories.ts';
import { test as base } from '#test/unit/fixtures.ts';
import type { Mock } from '#test/unit/mocks/mock.ts';
import {
  AssetMediaStatus,
  AssetRejectReason,
  AssetUploadAction,
  getBaseUrl,
  setBaseUrl,
  type AssetMetadataUpsertItemDto,
} from '@immich/sdk';

// These two transports are outside the fetch-based API fixture: uploads use XHR and hashing
// uses a worker. Keep the real SDK, authentication manager and metadata requests in every test.
vi.mock('#lib/utils.ts', { spy: true });
vi.mock('#lib/utils/file-uploader.ts', { spy: true });

const options = { importFavorites: true, importArchived: true, importDescriptions: true, skipDuplicates: true };
const item = (): TakeoutMediaItem => ({
  path: 'Takeout/Google Photos/Trip/photo.jpg',
  name: 'photo.jpg',
  size: 5,
  lastModified: 1_609_459_200_000,
  getFile: () => Promise.resolve(new File(['photo'], 'photo.jpg')),
  metadata: {
    title: 'photo.jpg',
    description: 'Trip description',
    dateTaken: new Date('2021-01-01T00:00:00Z'),
    latitude: 48.8566,
    longitude: 2.3522,
    isArchived: true,
    isFavorite: true,
  },
});

const test = base.extend<{ assetId: string; markerKey: string }>({
  assetId: async ({ data }, use) => {
    const asset = factory.asset({ ownerId: data.user.id });
    data.addAssets(asset);
    authManager.setUser(data.user);
    vi.mocked(hashFile).mockResolvedValue('checksum');
    vi.mocked(uploadRequest).mockResolvedValue({
      data: { id: asset.id, status: AssetMediaStatus.Created },
      status: 201,
    });
    const originalBaseUrl = getBaseUrl();
    await use(asset.id);
    setBaseUrl(originalBaseUrl);
    takeoutMetadataManager.setPending(uploadKey(), false);
    vi.restoreAllMocks();
  },
  markerKey: async ({ assetId }, use) => {
    const key = `gallery:takeout-metadata:${JSON.stringify([getBaseUrl(), authManager.user.id, assetId])}`;
    await use(key);
    takeoutMetadataManager.setPending(key, false);
  },
});

function duplicatePreflight(api: Mock['api'], assetId: string) {
  api.on({
    checkBulkUpload: () => ({
      json: {
        results: [{ id: 'photo.jpg', assetId, action: AssetUploadAction.Reject, reason: AssetRejectReason.Duplicate }],
      },
    }),
  });
}

const uploadKey = () => `gallery:takeout-upload:${JSON.stringify([getBaseUrl(), authManager.user.id, 'checksum'])}`;

/** No answer reaches the browser. Returns what the server keeps with the photo if the upload arrived. */
async function loseAnswer(): Promise<AssetMetadataUpsertItemDto[]> {
  vi.mocked(uploadRequest).mockRejectedValueOnce(new Event('error'));
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ assetId: '', status: 'error' });
  return JSON.parse(vi.mocked(uploadRequest).mock.lastCall![0].data.get('metadata') as string);
}

/** What the server has stored with the photo: the tag of the upload it came from, if any. */
function storedWith(api: Mock['api'], items: AssetMetadataUpsertItemDto[]) {
  api.on({
    getAssetMetadata: () => ({ json: items.map((item) => ({ ...item, updatedAt: '2021-01-01T00:00:00.000Z' })) }),
  });
}

async function failMetadata(api: Mock['api'], assetId: string, markerKey: string) {
  api.on({ updateAsset: () => ({ status: 503, json: { message: 'Metadata unavailable' } }) });
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ assetId, status: 'error' });
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
  expect(localStorage.getItem(markerKey)).toBe('pending');
}

function allowMetadata(api: Mock['api']) {
  api.on({ updateAsset: () => ({ json: factory.asset() }) });
}

for (const path of ['preflight', 'upload']) {
  test(`retries unfinished metadata through the ${path} duplicate path`, async ({ api, assetId, markerKey }) => {
    await failMetadata(api, assetId, markerKey);
    allowMetadata(api);
    storedWith(api, []);
    if (path === 'preflight') {
      duplicatePreflight(api, assetId);
    } else {
      vi.mocked(uploadRequest).mockResolvedValue({
        data: { id: assetId, status: AssetMediaStatus.Duplicate },
        status: 200,
      });
    }
    expect(await uploadTakeoutItem(item(), options)).toEqual({ assetId, status: 'duplicate' });
    expect(api.updateAsset).toHaveBeenCalledWith({
      params: { id: assetId },
      body: {
        latitude: 48.8566,
        longitude: 2.3522,
        description: 'Trip description',
        dateTimeOriginal: '2021-01-01T00:00:00.000Z',
        visibility: 'archive',
      },
    });
    expect(api.updateAsset.calls).toHaveLength(2);
    expect(uploadRequest).toHaveBeenCalledTimes(path === 'preflight' ? 1 : 2);
    expect(localStorage.getItem(markerKey)).toBeNull();
  });

  test(`preserves ordinary existing duplicates through the ${path} path`, async ({ api, assetId, markerKey }) => {
    storedWith(api, []);
    if (path === 'preflight') {
      duplicatePreflight(api, assetId);
    } else {
      vi.mocked(uploadRequest).mockResolvedValue({
        data: { id: assetId, status: AssetMediaStatus.Duplicate },
        status: 200,
      });
    }
    expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'duplicate' });
    expect(api.updateAsset).not.toHaveBeenCalled();
    expect(localStorage.getItem(markerKey)).toBeNull();
  });
}

test('keeps repeated metadata failures retryable without uploading again', async ({ api, assetId, markerKey }) => {
  await failMetadata(api, assetId, markerKey);
  duplicatePreflight(api, assetId);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ assetId, status: 'error' });
  expect(localStorage.getItem(markerKey)).toBe('pending');
  expect(uploadRequest).toHaveBeenCalledOnce();
  allowMetadata(api);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'duplicate' });
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
  expect(api.updateAsset.calls).toHaveLength(3);
});

test('does not reapply metadata to completed imports', async ({ api, assetId, markerKey }) => {
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'imported' });
  duplicatePreflight(api, assetId);
  await uploadTakeoutItem(item(), options);
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
  expect(api.updateAsset.calls).toHaveLength(1);
  expect(localStorage.getItem(markerKey)).toBeNull();
});

test('honors current import options when retrying metadata', async ({ api, assetId, markerKey }) => {
  await failMetadata(api, assetId, markerKey);
  duplicatePreflight(api, assetId);
  allowMetadata(api);
  await uploadTakeoutItem(item(), { ...options, importDescriptions: false, importArchived: false });
  expect(api.updateAsset).toHaveBeenCalledWith({
    params: { id: assetId },
    body: {
      latitude: 48.8566,
      longitude: 2.3522,
      dateTimeOriginal: '2021-01-01T00:00:00.000Z',
    },
  });
});

test('recovers a persisted marker from a previous page', async ({ api, assetId, markerKey }) => {
  localStorage.setItem(markerKey, 'pending');
  duplicatePreflight(api, assetId);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'duplicate' });
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
  expect(localStorage.getItem(markerKey)).toBeNull();
  expect(uploadRequest).not.toHaveBeenCalled();
});

test('retains unfinished work when a retry has no sidecar', async ({ api, assetId, markerKey }) => {
  await failMetadata(api, assetId, markerKey);
  duplicatePreflight(api, assetId);
  await uploadTakeoutItem({ ...item(), metadata: undefined }, options);
  expect(api.updateAsset.calls).toHaveLength(1);
  expect(localStorage.getItem(markerKey)).toBe('pending');
  allowMetadata(api);
  await uploadTakeoutItem(item(), options);
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
  expect(api.updateAsset.calls).toHaveLength(2);
  expect(localStorage.getItem(markerKey)).toBeNull();
});

for (const change of ['user', 'server']) {
  test(`isolates pending metadata by ${change}`, async ({ api, assetId, markerKey }) => {
    await failMetadata(api, assetId, markerKey);
    if (change === 'user') {
      authManager.setUser(factory.user());
    } else {
      setBaseUrl('https://other-server.example/api');
    }
    duplicatePreflight(api, assetId);
    await uploadTakeoutItem(item(), options);
    expect(api.updateAsset.calls).toHaveLength(1);
    expect(localStorage.getItem(markerKey)).toBe('pending');
  });
}

test('keeps same-page retries working when browser storage is blocked', async ({ api, assetId, markerKey }) => {
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
    throw new Error('Storage blocked');
  });
  api.on({ updateAsset: () => ({ status: 503, json: { message: 'Metadata unavailable' } }) });
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'error' });
  duplicatePreflight(api, assetId);
  allowMetadata(api);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'duplicate' });
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
  expect(api.updateAsset.calls).toHaveLength(2);
  expect(localStorage.getItem(markerKey)).toBeNull();
});

test('does not record metadata work before an upload succeeds', async ({ api, markerKey }) => {
  vi.mocked(uploadRequest).mockRejectedValueOnce(new Error('Upload failed'));
  expect(await uploadTakeoutItem(item(), options)).toEqual({
    assetId: '',
    status: 'error',
    error: new Error('Upload failed'),
  });
  expect(localStorage.getItem(markerKey)).toBeNull();
  expect(api.updateAsset).not.toHaveBeenCalled();
});

for (const path of ['preflight', 'upload']) {
  test(`adds the metadata when an upload's answer was lost (${path} duplicate path)`, async ({
    api,
    assetId,
    logger,
  }) => {
    storedWith(api, await loseAnswer());
    if (path === 'preflight') {
      duplicatePreflight(api, assetId);
    } else {
      api.on({ checkBulkUpload: () => ({ status: 503, json: { message: 'Busy' } }) });
      vi.mocked(uploadRequest).mockResolvedValue({
        data: { id: assetId, status: AssetMediaStatus.Duplicate },
        status: 200,
      });
    }

    expect(await uploadTakeoutItem(item(), options)).toEqual({ assetId, status: 'imported' });
    if (path === 'upload') {
      expect(logger.error).toHaveBeenCalledWith(/Error checking duplicate/);
    }
    expect(api.updateAsset).toHaveBeenCalledWith({
      params: { id: assetId },
      body: expect.objectContaining({ description: 'Trip description', latitude: 48.8566, visibility: 'archive' }),
    });

    // Finished, so importing the same photo again leaves later edits alone.
    duplicatePreflight(api, assetId);
    expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'duplicate' });
    expect(api.updateAsset.calls).toHaveLength(1);
  });
}

test('recovers a lost answer from a previous page', async ({ api, assetId }) => {
  localStorage.setItem(uploadKey(), 'upload-1');
  storedWith(api, [uploadTag('upload-1')]);
  duplicatePreflight(api, assetId);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'imported' });
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
  expect(localStorage.getItem(uploadKey())).toBeNull();
});

test('keeps a lost answer recoverable while the metadata fails or has no sidecar', async ({ api, assetId }) => {
  storedWith(api, await loseAnswer());
  duplicatePreflight(api, assetId);
  await uploadTakeoutItem({ ...item(), metadata: undefined }, options);
  expect(api.updateAsset).not.toHaveBeenCalled();

  api.on({ updateAsset: () => ({ status: 503, json: { message: 'Metadata unavailable' } }) });
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ assetId, status: 'error' });
  allowMetadata(api);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'imported' });
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
  expect(api.updateAsset.calls).toHaveLength(2);
});

test('does not claim a photo the server refused and someone uploaded later', async ({ api, assetId }) => {
  const refused = Object.assign(new Error('Quota has been exceeded!'), { statusCode: 400 });
  vi.mocked(uploadRequest).mockRejectedValueOnce(refused);
  await uploadTakeoutItem(item(), options);
  duplicatePreflight(api, assetId);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'duplicate' });
  expect(api.updateAsset).not.toHaveBeenCalled();
});

for (const other of ['no upload tag', 'the tag of another upload']) {
  test(`leaves a photo alone that arrived another way after the upload failed (${other})`, async ({ api, assetId }) => {
    await loseAnswer();
    expect(localStorage.getItem(uploadKey())).not.toBeNull();

    // The phone backs the same photo up, and its owner edits it.
    storedWith(api, other === 'no upload tag' ? [{ key: 'mobile-app', value: {} }] : [uploadTag('another')]);
    duplicatePreflight(api, assetId);
    expect(await uploadTakeoutItem(item(), options)).toEqual({ assetId, status: 'duplicate' });
    expect(api.getAssetMetadata).toHaveBeenCalledWith({ params: { id: assetId } });
    expect(api.updateAsset).not.toHaveBeenCalled();
    expect(localStorage.getItem(uploadKey())).toBeNull();
  });
}

test('keeps the upload tag for the next attempt, as the first may still arrive', async ({ api, assetId }) => {
  const first = await loseAnswer();
  expect(await loseAnswer()).toEqual(first);
  storedWith(api, first);
  duplicatePreflight(api, assetId);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'imported' });
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
});

test('tries again when the server cannot say where a photo came from', async ({ api, assetId }) => {
  const stored = await loseAnswer();
  api.on({ getAssetMetadata: () => ({ status: 503, json: { message: 'Busy' } }) });
  duplicatePreflight(api, assetId);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ assetId, status: 'error' });
  expect(api.getAssetMetadata).toHaveBeenCalledWith({ params: { id: assetId } });
  expect(api.updateAsset).not.toHaveBeenCalled();

  storedWith(api, stored);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'imported' });
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
});

test('leaves a photo alone that it may no longer read', async ({ api, assetId }) => {
  await loseAnswer();
  api.on({ getAssetMetadata: () => ({ status: 400, json: { message: 'Not found or no asset.read access' } }) });
  duplicatePreflight(api, assetId);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'duplicate' });
  expect(api.getAssetMetadata).toHaveBeenCalledWith({ params: { id: assetId } });
  expect(api.updateAsset).not.toHaveBeenCalled();
});

test('recovers a lost answer although the duplicate check failed before it', async ({ api, assetId, logger }) => {
  api.on({ checkBulkUpload: () => ({ status: 503, json: { message: 'Busy' } }) });
  storedWith(api, await loseAnswer());
  expect(logger.error).toHaveBeenCalledWith(/Error checking duplicate/);
  duplicatePreflight(api, assetId);
  expect(await uploadTakeoutItem(item(), options)).toMatchObject({ status: 'imported' });
  expect(api.updateAsset).toHaveBeenCalledWith({ params: { id: assetId }, body: expect.any(Object) });
});
