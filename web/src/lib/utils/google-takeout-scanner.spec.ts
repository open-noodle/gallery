import {
  combineTakeoutSources,
  indexTakeoutFiles,
  indexTakeoutZip,
  releaseTakeoutZips,
  type IndexProgress,
  type ScanResult,
  type TakeoutSourceIndex,
} from '#lib/utils/google-takeout-scanner.ts';
import * as zip from '@zip.js/zip.js';

// Browser mode cannot swap a module that is already loaded (`vi.doMock` + `vi.resetModules` do nothing there),
// so zip.js is spied from the start: real behaviour by default, overridden per test.
vi.mock(import('@zip.js/zip.js'), { spy: true });

/**
Helper to create a zip blob in memory using zip.js.
Each entry is { path: string, content: string }.
*/
async function createZipBlob(entries: { path: string; content: string }[]): Promise<Blob> {
  const { BlobWriter, ZipWriter, TextReader } = await import('@zip.js/zip.js');
  const blobWriter = new BlobWriter('application/zip');
  const zipWriter = new ZipWriter(blobWriter);

  for (const entry of entries) {
    await zipWriter.add(entry.path, new TextReader(entry.content));
  }

  await zipWriter.close();
  return blobWriter.getData();
}

function makeSidecar(overrides: Record<string, unknown> = {}): string {
  return JSON.stringify({
    title: 'IMG_001.jpg',
    photoTakenTime: { timestamp: '1609459200' },
    geoData: { latitude: 48.8566, longitude: 2.3522 },
    favorited: true,
    archived: false,
    ...overrides,
  });
}

function blobToFile(blob: Blob, name: string): File {
  return new File([blob], name, { type: 'application/zip' });
}

/** What the import manager does with a selection: index each source, then combine them. */
async function scanTakeoutFiles({ files, signal }: { files: File[]; signal?: AbortSignal }): Promise<ScanResult> {
  const sources: TakeoutSourceIndex[] = [];
  const loose: File[] = [];
  for (const file of files) {
    if (file.name.endsWith('.zip')) {
      sources.push(await indexTakeoutZip(file, { signal }));
    } else {
      loose.push(file);
    }
  }
  if (loose.length > 0) {
    const takeoutFiles = loose.map((file) => ({ file, path: file.webkitRelativePath || file.name }));
    sources.push(await indexTakeoutFiles(takeoutFiles, { signal }));
  }
  return combineTakeoutSources(sources);
}

