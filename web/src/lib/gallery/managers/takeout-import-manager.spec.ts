import { loadUnfinishedImport } from '#lib/gallery/import/unfinished-import.ts';
import {
  FILL_ALBUMS_EVERY,
  takeoutImportManager as manager,
} from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import type { TakeoutFile } from '#lib/utils/google-takeout-scanner.ts';
import { uploadTakeoutItem, type UploadResult } from '#lib/utils/google-takeout-uploader.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { BulkIdErrorReason } from '@immich/sdk';
import { BlobReader, BlobWriter, ZipWriter } from '@zip.js/zip.js';

vi.mock('#lib/utils/google-takeout-uploader.ts', { spy: true });

const upload = vi.mocked(uploadTakeoutItem);

const photo = (album: string, name: string): TakeoutFile[] => {
  const path = `Takeout/Google Photos/${album}/${name}`;
  const sidecar = JSON.stringify({ title: name, photoTakenTime: { timestamp: '1609459200' } });
  return [
    { path, file: new File([`${album}-${name}`], name) },
    { path: `${path}.json`, file: new File([sidecar], `${name}.json`) },
  ];
};
/** A file as a tar archive stores it. */
const tarFile = async (path: string, file: File) => {
  const header = new Uint8Array(512);
  const write = (text: string, offset: number) => header.set(new TextEncoder().encode(text), offset);
  write(path, 0);
  write(file.size.toString(8).padStart(11, '0'), 124);
  write('00000000000', 136);
  write('0', 156);
  write('ustar\u{0}00', 257);
  const sum = header.reduce((total, byte) => total + byte, 8 * 32);
  write(sum.toString(8).padStart(6, '0'), 148);
  const content = new Uint8Array(Math.ceil(file.size / 512) * 512);
  content.set(new Uint8Array(await file.arrayBuffer()));
  return new Blob([header, content]);
};
const folder = (name: string, files: TakeoutFile[]) => ({
  sources: [{ kind: 'folder' as const, name, load: () => Promise.resolve(files) }],
  unsupported: [],
});
const trip = () => folder('Takeout', [...photo('Trip', '1.jpg'), ...photo('Trip', '2.jpg'), ...photo('Trip', '3.jpg')]);

const scanned = () => vi.waitFor(() => expect(manager.isScanning).toBe(false));
const reached = (phase: typeof manager.phase) => vi.waitFor(() => expect(manager.phase).toBe(phase));
const begin = async (selection = trip()) => {
  manager.addSources(selection);
  await scanned();
  await manager.review();
  manager.start();
};

/** Uploads that finish when the test says so. */
const holdUploads = () => {
  const pending: Array<(result: UploadResult) => void> = [];
  upload.mockImplementation(() => new Promise((resolve) => void pending.push(resolve)));
  return async (result: UploadResult) => {
    await vi.waitFor(() => expect(pending.length).toBeGreaterThan(0));
    pending.shift()!(result);
  };
};

test.beforeEach(({ data }) => {
  authManager.setUser(data.user);
  authManager.setPreferences(factory.preferences());
  manager.reset();
  localStorage.clear();
  upload.mockReset();
  upload.mockImplementation((item) => Promise.resolve({ assetId: `asset-${item.name}`, status: 'imported' }));
});

