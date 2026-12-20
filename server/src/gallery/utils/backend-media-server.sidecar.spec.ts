/**
`BackendMediaServer.writeSidecar` on an S3 key is a read-modify-write: `exists`, then (download or fresh file),
exiftool, then `put`. Two jobs writing one asset's sidecar at once (the Sidecar queue runs several, and nothing keeps
two jobs of one asset apart) would both start from the same object, or from none, and the later `put` would drop what
the earlier one wrote. These tests run two writes of one key at once and assert that the object ends up with both
writers' tags.

The fake backend keeps objects in memory; the fake exiftool (`write`) merges its tags into whatever the local file
holds, the way exiftool merges into an existing XMP and creates a fresh one when there is none.
*/
import { Readable } from 'node:stream';
import { setTimeout as sleep } from 'node:timers/promises';
import type { Mock } from 'vitest';
import { S3StorageBackend } from 'src/backends/s3-storage.backend.js';
import { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import { BaseService } from 'src/services/base.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const KEY = 'library/user-1/2024/IMG.jpg.xmp';
const USER_SIDECAR = '<user-sidecar/>';
const FIRST_TAGS = '<description>first</description>';
const SECOND_TAGS = '<rating>5</rating>';

/** LockRepository.lock without Redis: one holder per name, the others wait in line */
const newLock = () => {
  const tails = new Map<string, Promise<void>>();
  return async (name: string): Promise<AsyncDisposable> => {
    const previous = tails.get(name) ?? Promise.resolve();
    const held = Promise.withResolvers<void>();
    tails.set(
      name,
      previous.then(() => held.promise),
    );
    await previous;
    return {
      [Symbol.asyncDispose]: () => {
        held.resolve();
        return Promise.resolve();
      },
    };
  };
};

describe(`${BackendMediaServer.name} writeSidecar on S3`, () => {
  let sut: BackendMediaServer;
  let mocks: ServiceMocks;
  /** S3 objects */
  let objects: Map<string, string>;
  /** local temp files */
  let localFiles: Map<string, string>;
  let downloads: number;
  let s3: {
    exists: Mock<(key: string) => Promise<boolean>>;
    downloadToTemp: Mock<(key: string) => Promise<{ tempPath: string; cleanup: () => Promise<void> }>>;
    put: Mock<(key: string, source: Readable) => Promise<void>>;
  };

  /** the fake exiftool: merges `tags` into the local file, creating it when missing */
  const writeTags = (tags: string) => (localPath: string) => {
    localFiles.set(localPath, `${localFiles.get(localPath) ?? ''}${tags}`);
    return Promise.resolve();
  };

  /**
  Runs two writes of KEY at once. The first one's exiftool run starts only once the second write has read the key too,
  or after a moment when the second write is held back until the first one is done.
  */
  const writeTwiceAtOnce = async () => {
    const secondHasRead = Promise.withResolvers<void>();
    const first = sut.writeSidecar(KEY, async (localPath) => {
      await Promise.race([secondHasRead.promise, sleep(50)]);
      await writeTags(FIRST_TAGS)(localPath);
    });
    const second = sut.writeSidecar(KEY, async (localPath) => {
      secondHasRead.resolve();
      await writeTags(SECOND_TAGS)(localPath);
    });
    await Promise.all([first, second]);
  };

  beforeEach(() => {
    let service: BaseService;
    ({ sut: service, mocks } = newTestService(BaseService));
    sut = (service as any).backendMedia;

    objects = new Map();
    localFiles = new Map();
    downloads = 0;
    s3 = {
      exists: vi.fn((key: string) => Promise.resolve(objects.has(key))),
      downloadToTemp: vi.fn((key: string) => {
        const tempPath = `/tmp/download-${++downloads}-${key.replaceAll('/', '_')}`;
        localFiles.set(tempPath, objects.get(key) ?? '');
        return Promise.resolve({
          tempPath,
          cleanup: () => Promise.resolve(localFiles.delete(tempPath)).then(() => {}),
        });
      }),
      put: vi.fn(async (key: string, source: Readable) => {
        objects.set(key, Buffer.concat(await source.toArray()).toString());
      }),
    };
    vi.spyOn(StorageService, 'backendFor').mockReturnValue(s3 as unknown as S3StorageBackend);
    mocks.storage.createPlainReadStream.mockImplementation((path: string) =>
      Readable.from([Buffer.from(localFiles.get(path) ?? '')]),
    );
    mocks.storage.unlink.mockImplementation((path: string) => Promise.resolve(void localFiles.delete(path)));
    mocks.lock.lock.mockImplementation(newLock());
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('keeps the tags of two writes of an existing sidecar that run at once', async () => {
    objects.set(KEY, USER_SIDECAR);

    await writeTwiceAtOnce();

    expect(objects.get(KEY)).toContain(USER_SIDECAR);
    expect(objects.get(KEY)).toContain(FIRST_TAGS);
    expect(objects.get(KEY)).toContain(SECOND_TAGS);
  });

  it('keeps the tags of two writes that run at once when there is no sidecar yet', async () => {
    await writeTwiceAtOnce();

    expect(objects.get(KEY)).toContain(FIRST_TAGS);
    expect(objects.get(KEY)).toContain(SECOND_TAGS);
  });

  it('holds the lock of the key from before it reads the key until its upload is done', async () => {
    const order: string[] = [];
    mocks.lock.lock.mockImplementation((name: string) => {
      order.push(`lock ${name}`);
      return Promise.resolve({
        [Symbol.asyncDispose]: () => {
          order.push('release');
          return Promise.resolve();
        },
      });
    });
    s3.exists.mockImplementation(() => {
      order.push('exists');
      return Promise.resolve(false);
    });
    s3.put.mockImplementation(() => {
      order.push('put');
      return Promise.resolve();
    });

    await sut.writeSidecar(KEY, writeTags(FIRST_TAGS));

    expect(order).toEqual([`lock sidecar:${KEY}`, 'exists', 'put', 'release']);
  });

  it('releases the lock when the upload fails', async () => {
    const release = vi.fn(() => Promise.resolve());
    mocks.lock.lock.mockResolvedValue({ [Symbol.asyncDispose]: release });
    s3.put.mockRejectedValue(new Error('upload failed'));

    await expect(sut.writeSidecar(KEY, writeTags(FIRST_TAGS))).rejects.toThrow('upload failed');

    expect(release).toHaveBeenCalledTimes(1);
  });

  it('takes no lock for a sidecar on disk', async () => {
    const write = vi.fn(() => Promise.resolve());

    await sut.writeSidecar('/data/library/user-1/2024/IMG.jpg.xmp', write);

    expect(write).toHaveBeenCalledWith('/data/library/user-1/2024/IMG.jpg.xmp');
    expect(mocks.lock.lock).not.toHaveBeenCalled();
  });

  it('merges into an existing sidecar when nothing else writes (control)', async () => {
    objects.set(KEY, USER_SIDECAR);

    await sut.writeSidecar(KEY, writeTags(FIRST_TAGS));

    expect(objects.get(KEY)).toBe(`${USER_SIDECAR}${FIRST_TAGS}`);
  });
});