describe('scanTakeoutFiles', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    releaseTakeoutZips();
  });

  it('should scan a zip and expose media bytes lazily with metadata', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Photos/Trip/IMG_001.jpg', content: 'fake-image-data' },
      { path: 'Takeout/Google Photos/Trip/IMG_001.jpg.json', content: makeSidecar() },
    ]);

    const result: ScanResult = await scanTakeoutFiles({
      files: [blobToFile(zipBlob, 'takeout-001.zip')],
    });

    expect(result.items).toHaveLength(1);
    expect(result.items[0].path).toBe('Takeout/Google Photos/Trip/IMG_001.jpg');
    expect(result.items[0].name).toBe('IMG_001.jpg');
    expect(result.items[0].size).toBe('fake-image-data'.length);
    expect(result.items[0].lastModified).toBeGreaterThan(0);

    const file = await result.items[0].getFile();
    expect(file.name).toBe('IMG_001.jpg');
    expect(file.size).toBe('fake-image-data'.length);
    expect(await file.text()).toBe('fake-image-data');

    const secondFile = await result.items[0].getFile();
    expect(secondFile).not.toBe(file);
    expect(secondFile.name).toBe('IMG_001.jpg');
    expect(await secondFile.text()).toBe('fake-image-data');

    expect(result.items[0].metadata).toBeDefined();
    expect(result.items[0].metadata!.title).toBe('IMG_001.jpg');
    expect(result.items[0].metadata!.latitude).toBe(48.8566);
    expect(result.items[0].metadata!.isFavorite).toBe(true);
    expect(result.stats.totalMedia).toBe(1);
    expect(result.stats.withLocation).toBe(1);
    expect(result.stats.withDate).toBe(1);
    expect(result.stats.favorites).toBe(1);
    expect(result.stats.archived).toBe(0);
  });

  it('does not extract media entries while scanning a zip', async () => {
    const mediaArrayBuffer = vi.fn(() => Promise.resolve(new TextEncoder().encode('media-bytes').buffer));
    const sidecarArrayBuffer = vi.fn(() => Promise.resolve(new TextEncoder().encode(makeSidecar()).buffer));
    const close = vi.fn(() => Promise.resolve(undefined));
    const blobReader = vi.fn(function BlobReader() {});
    const configure = vi.fn();
    const zipReader = vi.fn(function ZipReader() {
      return {
        close,
        getEntries: vi.fn(() =>
          Promise.resolve([
            {
              filename: 'Takeout/Google Photos/Trip/IMG_001.jpg',
              directory: false,
              uncompressedSize: 'media-bytes'.length,
              lastModDate: new Date('2021-01-01T00:00:00.000Z'),
              arrayBuffer: mediaArrayBuffer,
            },
            {
              filename: 'Takeout/Google Photos/Trip/IMG_001.jpg.json',
              directory: false,
              uncompressedSize: 10,
              lastModDate: new Date('2021-01-01T00:00:00.000Z'),
              arrayBuffer: sidecarArrayBuffer,
            },
          ]),
        ),
      };
    });

    vi.mocked(zip.BlobReader).mockImplementation(blobReader as never);
    vi.mocked(zip.configure).mockImplementation(configure);
    vi.mocked(zip.ZipReader).mockImplementation(zipReader as never);

    try {
      const result = await scanTakeoutFiles({
        files: [new File(['zip-placeholder'], 'takeout.zip', { type: 'application/zip' })],
      });

      expect(sidecarArrayBuffer).toHaveBeenCalledOnce();
      expect(mediaArrayBuffer).not.toHaveBeenCalled();
      expect(close).toHaveBeenCalledOnce();
      expect(configure).toHaveBeenCalledWith({ useWebWorkers: true });
      expect(blobReader).toHaveBeenCalledOnce();
      expect(zipReader).toHaveBeenCalledOnce();

      const file = await result.items[0].getFile();
      expect(mediaArrayBuffer).toHaveBeenCalledOnce();
      expect(await file.text()).toBe('media-bytes');
      expect(blobReader).toHaveBeenCalledTimes(2);
      expect(zipReader).toHaveBeenCalledTimes(2);
      // Kept open: later photos are read through the same file table.
      expect(close).toHaveBeenCalledOnce();
    } finally {
      vi.mocked(zip.BlobReader).mockReset();
      vi.mocked(zip.configure).mockReset();
      vi.mocked(zip.ZipReader).mockReset();
    }
  });

  it('should report progress via callback', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Photos/Album/IMG_001.jpg', content: 'fake-image-data' },
      { path: 'Takeout/Google Photos/Album/IMG_001.jpg.json', content: makeSidecar() },
    ]);

    const updates: IndexProgress[] = [];
    await indexTakeoutZip(blobToFile(zipBlob, 'takeout-001.zip'), {
      onProgress: (progress) => void updates.push(progress),
    });

    expect(updates).toEqual([
      { done: 1, total: 2, mediaCount: 1 },
      { done: 2, total: 2, mediaCount: 1 },
    ]);
  });

  it('should handle items without sidecar', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Photos/Trip/IMG_002.jpg', content: 'fake-image-data' },
    ]);

    const result = await scanTakeoutFiles({
      files: [blobToFile(zipBlob, 'takeout-001.zip')],
    });

    expect(result.items).toHaveLength(1);
    expect(result.items[0].path).toBe('Takeout/Google Photos/Trip/IMG_002.jpg');
    expect(result.items[0].name).toBe('IMG_002.jpg');
    expect(await result.items[0].getFile()).toBeInstanceOf(File);
    expect(result.items[0].metadata).toBeUndefined();
    expect(result.stats.withLocation).toBe(0);
    expect(result.stats.withDate).toBe(0);
  });

  it('should merge results from multiple zips', async () => {
    const zip1 = await createZipBlob([
      { path: 'Takeout/Google Photos/Trip/IMG_001.jpg', content: 'fake-image-1' },
      { path: 'Takeout/Google Photos/Trip/IMG_001.jpg.json', content: makeSidecar({ title: 'IMG_001.jpg' }) },
    ]);
    const zip2 = await createZipBlob([
      { path: 'Takeout/Google Photos/Trip/IMG_002.jpg', content: 'fake-image-2' },
      {
        path: 'Takeout/Google Photos/Trip/IMG_002.jpg.json',
        content: makeSidecar({ title: 'IMG_002.jpg', photoTakenTime: { timestamp: '1609545600' } }),
      },
    ]);

    const result = await scanTakeoutFiles({
      files: [blobToFile(zip1, 'takeout-001.zip'), blobToFile(zip2, 'takeout-002.zip')],
    });

    expect(result.items).toHaveLength(2);
    expect(result.stats.totalMedia).toBe(2);
    expect(result.stats.withLocation).toBe(2);
    expect(result.albums).toHaveLength(1);
    expect(result.albums[0].name).toBe('Trip');
    expect(result.albums[0].itemCount).toBe(2);
  });

  it('should skip non-media files', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Photos/Trip/IMG_001.jpg', content: 'fake-image' },
      { path: 'Takeout/Google Photos/Trip/IMG_001.jpg.json', content: makeSidecar() },
      { path: 'Takeout/Google Photos/Trip/metadata.json', content: '{"some":"metadata"}' },
      { path: 'Takeout/Google Photos/Trip/print-subscriptions.json', content: '{}' },
      { path: 'Takeout/Google Photos/Trip/shared_album_comments.json', content: '{}' },
      { path: 'Takeout/Google Photos/Trip/user-generated-memory-titles.json', content: '{}' },
    ]);

    const result = await scanTakeoutFiles({
      files: [blobToFile(zipBlob, 'takeout-001.zip')],
    });

    // Only IMG_001.jpg should be a media item — all the standalone JSON files are skipped
    expect(result.items).toHaveLength(1);
    expect(result.items[0].path).toBe('Takeout/Google Photos/Trip/IMG_001.jpg');
  });

  it('should handle zip with many interleaved sidecars and media files', async () => {
    const entries: { path: string; content: string }[] = [];
    for (let i = 1; i <= 20; i++) {
      const name = `IMG_${String(i).padStart(3, '0')}.jpg`;
      const album = i <= 10 ? 'Album1' : 'Album2';
      entries.push(
        {
          path: `Takeout/Google Photos/${album}/${name}.json`,
          content: makeSidecar({
            title: name,
            photoTakenTime: { timestamp: String(1_609_459_200 + i * 86_400) },
            geoData: { latitude: 48 + i * 0.01, longitude: 2 + i * 0.01 },
          }),
        },
        {
          path: `Takeout/Google Photos/${album}/${name}`,
          content: `fake-image-data-${i}`,
        },
      );
    }

    const zipBlob = await createZipBlob(entries);
    const result = await scanTakeoutFiles({
      files: [blobToFile(zipBlob, 'takeout-large.zip')],
    });

    expect(result.items).toHaveLength(20);
    expect(result.stats.totalMedia).toBe(20);
    expect(result.stats.withLocation).toBe(20);
    expect(result.stats.withDate).toBe(20);
    expect(result.albums).toHaveLength(2);
    for (const item of result.items) {
      expect(item.metadata).toBeDefined();
      expect(item.metadata!.latitude).toBeDefined();
      expect(item.metadata!.dateTaken).toBeDefined();
    }
  });

  it('should support abort signal', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Photos/Trip/IMG_001.jpg', content: 'fake-image' },
      { path: 'Takeout/Google Photos/Trip/IMG_001.jpg.json', content: makeSidecar() },
    ]);

    const controller = new AbortController();
    // Abort immediately
    controller.abort();

    await expect(
      scanTakeoutFiles({
        files: [blobToFile(zipBlob, 'takeout-001.zip')],
        signal: controller.signal,
      }),
    ).rejects.toThrow();
  });
});