test.describe('adding files', () => {
  test('reads sources as they are added and combines them', async () => {
    const [image, sidecar] = photo('Trip', '1.jpg');
    manager.addSources(folder('part 1', [image]));
    manager.addSources(folder('part 2', [sidecar]));
    expect(manager.canReview).toBe(false);
    await scanned();
    expect(manager.sources.map(({ status, mediaCount }) => [status, mediaCount])).toEqual([
      ['ready', 1],
      ['ready', 0],
    ]);
    expect(manager.result?.stats.withDate).toBe(1);

    manager.removeSource(manager.sources[1].id);
    expect(manager.result?.stats.withDate).toBe(0);
  });

  test('imports two photos that share a path and a size', async () => {
    const [image, sidecar] = photo('Trip', '1.jpg');
    const twin = { path: image.path, file: new File(['TRIP-1.JPG'], '1.jpg') };
    expect(twin.file.size).toBe(image.file.size);
    manager.addSources(folder('my export', [image, sidecar]));
    manager.addSources(folder('your export', [twin, sidecar]));
    await scanned();
    expect(manager.total).toBe(2);
    expect(manager.result?.stats.withDate).toBe(2);
    expect(manager.albums).toMatchObject([{ name: 'Trip', itemCount: 2 }]);
  });

  test('counts the same photos once when they are added in another form', async () => {
    const files = [...photo('Trip', '1.jpg'), ...photo('Trip', '2.jpg')];
    const writer = new ZipWriter(new BlobWriter());
    for (const { path, file } of files) {
      await writer.add(path, new BlobReader(file));
    }
    const zip = new File([await writer.close()], 'takeout-001.zip');
    const chunks = files.flatMap(({ path, file }) => tarFile(path, file));
    const tar = new Blob([...(await Promise.all(chunks)), new Uint8Array(1024)]);
    const tgz = await new Response(tar.stream().pipeThrough(new CompressionStream('gzip'))).blob();

    manager.addSources(folder('Takeout', files));
    manager.addSources({ sources: [{ kind: 'zip', name: zip.name, file: zip }], unsupported: [] });
    const archive = new File([tgz], 'takeout-001.tgz');
    manager.addSources({ sources: [{ kind: 'tgz', name: archive.name, file: archive }], unsupported: [] });
    await scanned();
    expect(manager.sources.map(({ status, mediaCount }) => [status, mediaCount])).toEqual([
      ['ready', 2],
      ['ready', 2],
      ['ready', 2],
    ]);
    expect(manager.total).toBe(2);
  });

  test('keeps album choices when another part is added', async () => {
    manager.addSources(folder('a', [...photo('Trip', '1.jpg'), ...photo('Photos from 2021', '1.jpg')]));
    await scanned();
    expect([...manager.selectedAlbums]).toEqual(['Trip']);
    manager.setAlbumsSelected(['Trip'], false);

    manager.addSources(folder('b', photo('Family', '1.jpg')));
    await scanned();
    expect([...manager.selectedAlbums]).toEqual(['Family']);
  });

  test('carries on past a source that cannot be read', async ({ logger }) => {
    const broken = { kind: 'zip' as const, name: 'cut-off.zip', file: new File(['not a zip'], 'cut-off.zip') };
    manager.addSources({ sources: [broken], unsupported: [] });
    manager.addSources(trip());
    await scanned();
    expect(manager.sources.map(({ status }) => status)).toEqual(['error', 'ready']);
    expect(manager.canReview).toBe(true);
    expect(logger.error).toHaveBeenCalledWith(/Failed to read "cut-off.zip"/);
  });

  test('ignores a zip that is already listed', () => {
    const file = new File(['zip'], 'takeout-001.zip');
    const selection = { sources: [{ kind: 'zip' as const, name: file.name, file }], unsupported: [] };
    manager.addSources(selection);
    manager.addSources(selection);
    expect(manager.sources).toHaveLength(1);
    manager.reset();
  });
});