// eslint-disable-next-line unicorn/prefer-default-parameters
function createFileWithPath(content: string, name: string, relativePath: string, type?: string): File {
  const file = new File([content], name, { type: type ?? 'application/octet-stream' });
  Object.defineProperty(file, 'webkitRelativePath', { value: relativePath });
  return file;
}

describe('scanTakeoutFiles — folder support', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    releaseTakeoutZips();
  });

  it('should scan folder files with webkitRelativePath', async () => {
    const files = [
      createFileWithPath('fake-image', 'IMG_001.jpg', 'Takeout/Google Photos/Trip/IMG_001.jpg', 'image/jpeg'),
      createFileWithPath(
        makeSidecar(),
        'IMG_001.jpg.json',
        'Takeout/Google Photos/Trip/IMG_001.jpg.json',
        'application/json',
      ),
    ];

    const result: ScanResult = await scanTakeoutFiles({ files });

    expect(result.items).toHaveLength(1);
    expect(result.items[0].path).toBe('Takeout/Google Photos/Trip/IMG_001.jpg');
    expect(result.items[0].name).toBe('IMG_001.jpg');
    expect(result.items[0].size).toBe('fake-image'.length);
    expect(result.items[0].lastModified).toBeGreaterThan(0);
    expect(await result.items[0].getFile()).toBe(files[0]);
    expect(result.items[0].metadata).toBeDefined();
    expect(result.items[0].metadata!.title).toBe('IMG_001.jpg');
    expect(result.items[0].metadata!.latitude).toBe(48.8566);
    expect(result.stats.totalMedia).toBe(1);
    expect(result.stats.withLocation).toBe(1);
  });

  it('should match JSON sidecars from the same folder', async () => {
    const files = [
      createFileWithPath('fake-image-1', 'IMG_001.jpg', 'Takeout/Google Photos/Trip/IMG_001.jpg', 'image/jpeg'),
      createFileWithPath(
        makeSidecar({ title: 'IMG_001.jpg', favorited: true }),
        'IMG_001.jpg.json',
        'Takeout/Google Photos/Trip/IMG_001.jpg.json',
        'application/json',
      ),
      createFileWithPath('fake-image-2', 'IMG_002.jpg', 'Takeout/Google Photos/Trip/IMG_002.jpg', 'image/jpeg'),
      // No sidecar for IMG_002
    ];

    const result = await scanTakeoutFiles({ files });

    expect(result.items).toHaveLength(2);
    const itemWithMeta = result.items.find((i) => i.metadata);
    const itemWithout = result.items.find((i) => !i.metadata);
    expect(itemWithMeta).toBeDefined();
    expect(itemWithMeta!.metadata!.isFavorite).toBe(true);
    expect(itemWithout).toBeDefined();
    expect(itemWithout!.name).toBe('IMG_002.jpg');
    expect(await itemWithout!.getFile()).toBe(files[2]);
  });

  it('should detect albums from folder hierarchy', async () => {
    const files = [
      createFileWithPath('img-1', 'IMG_001.jpg', 'Takeout/Google Photos/Trip/IMG_001.jpg', 'image/jpeg'),
      createFileWithPath(makeSidecar(), 'IMG_001.jpg.json', 'Takeout/Google Photos/Trip/IMG_001.jpg.json'),
      createFileWithPath('img-2', 'IMG_002.jpg', 'Takeout/Google Photos/Vacation/IMG_002.jpg', 'image/jpeg'),
      createFileWithPath(
        makeSidecar({ title: 'IMG_002.jpg' }),
        'IMG_002.jpg.json',
        'Takeout/Google Photos/Vacation/IMG_002.jpg.json',
      ),
    ];

    const result = await scanTakeoutFiles({ files });

    expect(result.albums).toHaveLength(2);
    const albumNames = result.albums.map((a) => a.name).sort();
    expect(albumNames).toEqual(['Trip', 'Vacation']);
  });

  it('should handle mix of zip and folder files', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Photos/ZipAlbum/IMG_ZIP.jpg', content: 'zip-image' },
      { path: 'Takeout/Google Photos/ZipAlbum/IMG_ZIP.jpg.json', content: makeSidecar({ title: 'IMG_ZIP.jpg' }) },
    ]);
    const zipFile = blobToFile(zipBlob, 'takeout-001.zip');

    const folderFile = createFileWithPath(
      'folder-image',
      'IMG_FOLDER.jpg',
      'Takeout/Google Photos/FolderAlbum/IMG_FOLDER.jpg',
      'image/jpeg',
    );

    const result = await scanTakeoutFiles({ files: [zipFile, folderFile] });

    expect(result.items).toHaveLength(2);
    expect(result.albums.map((a) => a.name).sort()).toEqual(['FolderAlbum', 'ZipAlbum']);
  });
});

describe('localized Google Photos root (Gap #1)', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    releaseTakeoutZips();
  });

  it('detects albums under German "Google Fotos" folder', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Fotos/Chengdu City 2009/IMG_001.jpg', content: 'fake-image-data' },
      { path: 'Takeout/Google Fotos/Chengdu City 2009/IMG_001.jpg.json', content: makeSidecar() },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.items).toHaveLength(1);
    expect(result.items[0].albumName).toBe('Chengdu City 2009');
    expect(result.albums).toHaveLength(1);
    expect(result.albums[0].name).toBe('Chengdu City 2009');
  });

  it('detects albums under Japanese "Google フォト" folder', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google フォト/旅行/IMG_001.jpg', content: 'fake-image-data' },
      { path: 'Takeout/Google フォト/旅行/IMG_001.jpg.json', content: makeSidecar() },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.items[0].albumName).toBe('旅行');
    expect(result.albums[0].name).toBe('旅行');
  });

  it('handles mixed locales in a single zip', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Photos/English Album/IMG_001.jpg', content: 'fake' },
      { path: 'Takeout/Google Photos/English Album/IMG_001.jpg.json', content: makeSidecar() },
      { path: 'Takeout/Google Fotos/Deutsches Album/IMG_002.jpg', content: 'fake' },
      { path: 'Takeout/Google Fotos/Deutsches Album/IMG_002.jpg.json', content: makeSidecar() },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.items).toHaveLength(2);
    expect(result.albums.map((a) => a.name).sort()).toEqual(['Deutsches Album', 'English Album']);
  });

  it('does NOT hallucinate albums from non-Photos Takeout services', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Fotos/Album/IMG_001.jpg', content: 'fake' },
      { path: 'Takeout/Google Fotos/Album/IMG_001.jpg.json', content: makeSidecar() },
      { path: 'Takeout/YouTube/playlists/playlist.json', content: '{"kind":"playlist","items":[]}' },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.albums).toHaveLength(1);
    expect(result.albums[0].name).toBe('Album');
    expect(result.items.every((item) => item.albumName !== 'playlists')).toBe(true);
  });

  it('detects auto-generated "Photos from YYYY" album under a localized root', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Fotos/Photos from 2023/IMG_001.jpg', content: 'fake' },
      { path: 'Takeout/Google Fotos/Photos from 2023/IMG_001.jpg.json', content: makeSidecar() },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.albums).toHaveLength(1);
    expect(result.albums[0].name).toBe('Photos from 2023');
    expect(result.albums[0].isAutoGenerated).toBe(true);
  });

  it('yields zero albums for a Takeout with no valid photo sidecars', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Drive/document.pdf.json', content: '{"kind":"drive#file"}' },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.items).toHaveLength(0);
    expect(result.albums).toHaveLength(0);
  });

  it('works via the scanFolderFiles (drag-and-drop) path with a localized folder', async () => {
    const result = await scanTakeoutFiles({
      files: [
        createFileWithPath('fake-image-bytes', 'IMG_001.jpg', 'Takeout/Google Fotos/Sommer/IMG_001.jpg', 'image/jpeg'),
        createFileWithPath(
          makeSidecar(),
          'IMG_001.jpg.json',
          'Takeout/Google Fotos/Sommer/IMG_001.jpg.json',
          'application/json',
        ),
      ],
    });

    expect(result.items).toHaveLength(1);
    expect(result.items[0].path).toBe('Takeout/Google Fotos/Sommer/IMG_001.jpg');
    expect(result.items[0].albumName).toBe('Sommer');
    expect(result.items[0].metadata).toBeDefined();
    expect(result.albums.map((a) => a.name)).toEqual(['Sommer']);
  });
});