test.describe('importing', () => {
  test('uploads everything, then creates the album', async ({ api }) => {
    await begin();
    await reached('done');
    expect(manager.imported).toBe(3);
    expect(manager.albumsDone).toBe(1);
    expect(manager.hasProblems).toBe(false);
    expect(api.createAlbum).toHaveBeenCalledWith({
      body: { albumName: 'Trip', assetIds: ['asset-1.jpg', 'asset-2.jpg', 'asset-3.jpg'] },
    });
    expect(loadUnfinishedImport()).toBeUndefined();
  });

  test('adds to the album of that name instead of creating a second one', async ({ api, data }) => {
    data.addAlbums(
      factory.album({ id: 'mine', albumName: 'Trip', albumUsers: factory.albumUsers({ owner: data.user }) }),
    );
    api.on({
      addAssetsToAlbum: () => ({
        json: [
          { id: 'asset-1.jpg', success: false, error: BulkIdErrorReason.Duplicate },
          { id: 'asset-2.jpg', success: true },
          { id: 'asset-3.jpg', success: true },
        ],
      }),
    });
    await begin();
    await reached('done');
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({
      params: { id: 'mine' },
      body: { ids: ['asset-1.jpg', 'asset-2.jpg', 'asset-3.jpg'] },
    });
    expect(api.createAlbum).not.toHaveBeenCalled();
    expect(manager.hasProblems).toBe(false);
  });

  test("leaves another person's album of that name alone", async ({ api, data }) => {
    data.addAlbums(
      factory.album({
        id: 'theirs',
        albumName: 'Trip',
        albumUsers: factory.albumUsers({ owner: factory.user({ id: 'someone-else' }), editors: [data.user] }),
      }),
    );
    await begin();
    await reached('done');
    expect(api.createAlbum).toHaveBeenCalled();
    expect(api.createAlbum.calls).toHaveLength(1);
    expect(api.addAssetsToAlbum).not.toHaveBeenCalled();
  });

  test('reports a failed album as failed, and retries it', async ({ api }) => {
    api.on({ createAlbum: () => ({ status: 500, json: { message: 'disk full' } }) });
    await begin();
    await reached('done');
    expect(manager.albumsDone).toBe(0);
    expect([...manager.albumFailures]).toEqual([['Trip', 'disk full']]);

    api.on({ createAlbum: () => ({ status: 201, json: factory.album({ albumName: 'Trip' }) }) });
    manager.retry();
    await vi.waitFor(() => expect(manager.albumsDone).toBe(1));
    expect(manager.hasProblems).toBe(false);
    expect(upload).toHaveBeenCalledTimes(3);
    expect(api.createAlbum).toHaveBeenCalled();
    expect(api.createAlbum.calls).toHaveLength(2);
  });

  test('retries only the photos that failed', async ({ api }) => {
    upload.mockResolvedValueOnce({ assetId: '', status: 'error', error: new Event('error') });
    await begin();
    await reached('done');
    expect([...manager.failures.values()]).toEqual(['import_error_network']);
    expect(manager.processed).toBe(3);

    manager.retry();
    await vi.waitFor(() => expect(manager.imported).toBe(3));
    await reached('done');
    expect(upload).toHaveBeenCalledTimes(4);
    expect(manager.failures.size).toBe(0);
    // The first run created the album, so the retry adds to it.
    expect(api.createAlbum).toHaveBeenCalled();
    expect(api.createAlbum.calls).toHaveLength(1);
    expect(api.addAssetsToAlbum).toHaveBeenCalled();
  });

  test('counts a photo as imported when only its metadata had to be retried', async ({ api }) => {
    upload.mockResolvedValueOnce({ assetId: 'asset-1.jpg', status: 'error', error: new Error('metadata') });
    await begin(folder('Takeout', photo('Trip', '1.jpg')));
    await reached('done');
    upload.mockResolvedValueOnce({ assetId: 'asset-1.jpg', status: 'duplicate' });
    manager.retry();
    await vi.waitFor(() => expect(manager.imported).toBe(1));
    await reached('done');
    expect(manager.duplicates).toBe(0);
    expect(api.createAlbum).toHaveBeenCalled();
    expect(api.createAlbum.calls).toHaveLength(1);
  });

  test('pauses, resumes, stops and continues', async ({ api }) => {
    const finish = holdUploads();
    await begin();
    await finish({ assetId: 'a', status: 'imported' });
    await vi.waitFor(() => expect(manager.imported).toBe(1));

    manager.pause();
    await finish({ assetId: 'b', status: 'duplicate' });
    await vi.waitFor(() => expect(manager.duplicates).toBe(1));
    expect(upload).toHaveBeenCalledTimes(2);

    manager.stop();
    await reached('stopped');
    expect(upload).toHaveBeenCalledTimes(2);
    expect(loadUnfinishedImport()).toEqual({ done: 2, total: 3 });
    expect(api.createAlbum).toHaveBeenCalledWith({ body: { albumName: 'Trip', assetIds: ['a', 'b'] } });
    expect(manager.albumsUpToDate).toBe(true);

    manager.continue();
    await finish({ assetId: 'c', status: 'imported' });
    await reached('done');
    expect(upload).toHaveBeenCalledTimes(3);
    expect(api.createAlbum.calls).toHaveLength(1);
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({ params: expect.anything(), body: { ids: ['c'] } });
    expect(manager.albumsDone).toBe(1);
  });

  test('does not carry on into the next session after logging out', async ({ api, data }) => {
    const finish = holdUploads();
    await begin();
    await vi.waitFor(() => expect(upload).toHaveBeenCalledOnce());
    eventManager.emit('AuthLogout');
    await finish({ assetId: 'a', status: 'imported' });
    await new Promise((resolve) => setTimeout(resolve, 20));

    expect(upload).toHaveBeenCalledOnce();
    expect(manager.phase).toBe('idle');
    expect(manager.imported).toBe(0);
    expect(api.createAlbum).not.toHaveBeenCalled();
    // Still offered to the user it belongs to.
    authManager.setUser(data.user);
    expect(loadUnfinishedImport()).toEqual({ done: 0, total: 3 });
  });

  test('touches no album when the list of albums cannot be loaded', async ({ api }) => {
    const finish = holdUploads();
    await begin(folder('Takeout', photo('Trip', '1.jpg')));
    api.on({ getAllAlbums: () => ({ status: 500, json: { message: 'down' } }) });
    await finish({ assetId: 'a', status: 'imported' });
    await reached('done');
    expect([...manager.albumFailures]).toEqual([['Trip', 'down']]);
    expect(api.createAlbum).not.toHaveBeenCalled();
  });

  test('waits for the list of albums, which shows the shared ones', async ({ api }) => {
    manager.addSources(trip());
    await scanned();
    const review = manager.review();
    expect(manager.stage).toBe('review');
    expect(manager.canStart).toBe(false);
    manager.start();
    expect(manager.stage).toBe('review');
    expect(upload).not.toHaveBeenCalled();

    await review;
    manager.start();
    await reached('done');
    expect(manager.imported).toBe(3);
    expect(api.createAlbum).toHaveBeenCalled();
  });

  test('does not start without the list of albums, unless none is selected', async ({ api, logger }) => {
    api.on({ getAllAlbums: () => ({ status: 500, json: { message: 'down' } }) });
    await begin();
    expect(logger.error).toHaveBeenCalledWith(/Failed to load albums/);
    expect(manager.existingAlbumsStatus).toBe('failed');
    expect(manager.stage).toBe('review');

    manager.setAlbumsSelected(['Trip'], false);
    manager.start();
    await reached('done');
    expect(manager.imported).toBe(3);
    expect(manager.hasProblems).toBe(false);
    expect(api.createAlbum).not.toHaveBeenCalled();
  });

  test('counts photos in the trash on their own', async ({ api }) => {
    upload.mockResolvedValueOnce({ assetId: 'asset-1.jpg', status: 'duplicate', isTrashed: true });
    upload.mockResolvedValueOnce({ assetId: 'asset-2.jpg', status: 'duplicate' });
    await begin();
    await reached('done');
    expect([manager.imported, manager.duplicates, manager.trashed]).toEqual([1, 1, 1]);
    expect(manager.processed).toBe(3);
    expect(api.createAlbum).toHaveBeenCalled();
  });
});