describe('sidecar matching edge cases end-to-end', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    releaseTakeoutZips();
  });

  it('Gap #3: one sidecar binds to both original and -edited variant', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Fotos/Album/IMAG.JPG', content: 'original-bytes' },
      { path: 'Takeout/Google Fotos/Album/IMAG-edited.JPG', content: 'edited-bytes' },
      { path: 'Takeout/Google Fotos/Album/IMAG.JPG.supplemental-metadata.json', content: makeSidecar() },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.items).toHaveLength(2);
    const withMetadata = result.items.filter((i) => i.metadata !== undefined);
    expect(withMetadata).toHaveLength(2);
    expect(withMetadata.every((i) => i.metadata!.latitude === 48.8566)).toBe(true);
  });

  it('Gap #4: sidecar missing media extension still matches via matchForgottenDuplicates', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Fotos/Album/Peanut Butter Balls.jpg', content: 'fake' },
      { path: 'Takeout/Google Fotos/Album/Peanut Butter Balls.supplemental-metadata.json', content: makeSidecar() },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.items).toHaveLength(1);
    expect(result.items[0].metadata).toBeDefined();
    expect(result.items[0].metadata!.latitude).toBe(48.8566);
  });

  it('Gap #3: German -bearbeitet variant binds to the same sidecar (scanner level)', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Fotos/Album/IMAG.JPG', content: 'original-bytes' },
      { path: 'Takeout/Google Fotos/Album/IMAG-bearbeitet.JPG', content: 'edited-bytes' },
      { path: 'Takeout/Google Fotos/Album/IMAG.JPG.supplemental-metadata.json', content: makeSidecar() },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.items).toHaveLength(2);
    expect(result.items.filter((i) => i.metadata !== undefined)).toHaveLength(2);
  });

  it('Gap #3: edited-only variant still receives metadata from the shared sidecar', async () => {
    const zipBlob = await createZipBlob([
      { path: 'Takeout/Google Fotos/Album/IMAG0061-edited.JPG', content: 'edited-bytes' },
      { path: 'Takeout/Google Fotos/Album/IMAG0061.JPG.supplemental-metadata.json', content: makeSidecar() },
    ]);

    const result = await scanTakeoutFiles({ files: [blobToFile(zipBlob, 'takeout.zip')] });

    expect(result.items).toHaveLength(1);
    expect(result.items[0].path).toBe('Takeout/Google Fotos/Album/IMAG0061-edited.JPG');
    expect(result.items[0].metadata).toBeDefined();
    expect(result.items[0].metadata!.latitude).toBe(48.8566);
  });
});

describe('sidecars and media split across sources', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    releaseTakeoutZips();
  });

  const photoZip = () =>
    createZipBlob([{ path: 'Takeout/Google Photos/Trip/IMG_001.jpg', content: 'photo' }]).then((blob) =>
      blobToFile(blob, 'takeout-001.zip'),
    );
  const sidecarZip = () =>
    createZipBlob([{ path: 'Takeout/Google Photos/Trip/IMG_001.jpg.json', content: makeSidecar() }]).then((blob) =>
      blobToFile(blob, 'takeout-002.zip'),
    );

  it.each([
    ['photo first', async () => [await photoZip(), await sidecarZip()]],
    ['sidecar first', async () => [await sidecarZip(), await photoZip()]],
  ])('matches a photo and sidecar in different zips (%s)', async (_label, getFiles) => {
    const result = await scanTakeoutFiles({ files: await getFiles() });

    expect(result.items).toHaveLength(1);
    expect(result.items[0].metadata?.latitude).toBe(48.8566);
    expect(result.stats).toMatchObject({ totalMedia: 1, withLocation: 1, withDate: 1, favorites: 1 });
    expect(result.albums.map((a) => a.name)).toEqual(['Trip']);
  });

  it('counts metadata stats once for a cross-zip match', async () => {
    const result = await scanTakeoutFiles({ files: [await photoZip(), await sidecarZip()] });

    expect(result.stats.withDate).toBe(1);
    expect(result.stats.favorites).toBe(1);
  });

  it('matches a sidecar in a zip with a photo in a dropped folder', async () => {
    const folderPhoto = createFileWithPath(
      'photo',
      'IMG_001.jpg',
      'Takeout/Google Photos/Trip/IMG_001.jpg',
      'image/jpeg',
    );

    const result = await scanTakeoutFiles({ files: [await sidecarZip(), folderPhoto] });

    expect(result.items).toHaveLength(1);
    expect(result.items[0].metadata?.latitude).toBe(48.8566);
    expect(result.stats.withLocation).toBe(1);
  });

  it('leaves a photo without metadata when no source holds its sidecar', async () => {
    const result = await scanTakeoutFiles({ files: [await photoZip()] });

    expect(result.items[0].metadata).toBeUndefined();
    expect(result.stats.withDate).toBe(0);
  });

  it('does not retain a matched sidecar for an -edited variant in a later zip', async () => {
    const first = blobToFile(
      await createZipBlob([
        { path: 'Takeout/Google Photos/Trip/IMAG.JPG', content: 'original' },
        { path: 'Takeout/Google Photos/Trip/IMAG.JPG.supplemental-metadata.json', content: makeSidecar() },
      ]),
      'takeout-001.zip',
    );
    const second = blobToFile(
      await createZipBlob([{ path: 'Takeout/Google Photos/Trip/IMAG-edited.JPG', content: 'edited' }]),
      'takeout-002.zip',
    );

    const result = await scanTakeoutFiles({ files: [first, second] });

    // The matched sidecar is not retained, so a later variant stays without metadata.
    expect(result.items.find((i) => i.name === 'IMAG.JPG')?.metadata).toBeDefined();
    expect(result.items.find((i) => i.name === 'IMAG-edited.JPG')?.metadata).toBeUndefined();
  });
});