test.describe('filling albums before the end', () => {
  const name = (index: number) => `${index}.jpg`;
  const many = (count: number) =>
    folder('Takeout', Array.from({ length: count }, (_, index) => photo('Trip', name(index))).flat());
  const ids = (from: number, to: number) =>
    Array.from({ length: to - from }, (_, index) => `asset-${name(from + index)}`);

  test('fills them at every checkpoint with only what is new', async ({ api }) => {
    const total = FILL_ALBUMS_EVERY * 2 + 1;
    await begin(many(total));
    await reached('done');
    expect(api.createAlbum).toHaveBeenCalledWith({
      body: { albumName: 'Trip', assetIds: ids(0, FILL_ALBUMS_EVERY) },
    });
    expect(api.createAlbum.calls).toHaveLength(1);
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({
      params: expect.anything(),
      body: { ids: ids(FILL_ALBUMS_EVERY, FILL_ALBUMS_EVERY * 2) },
    });
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({
      params: expect.anything(),
      body: { ids: ids(FILL_ALBUMS_EVERY * 2, total) },
    });
    expect(api.addAssetsToAlbum.calls).toHaveLength(2);
    expect(manager.albumsDone).toBe(1);
    expect(manager.hasProblems).toBe(false);
  });

  test('gives all photos to an album that took the place of the one filled before', async ({ api, data }) => {
    const finish = holdUploads();
    await begin();
    await finish({ assetId: 'a', status: 'imported' });
    await vi.waitFor(() => expect(manager.imported).toBe(1));
    manager.stop();
    await finish({ assetId: 'b', status: 'imported' });
    await reached('stopped');
    expect(api.createAlbum).toHaveBeenCalledWith({ body: { albumName: 'Trip', assetIds: ['a', 'b'] } });

    data.deleteAlbum(data.albumList().find(({ albumName }) => albumName === 'Trip')!.id);
    const other = factory.album({ albumName: 'Trip' });
    data.addAlbums(other);
    manager.continue();
    await finish({ assetId: 'c', status: 'imported' });
    await reached('done');
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({
      params: expect.objectContaining({ id: other.id }),
      body: { ids: ['a', 'b', 'c'] },
    });
    expect(api.createAlbum.calls).toHaveLength(1);
  });

  test('makes an album again that was deleted after its last photo', async ({ api, data }) => {
    const finish = holdUploads();
    await begin(
      folder('Takeout', [...photo('Trip', '1.jpg'), ...photo('Family', '2.jpg'), ...photo('Family', '3.jpg')]),
    );
    await finish({ assetId: 'a', status: 'imported' });
    await vi.waitFor(() => expect(manager.imported).toBe(1));
    manager.stop();
    await finish({ assetId: 'b', status: 'imported' });
    await reached('stopped');
    expect(api.createAlbum.calls).toHaveLength(2);

    data.deleteAlbum(data.albumList().find(({ albumName }) => albumName === 'Trip')!.id);
    manager.continue();
    await finish({ assetId: 'c', status: 'imported' });
    await reached('done');
    expect(api.createAlbum).toHaveBeenCalledWith({ body: { albumName: 'Trip', assetIds: ['a'] } });
    expect(api.createAlbum).toHaveBeenCalledWith({ body: { albumName: 'Family', assetIds: ['b'] } });
    expect(api.createAlbum.calls).toHaveLength(3);
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({ params: expect.anything(), body: { ids: ['c'] } });
    expect(manager.albumsDone).toBe(2);
  });

  test('adds a retried photo to the album that has the others', async ({ api }) => {
    upload.mockResolvedValueOnce({ assetId: '', status: 'error', error: new Error('damaged') });
    await begin();
    await reached('done');
    expect(api.createAlbum).toHaveBeenCalledWith({
      body: { albumName: 'Trip', assetIds: ['asset-2.jpg', 'asset-3.jpg'] },
    });
    manager.retry();
    await vi.waitFor(() => expect(manager.imported).toBe(3));
    await reached('done');
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({
      params: expect.anything(),
      body: { ids: ['asset-1.jpg'] },
    });
    expect(api.createAlbum.calls).toHaveLength(1);
  });

  test('forgets an album request that is answered after logging out', async ({ api, data }) => {
    let answer = () => {};
    const answered = new Promise<void>((resolve) => (answer = resolve));
    const made = factory.album({ albumName: 'Trip' });
    api.on({
      createAlbum: async () => {
        await answered;
        return { status: 201, json: made };
      },
    });
    await begin();
    await vi.waitFor(() => expect(api.createAlbum.calls).toHaveLength(1));
    eventManager.emit('AuthLogout');
    answer();
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(manager.phase).toBe('idle');
    expect(manager.albumsDone).toBe(0);

    // The same album and photos once more: nothing of the import before counts as done.
    data.addAlbums(made);
    authManager.setUser(data.user);
    authManager.setPreferences(factory.preferences());
    await begin();
    await reached('done');
    expect(api.createAlbum).toHaveBeenCalled();
    expect(api.addAssetsToAlbum.calls).toHaveLength(1);
    expect(api.addAssetsToAlbum).toHaveBeenCalledWith({
      params: expect.objectContaining({ id: made.id }),
      body: { ids: ['asset-1.jpg', 'asset-2.jpg', 'asset-3.jpg'] },
    });
  });

  test('shows no album failure that arrives after logging out', async ({ api }) => {
    let answer = () => {};
    const answered = new Promise<void>((resolve) => (answer = resolve));
    await begin();
    api.on({
      createAlbum: async () => {
        await answered;
        return { status: 500, json: { message: 'busy' } };
      },
    });
    await vi.waitFor(() => expect(api.createAlbum.calls).toHaveLength(1));
    eventManager.emit('AuthLogout');
    answer();
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(api.createAlbum).toHaveBeenCalled();
    expect(manager.albumFailures.size).toBe(0);
  });

  test('makes up for a failed checkpoint without reporting it', async ({ api }) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    let calls = 0;
    api.on({
      createAlbum: () =>
        ++calls === 1
          ? { status: 500, json: { message: 'busy' } }
          : { status: 201, json: factory.album({ albumName: 'Trip' }) },
    });
    await begin(many(FILL_ALBUMS_EVERY + 1));
    await reached('done');
    expect(warn).toHaveBeenCalledWith(expect.stringContaining('Could not fill the album "Trip"'), expect.anything());
    // The checkpoint that failed, and then all photos at the end.
    expect(api.createAlbum).toHaveBeenCalledWith({
      body: { albumName: 'Trip', assetIds: ids(0, FILL_ALBUMS_EVERY) },
    });
    expect(api.createAlbum).toHaveBeenCalledWith({
      body: { albumName: 'Trip', assetIds: ids(0, FILL_ALBUMS_EVERY + 1) },
    });
    expect(manager.hasProblems).toBe(false);
    warn.mockRestore();
  });

  test('creates no album after a stop when the list of albums cannot be loaded', async ({ api }) => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    const finish = holdUploads();
    await begin();
    api.on({ getAllAlbums: () => ({ status: 500, json: { message: 'down' } }) });
    manager.stop();
    await finish({ assetId: 'a', status: 'imported' });
    await reached('stopped');
    expect(warn).toHaveBeenCalledWith(expect.stringContaining('Could not load the albums'), expect.anything());
    expect(api.createAlbum).not.toHaveBeenCalled();
    expect(manager.albumsUpToDate).toBe(false);
    expect(manager.hasProblems).toBe(false);
    warn.mockRestore();
  });
});