describe('combining indexed sources', () => {
  const media = (path: string, size = 5, crc32?: number) => ({
    path,
    crc32,
    name: path.split('/').at(-1)!,
    size,
    lastModified: 0,
    getFile: () => Promise.resolve(new File([], 'x')),
  });
  const photo: TakeoutSourceIndex = { media: [media('Takeout/Google Photos/Trip/IMG_001.jpg', 5, 1)], sidecars: [] };
  const sidecar: TakeoutSourceIndex = {
    media: [],
    sidecars: [
      {
        path: 'Takeout/Google Photos/Trip/IMG_001.jpg.json',
        metadata: {
          title: 'IMG_001.jpg',
          description: undefined,
          dateTaken: new Date('2021-01-01T00:00:00.000Z'),
          latitude: undefined,
          longitude: undefined,
          isFavorite: false,
          isArchived: false,
        },
      },
    ],
  };

  it('can be repeated after a source is removed', () => {
    expect(combineTakeoutSources([photo, sidecar]).stats.withDate).toBe(1);
    // The first run must not have written its match into the shared index.
    expect(combineTakeoutSources([photo]).stats.withDate).toBe(0);
    expect(combineTakeoutSources([photo, sidecar]).stats.withDate).toBe(1);
  });

  it('counts a part that was added twice once', () => {
    expect(combineTakeoutSources([photo, photo, sidecar]).items).toHaveLength(1);
  });

  it('keeps two different files that share a path', () => {
    const other: TakeoutSourceIndex = { media: [media(photo.media[0].path, 9)], sidecars: [] };
    expect(combineTakeoutSources([photo, other]).items).toHaveLength(2);
  });

  it.each([
    ['their contents differ', 2],
    ['their contents could not be compared', undefined],
  ])('keeps two photos of the same path and size when %s', (_label, crc32) => {
    const other: TakeoutSourceIndex = { media: [media(photo.media[0].path, 5, crc32)], sidecars: [] };
    const { items, stats, albums } = combineTakeoutSources([photo, other]);
    expect(items).toHaveLength(2);
    expect(stats.totalMedia).toBe(2);
    expect(albums).toEqual([]);
  });

  describe('with a photo of another account at the same path', () => {
    const { path } = photo.media[0];
    const sidecarOf = (title: string) => ({
      path: `${path}.json`,
      metadata: { ...sidecar.sidecars[0].metadata, description: title },
    });
    const descriptions = (sources: TakeoutSourceIndex[]) =>
      combineTakeoutSources(sources).items.map(({ crc32, metadata }) => [crc32, metadata?.description]);
    const mine = { media: [media(path, 5, 1)], sidecars: [] };
    const mySidecar = { media: [], sidecars: [sidecarOf('mine')] };
    const theirs = { media: [media(path, 5, 2)], sidecars: [sidecarOf('theirs')] };

    it.each([
      ['photo part first', [mine, theirs, mySidecar]],
      ['sidecar part first', [mySidecar, theirs, mine]],
    ])('gives each photo its own details (%s)', (_label, sources) => {
      expect(descriptions(sources)).toEqual(
        expect.arrayContaining([
          [1, 'mine'],
          [2, 'theirs'],
        ]),
      );
    });

    it('keeps both when neither has its details yet', () => {
      const other = { media: [media(path, 5, 2)], sidecars: [] };
      const theirSidecar = { media: [], sidecars: [sidecarOf('theirs')] };
      expect(descriptions([mine, other, mySidecar, theirSidecar])).toEqual([
        [1, 'mine'],
        [2, 'theirs'],
      ]);
    });
  });
});

describe('reading photos out of a zip', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    releaseTakeoutZips();
  });

  it('reads the file table once for many photos', async () => {
    const paths = Array.from({ length: 5 }, (_, i) => `Takeout/Google Photos/Trip/IMG_${i}.jpg`);
    const file = blobToFile(await createZipBlob(paths.map((path) => ({ path, content: path }))), 'takeout-001.zip');
    const { media } = await indexTakeoutZip(file);
    vi.mocked(zip.ZipReader).mockClear();

    const files = await Promise.all(media.map((item) => item.getFile()));
    const contents = await Promise.all(files.map((file) => file.text()));

    expect(contents).toEqual(paths);
    expect(zip.ZipReader).toHaveBeenCalledOnce();
  });

  it('unpacks a large video in pieces, not into one buffer', async () => {
    const video = new Uint8Array(70 * 1024 * 1024);
    for (let i = 0; i < video.length; i += 4096) {
      video[i] = i / 4096;
    }
    const { BlobReader, BlobWriter, ZipWriter } = zip;
    const writer = new ZipWriter(new BlobWriter('application/zip'));
    await writer.add('Takeout/Google Photos/Trip/VID_1.mp4', new BlobReader(new Blob([video])), { level: 1 });
    const { media } = await indexTakeoutZip(blobToFile(await writer.close(), 'takeout-001.zip'));

    const file = await media[0].getFile();

    expect(file.size).toBe(video.length);
    const digest = async (bytes: BufferSource) => new Uint8Array(await crypto.subtle.digest('SHA-1', bytes));
    expect(await digest(await file.arrayBuffer())).toEqual(await digest(video));
  });
});
